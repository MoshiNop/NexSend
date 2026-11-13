//! Live End-to-End Encrypted LAN Transfer Engine (X25519 + Ed25519 + ChaCha20-Poly1305 + BLAKE3).
//!
//! Implements mutually authenticated ephemeral Diffie-Hellman key exchange, SAS session binding,
//! AEAD-encrypted `ProtocolFrame` transport, and resumable `.nexsend.part` disk streaming.

use crate::compression::{
    compress_if_beneficial, decompress_chunk, should_attempt_compression,
};
use crate::crypto::compute_blake3_hex;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::folder_scanner::{scan_paths_for_transfer, stream_hash_file};
use crate::identity::{
    derive_device_id, derive_sas_verification, verify_peer_signature, DeviceProfile,
    LocalDeviceIdentity, SasVerification,
};
use crate::protocol::{
    default_capabilities, negotiate_capabilities, negotiate_version, ProtocolFrame,
    ReceiverDecisionChoice, NEXSEND_MIN_SUPPORTED_VERSION, NEXSEND_PROTOCOL_VERSION,
};
use crate::resume_journal::ResumeJournal;
use crate::transfer::{
    resolve_name_conflict, sanitize_relative_path, TransferContentKind, TransferItemManifest,
};
use crate::transport::TransportKind;
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use chacha20poly1305::{
    aead::{Aead, KeyInit},
    ChaCha20Poly1305, Key, Nonce,
};
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use tokio::fs::{self, OpenOptions};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use x25519_dalek::{PublicKey as X25519PublicKey, StaticSecret as X25519Secret};

/// Handshake packet exchanged in cleartext before switching to ChaCha20-Poly1305 AEAD frames.
#[derive(Debug, Clone, Serialize, Deserialize)]
struct KeyExchangeInit {
    profile: DeviceProfile,
    ephemeral_x25519_hex: String,
    signature_hex: String,
}

impl KeyExchangeInit {
    fn new_signed(identity: &LocalDeviceIdentity, ephemeral_pub: &X25519PublicKey) -> Self {
        let eph_hex = hex::encode(ephemeral_pub.as_bytes());
        let msg = format!("NEXSEND-KX-V1:{}:{eph_hex}", identity.profile.device_id);
        let sig = identity.sign(msg.as_bytes());
        Self {
            profile: identity.profile.clone(),
            ephemeral_x25519_hex: eph_hex,
            signature_hex: hex::encode(sig),
        }
    }

    fn verify(&self) -> CoreResult<X25519PublicKey> {
        let pub_vec = hex::decode(&self.profile.public_key_hex).map_err(|_| {
            CoreError::IoError {
                message: "Invalid peer Ed25519 public key hex".to_string(),
            }
        })?;
        let pub_arr: [u8; 32] = pub_vec.try_into().map_err(|_| CoreError::IoError {
            message: "Invalid peer Ed25519 key length".to_string(),
        })?;
        if derive_device_id(&pub_arr) != self.profile.device_id {
            return Err(CoreError::IoError {
                message: "Peer DeviceId fingerprint mismatch".to_string(),
            });
        }
        let sig_bytes = hex::decode(&self.signature_hex).map_err(|_| CoreError::IoError {
            message: "Invalid KX signature hex".to_string(),
        })?;
        let msg = format!(
            "NEXSEND-KX-V1:{}:{}",
            self.profile.device_id, self.ephemeral_x25519_hex
        );
        if !verify_peer_signature(&self.profile.public_key_hex, msg.as_bytes(), &sig_bytes) {
            return Err(CoreError::IoError {
                message: "Peer Ed25519 KX signature verification failed".to_string(),
            });
        }
        let eph_vec = hex::decode(&self.ephemeral_x25519_hex).map_err(|_| {
            CoreError::IoError {
                message: "Invalid peer X25519 public key hex".to_string(),
            }
        })?;
        let eph_arr: [u8; 32] = eph_vec.try_into().map_err(|_| CoreError::IoError {
            message: "Invalid peer X25519 key length".to_string(),
        })?;
        Ok(X25519PublicKey::from(eph_arr))
    }
}

/// Mutually authenticated, ChaCha20-Poly1305 encrypted peer-to-peer stream.
pub struct EncryptedPeerChannel {
    stream: TcpStream,
    tx_cipher: ChaCha20Poly1305,
    rx_cipher: ChaCha20Poly1305,
    tx_seq: u64,
    rx_seq: u64,
    pub peer_profile: DeviceProfile,
    pub sas: SasVerification,
    pub sas_context_bytes: [u8; 32],
}

impl EncryptedPeerChannel {
    /// Performs an initiator (client/sender) or responder (server/receiver) authenticated handshake.
    pub async fn handshake(
        mut stream: TcpStream,
        local_identity: &LocalDeviceIdentity,
        is_initiator: bool,
    ) -> CoreResult<Self> {
        let eph_secret = X25519Secret::random_from_rng(OsRng);
        let eph_public = X25519PublicKey::from(&eph_secret);
        let local_kx = KeyExchangeInit::new_signed(local_identity, &eph_public);
        let local_kx_bytes = serde_json::to_vec(&local_kx).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;

        let peer_kx_bytes = if is_initiator {
            write_raw_packet(&mut stream, &local_kx_bytes).await?;
            read_raw_packet(&mut stream).await?
        } else {
            let received = read_raw_packet(&mut stream).await?;
            write_raw_packet(&mut stream, &local_kx_bytes).await?;
            received
        };

        let peer_kx: KeyExchangeInit =
            serde_json::from_slice(&peer_kx_bytes).map_err(|e| CoreError::IoError {
                message: format!("Invalid KeyExchangeInit JSON: {e}"),
            })?;
        let peer_eph_pub = peer_kx.verify()?;

        let shared_secret = eph_secret.diffie_hellman(&peer_eph_pub);
        let (init_eph, resp_eph) = if is_initiator {
            (eph_public.as_bytes(), peer_eph_pub.as_bytes())
        } else {
            (peer_eph_pub.as_bytes(), eph_public.as_bytes())
        };

        let mut transcript = Vec::with_capacity(96);
        transcript.extend_from_slice(shared_secret.as_bytes());
        transcript.extend_from_slice(init_eph);
        transcript.extend_from_slice(resp_eph);

        let c2s_key = blake3::derive_key("NEXSEND-V1-C2S-CHACHA20POLY1305", &transcript);
        let s2c_key = blake3::derive_key("NEXSEND-V1-S2C-CHACHA20POLY1305", &transcript);
        let sas_context_bytes = blake3::derive_key("NEXSEND-V1-SAS-CONTEXT", &transcript);

        let (tx_key, rx_key) = if is_initiator {
            (c2s_key, s2c_key)
        } else {
            (s2c_key, c2s_key)
        };

        let tx_cipher = ChaCha20Poly1305::new(Key::from_slice(&tx_key));
        let rx_cipher = ChaCha20Poly1305::new(Key::from_slice(&rx_key));

        let sas = derive_sas_verification(
            &local_identity.profile.public_key_hex,
            &peer_kx.profile.public_key_hex,
            &sas_context_bytes,
        );

        Ok(Self {
            stream,
            tx_cipher,
            rx_cipher,
            tx_seq: 0,
            rx_seq: 0,
            peer_profile: peer_kx.profile,
            sas,
            sas_context_bytes,
        })
    }

    /// Encrypts and sends a `ProtocolFrame` using ChaCha20-Poly1305 AEAD.
    pub async fn send_frame(&mut self, frame: &ProtocolFrame) -> CoreResult<()> {
        let plaintext = serde_json::to_vec(frame).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        let nonce_bytes = seq_to_nonce(self.tx_seq);
        self.tx_seq += 1;

        let ciphertext = self
            .tx_cipher
            .encrypt(Nonce::from_slice(&nonce_bytes), plaintext.as_ref())
            .map_err(|_| CoreError::IoError {
                message: "AEAD frame encryption failed".to_string(),
            })?;

        write_raw_packet(&mut self.stream, &ciphertext).await
    }

    /// Receives and decrypts a `ProtocolFrame`, verifying the AEAD authentication tag and sequence number.
    pub async fn recv_frame(&mut self) -> CoreResult<ProtocolFrame> {
        let ciphertext = read_raw_packet(&mut self.stream).await?;
        let nonce_bytes = seq_to_nonce(self.rx_seq);
        self.rx_seq += 1;

        let plaintext = self
            .rx_cipher
            .decrypt(Nonce::from_slice(&nonce_bytes), ciphertext.as_ref())
            .map_err(|_| CoreError::IoError {
                message: "AEAD frame authentication/decryption failed".to_string(),
            })?;

        serde_json::from_slice(&plaintext).map_err(|e| CoreError::IoError {
            message: format!("Invalid ProtocolFrame JSON: {e}"),
        })
    }
}

fn seq_to_nonce(seq: u64) -> [u8; 12] {
    let mut nonce = [0u8; 12];
    nonce[4..12].copy_from_slice(&seq.to_be_bytes());
    nonce
}

async fn write_raw_packet(stream: &mut TcpStream, bytes: &[u8]) -> CoreResult<()> {
    let len = bytes.len() as u32;
    stream
        .write_all(&len.to_be_bytes())
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    stream
        .write_all(bytes)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    stream.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

async fn read_raw_packet(stream: &mut TcpStream) -> CoreResult<Vec<u8>> {
    let mut len_buf = [0u8; 4];
    stream
        .read_exact(&mut len_buf)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    let len = u32::from_be_bytes(len_buf) as usize;
    if len > 32 * 1024 * 1024 {
        return Err(CoreError::IoError {
            message: format!("Frame exceeds 32 MiB safety limit ({len} bytes)"),
        });
    }
    let mut buf = vec![0u8; len];
    stream
        .read_exact(&mut buf)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    Ok(buf)
}

/// Source file descriptor for outgoing transfers.
#[derive(Debug, Clone)]
pub struct OutgoingFileSpec {
    pub file_id: String,
    pub relative_path: String,
    pub local_disk_path: PathBuf,
    pub mime_type: String,
    pub content_kind: TransferContentKind,
}

/// Summary returned after an encrypted LAN transfer completes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CompletedLanTransfer {
    pub transfer_id: String,
    pub peer_profile: DeviceProfile,
    pub sas: SasVerification,
    pub saved_files: Vec<PathBuf>,
    pub total_bytes: u64,
}

/// Sends one or more files from disk to a remote NexSend peer over an encrypted LAN connection,
/// supporting chunk-level resume and full BLAKE3 integrity verification.
pub async fn send_files_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    files: &[OutgoingFileSpec],
    chunk_size_bytes: u32,
) -> CoreResult<CompletedLanTransfer> {
    let local_id = sender_core.local_identity();
    let stream = TcpStream::connect(target_addr)
        .await
        .map_err(|e| CoreError::IoError {
            message: format!("Failed to connect to peer {target_addr}: {e}"),
        })?;

    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;

    // 1. Exchange Hello & HelloAck inside the encrypted channel
    channel
        .send_frame(&ProtocolFrame::Hello {
            min_version: NEXSEND_MIN_SUPPORTED_VERSION,
            max_version: NEXSEND_PROTOCOL_VERSION,
            profile: local_id.profile.clone(),
            capabilities: default_capabilities(),
            endpoints: Vec::new(),
            nonce_hex: hex::encode(channel.sas_context_bytes),
            signature_hex: String::new(),
        })
        .await?;

    let hello_ack = channel.recv_frame().await?;
    let ProtocolFrame::HelloAck {
        selected_version, ..
    } = hello_ack
    else {
        return Err(CoreError::IoError {
            message: "Expected HelloAck frame from receiver".to_string(),
        });
    };
    negotiate_version(selected_version, selected_version)?;

    // 2. Build manifests from disk files using constant-RAM streaming BLAKE3
    let mut manifests = Vec::with_capacity(files.len());
    let mut total_bytes = 0u64;
    for spec in files {
        let clean_rel = sanitize_relative_path(&spec.relative_path)?;
        let (size_bytes, full_file_blake3_hex) = stream_hash_file(&spec.local_disk_path).await?;
        total_bytes += size_bytes;
        let total_chunks = if size_bytes == 0 {
            1
        } else {
            ((size_bytes + (chunk_size_bytes as u64) - 1) / (chunk_size_bytes as u64)) as u32
        };
        manifests.push(TransferItemManifest {
            file_id: spec.file_id.clone(),
            relative_path: clean_rel,
            size_bytes,
            mime_type: spec.mime_type.clone(),
            content_kind: spec.content_kind,
            total_chunks,
            full_file_blake3_hex,
            thumbnail_base64: None,
            is_executable_warning: false,
        });
    }

    let tid = transfer_id.into();
    channel
        .send_frame(&ProtocolFrame::TransferOffer {
            transfer_id: tid.clone(),
            sender_device_id: local_id.profile.device_id.clone(),
            sender_name: local_id.profile.display_name.clone(),
            items: manifests.clone(),
            total_bytes,
            chunk_size_bytes,
            text_preview: None,
        })
        .await?;

    // 3. Await Receiver Decision & Resume Bitmap
    let decision_frame = channel.recv_frame().await?;
    let ProtocolFrame::TransferDecision {
        choice,
        completed_chunks_by_file,
        decline_reason,
        ..
    } = decision_frame
    else {
        return Err(CoreError::IoError {
            message: "Expected TransferDecision frame".to_string(),
        });
    };

    if choice == ReceiverDecisionChoice::Decline {
        return Err(CoreError::IoError {
            message: decline_reason.unwrap_or_else(|| "Receiver declined transfer".to_string()),
        });
    }

    // 4. Stream unreceived chunks for each file using constant-RAM buffered reads
    let mut chunk_buf = Vec::new();
    for (spec, manifest) in files.iter().zip(manifests.iter()) {
        let already_done: BTreeSet<u32> = completed_chunks_by_file
            .get(&spec.file_id)
            .cloned()
            .unwrap_or_default()
            .into_iter()
            .collect();

        let mut disk_file = fs::File::open(&spec.local_disk_path)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;

        let allow_compress =
            should_attempt_compression(&spec.relative_path, &spec.mime_type);

        for chunk_index in 0..manifest.total_chunks {
            if already_done.contains(&chunk_index) {
                continue;
            }
            let offset = (chunk_index as u64) * (chunk_size_bytes as u64);
            let end = (offset + (chunk_size_bytes as u64)).min(manifest.size_bytes);
            let slice_len = (end - offset) as usize;

            chunk_buf.resize(slice_len, 0);
            if slice_len > 0 {
                disk_file
                    .seek(std::io::SeekFrom::Start(offset))
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                disk_file
                    .read_exact(&mut chunk_buf)
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
            }
            let slice = &chunk_buf[..];
            let chunk_hash = compute_blake3_hex(slice);
            let (wire_payload, is_compressed) =
                compress_if_beneficial(slice, allow_compress);

            channel
                .send_frame(&ProtocolFrame::ChunkData {
                    transfer_id: tid.clone(),
                    file_id: spec.file_id.clone(),
                    chunk_index,
                    offset_bytes: offset,
                    blake3_hex: chunk_hash,
                    compressed: is_compressed,
                    payload_base64: BASE64.encode(&wire_payload),
                })
                .await?;

            let ack = channel.recv_frame().await?;
            match ack {
                ProtocolFrame::ChunkAck { verified_ok: true, .. } => {}
                _ => {
                    return Err(CoreError::ChunkIntegrityMismatch {
                        file_id: spec.file_id.clone(),
                        chunk_index,
                    });
                }
            }
        }
    }

    // 5. Complete & await final BLAKE3 root verification from receiver
    channel
        .send_frame(&ProtocolFrame::TransferComplete {
            transfer_id: tid.clone(),
        })
        .await?;

    let verified = channel.recv_frame().await?;
    match verified {
        ProtocolFrame::TransferVerified {
            all_files_verified: true,
            ..
        } => Ok(CompletedLanTransfer {
            transfer_id: tid,
            peer_profile: channel.peer_profile,
            sas: channel.sas,
            saved_files: files.iter().map(|f| f.local_disk_path.clone()).collect(),
            total_bytes,
        }),
        _ => Err(CoreError::IoError {
            message: "Receiver reported full-file integrity verification failure".to_string(),
        }),
    }
}

/// Recursively scans a folder and transfers all contained files to `target_addr` over an encrypted LAN session,
/// preserving relative subfolder hierarchies on the receiver.
pub async fn send_directory_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    root_dir: &Path,
    chunk_size_bytes: u32,
) -> CoreResult<CompletedLanTransfer> {
    let scanned = scan_paths_for_transfer(&[root_dir.to_path_buf()], chunk_size_bytes).await?;
    let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(spec, _)| spec).collect();
    send_files_over_lan(sender_core, target_addr, transfer_id, &specs, chunk_size_bytes).await
}

/// Accepts one incoming encrypted LAN transfer on `listener`, writes verified chunks to `.nexsend.part`
/// files inside `save_dir` (supporting resume if `.nexsend.part` already has verified chunks),
/// verifies full-file BLAKE3 hashes, and renames files into place.
pub async fn receive_once_over_lan(
    receiver_core: &NexSendCore,
    listener: &TcpListener,
    save_dir: &Path,
    pre_existing_resume_bitmap: BTreeMap<String, Vec<u32>>,
) -> CoreResult<CompletedLanTransfer> {
    let (stream, _peer_addr) = listener.accept().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let local_id = receiver_core.local_identity();
    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, false).await?;

    // 1. Receive Hello & reply with HelloAck
    let hello = channel.recv_frame().await?;
    let ProtocolFrame::Hello {
        min_version,
        max_version,
        capabilities: peer_caps,
        ..
    } = hello
    else {
        return Err(CoreError::IoError {
            message: "Expected Hello frame".to_string(),
        });
    };

    let selected_version = negotiate_version(min_version, max_version)?;
    let agreed_capabilities = negotiate_capabilities(&default_capabilities(), &peer_caps);

    channel
        .send_frame(&ProtocolFrame::HelloAck {
            selected_version,
            profile: local_id.profile.clone(),
            agreed_capabilities,
            endpoints: Vec::new(),
            requires_sas_confirmation: false,
            signature_hex: String::new(),
        })
        .await?;

    // 2. Receive TransferOffer & register in NexSendCore
    let offer = channel.recv_frame().await?;
    let ProtocolFrame::TransferOffer {
        transfer_id,
        items,
        total_bytes,
        text_preview,
        ..
    } = offer
    else {
        return Err(CoreError::IoError {
            message: "Expected TransferOffer frame".to_string(),
        });
    };

    let now = now_unix_ms();
    receiver_core.handle_incoming_transfer_offer(
        &transfer_id,
        channel.peer_profile.clone(),
        items.clone(),
        text_preview,
        TransportKind::Lan,
        &channel.sas_context_bytes,
        now,
    )?;

    // Auto-accept or approve in core for this session
    receiver_core.dispatch(
        crate::boundary::CoreCommand::RespondToIncomingTransfer {
            transfer_id: transfer_id.clone(),
            decision: ReceiverDecisionChoice::Accept,
        },
        now,
    )?;

    // Merge any on-disk crash-recovery ResumeJournal with caller's pre_existing_resume_bitmap
    let mut journal = ResumeJournal::load_from_dir(save_dir, &transfer_id)
        .await
        .unwrap_or_else(|| {
            ResumeJournal::new(&transfer_id, &channel.peer_profile.device_id, 0)
        });
    for (fid, indices) in &pre_existing_resume_bitmap {
        for &idx in indices {
            journal.record_verified_chunk(fid, idx);
        }
    }
    let merged_resume_bitmap = journal.to_decision_bitmap();
    receiver_core.restore_verified_chunks(&transfer_id, &merged_resume_bitmap)?;

    // Pre-mark any resumed chunks in core
    channel
        .send_frame(&ProtocolFrame::TransferDecision {
            transfer_id: transfer_id.clone(),
            choice: ReceiverDecisionChoice::Accept,
            completed_chunks_by_file: merged_resume_bitmap,
            decline_reason: None,
        })
        .await?;

    fs::create_dir_all(save_dir).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    // 3. Receive ChunkData frames and write directly to `.nexsend.part` at `offset_bytes`
    loop {
        let frame = channel.recv_frame().await?;
        match frame {
            ProtocolFrame::ChunkData {
                transfer_id: tid,
                file_id,
                chunk_index,
                offset_bytes,
                blake3_hex,
                compressed,
                payload_base64,
                ..
            } => {
                let wire_bytes = BASE64.decode(&payload_base64).map_err(|e| CoreError::IoError {
                    message: format!("Invalid base64 chunk payload: {e}"),
                })?;
                let raw_bytes = decompress_chunk(&wire_bytes, compressed)?;

                let verify_res = receiver_core.ingest_transfer_chunk(
                    &tid,
                    &file_id,
                    chunk_index,
                    &raw_bytes,
                    &blake3_hex,
                    now_unix_ms(),
                );

                if verify_res.is_err() {
                    channel
                        .send_frame(&ProtocolFrame::ChunkAck {
                            transfer_id: tid,
                            file_id,
                            chunk_index,
                            verified_ok: false,
                        })
                        .await?;
                    continue;
                }

                let manifest = items
                    .iter()
                    .find(|i| i.file_id == file_id)
                    .ok_or_else(|| CoreError::IoError {
                        message: format!("Unknown file_id {file_id}"),
                    })?;
                let clean_rel = sanitize_relative_path(&manifest.relative_path)?;
                let part_path = save_dir.join(format!("{clean_rel}.nexsend.part"));
                if let Some(parent) = part_path.parent() {
                    fs::create_dir_all(parent).await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                }

                let mut file = OpenOptions::new()
                    .create(true)
                    .write(true)
                    .open(&part_path)
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                file.seek(std::io::SeekFrom::Start(offset_bytes))
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                file.write_all(&raw_bytes)
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                file.flush().await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;

                // Persist crash-safe resume journal after every verified chunk
                journal.record_verified_chunk(&file_id, chunk_index);
                let _ = journal.save_to_dir(save_dir).await;

                channel
                    .send_frame(&ProtocolFrame::ChunkAck {
                        transfer_id: tid,
                        file_id,
                        chunk_index,
                        verified_ok: true,
                    })
                    .await?;
            }

            ProtocolFrame::TransferComplete { .. } => {
                break;
            }

            other => {
                return Err(CoreError::IoError {
                    message: format!("Unexpected frame during transfer: {other:?}"),
                });
            }
        }
    }

    // 4. Verify full-file BLAKE3 root hashes using streaming constant-RAM I/O and atomically rename `.nexsend.part`
    let mut saved_files = Vec::with_capacity(items.len());
    let mut existing_names = BTreeSet::new();

    for manifest in &items {
        let clean_rel = sanitize_relative_path(&manifest.relative_path)?;
        let part_path = save_dir.join(format!("{clean_rel}.nexsend.part"));
        let (_size, actual_hash) = stream_hash_file(&part_path).await?;

        if !actual_hash.eq_ignore_ascii_case(&manifest.full_file_blake3_hex) {
            channel
                .send_frame(&ProtocolFrame::TransferVerified {
                    transfer_id: transfer_id.clone(),
                    all_files_verified: false,
                    summary_message: format!(
                        "Full-file BLAKE3 verification failed for {}",
                        manifest.relative_path
                    ),
                })
                .await?;
            return Err(CoreError::ChunkIntegrityMismatch {
                file_id: manifest.file_id.clone(),
                chunk_index: 0,
            });
        }

        let safe_rel = resolve_name_conflict(&clean_rel, &existing_names);
        existing_names.insert(safe_rel.clone());
        let final_path = save_dir.join(&safe_rel);
        if let Some(parent) = final_path.parent() {
            fs::create_dir_all(parent).await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        }
        fs::rename(&part_path, &final_path)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        saved_files.push(final_path);
    }

    ResumeJournal::remove_from_dir(save_dir, &transfer_id).await;

    channel
        .send_frame(&ProtocolFrame::TransferVerified {
            transfer_id: transfer_id.clone(),
            all_files_verified: true,
            summary_message: "All files received and BLAKE3 verified.".to_string(),
        })
        .await?;

    Ok(CompletedLanTransfer {
        transfer_id,
        peer_profile: channel.peer_profile,
        sas: channel.sas,
        saved_files,
        total_bytes,
    })
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

