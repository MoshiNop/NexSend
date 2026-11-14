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
    ReceiverDecisionChoice, TransferControlAction, NEXSEND_MIN_SUPPORTED_VERSION,
    NEXSEND_PROTOCOL_VERSION,
};
use crate::resume_journal::ResumeJournal;
use crate::transfer::{
    resolve_name_conflict, sanitize_relative_path, TransferContentKind, TransferItemManifest,
    TransferStatus,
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
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::fs::{self, OpenOptions};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use x25519_dalek::{PublicKey as X25519PublicKey, StaticSecret as X25519Secret};

const MAX_PRE_AUTH_FRAME_BYTES: usize = 64 * 1024;
const MAX_AUTH_FRAME_BYTES: usize = 32 * 1024 * 1024;
const SOCKET_CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
const SOCKET_IO_TIMEOUT: Duration = Duration::from_secs(120);
const JOURNAL_SAVE_BATCH_CHUNKS: u32 = 16;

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
            read_raw_packet_bounded(&mut stream, MAX_PRE_AUTH_FRAME_BYTES).await?
        } else {
            let received = read_raw_packet_bounded(&mut stream, MAX_PRE_AUTH_FRAME_BYTES).await?;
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
        let ciphertext = read_raw_packet_bounded(&mut self.stream, MAX_AUTH_FRAME_BYTES).await?;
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
    let len = u32::try_from(bytes.len()).map_err(|_| CoreError::IoError {
        message: "Packet exceeds 4 GiB framing limit".to_string(),
    })?;
    tokio::time::timeout(SOCKET_IO_TIMEOUT, async {
        stream.write_all(&len.to_be_bytes()).await?;
        stream.write_all(bytes).await?;
        stream.flush().await
    })
    .await
    .map_err(|_| CoreError::IoError {
        message: "Timed out writing encrypted transport packet".to_string(),
    })?
    .map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

async fn read_raw_packet_bounded(stream: &mut TcpStream, max_bytes: usize) -> CoreResult<Vec<u8>> {
    let mut len_buf = [0u8; 4];
    tokio::time::timeout(SOCKET_IO_TIMEOUT, stream.read_exact(&mut len_buf))
        .await
        .map_err(|_| CoreError::IoError {
            message: "Timed out reading encrypted transport packet header".to_string(),
        })?
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    let len = u32::from_be_bytes(len_buf) as usize;
    if len > max_bytes {
        return Err(CoreError::IoError {
            message: format!("Frame exceeds {max_bytes}-byte safety limit ({len} bytes)"),
        });
    }
    let mut buf = vec![0u8; len];
    tokio::time::timeout(SOCKET_IO_TIMEOUT, stream.read_exact(&mut buf))
        .await
        .map_err(|_| CoreError::IoError {
            message: "Timed out reading encrypted transport packet payload".to_string(),
        })?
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
/// supporting live progress/pause/cancel, chunk-level resume, and full BLAKE3 integrity verification.
pub async fn send_files_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    files: &[OutgoingFileSpec],
    chunk_size_bytes: u32,
) -> CoreResult<CompletedLanTransfer> {
    let tid = transfer_id.into();
    let local_id = sender_core.local_identity();
    let snap_settings = sender_core.state_snapshot(now_unix_ms()).settings;
    let effective_chunk_size = if chunk_size_bytes == 0 {
        if snap_settings.speed_boost_enabled {
            256 * 1024
        } else {
            64 * 1024
        }
    } else {
        chunk_size_bytes
    };

    let stream = tokio::time::timeout(SOCKET_CONNECT_TIMEOUT, TcpStream::connect(target_addr))
        .await
        .map_err(|_| CoreError::IoError {
            message: format!("Timed out connecting to peer {target_addr}"),
        })?
        .map_err(|e| CoreError::IoError {
            message: format!("Failed to connect to peer {target_addr}: {e}"),
        })?;

    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;

    // 1. Exchange signed Hello & HelloAck inside the encrypted channel
    let hello_nonce_hex = hex::encode(channel.sas_context_bytes);
    let hello_sig = sign_hello(&local_id, &hello_nonce_hex);
    channel
        .send_frame(&ProtocolFrame::Hello {
            min_version: NEXSEND_MIN_SUPPORTED_VERSION,
            max_version: NEXSEND_PROTOCOL_VERSION,
            profile: local_id.profile.clone(),
            capabilities: default_capabilities(),
            endpoints: Vec::new(),
            nonce_hex: hello_nonce_hex.clone(),
            signature_hex: hello_sig,
        })
        .await?;

    let hello_ack = channel.recv_frame().await?;
    let ProtocolFrame::HelloAck {
        selected_version,
        profile: ack_profile,
        signature_hex: ack_sig,
        ..
    } = hello_ack
    else {
        return Err(CoreError::IoError {
            message: "Expected HelloAck frame from receiver".to_string(),
        });
    };
    if ack_profile.device_id != channel.peer_profile.device_id
        || !verify_hello_ack(&channel.peer_profile, &hello_nonce_hex, &ack_sig)
    {
        return Err(CoreError::IoError {
            message: "Receiver HelloAck identity/signature verification failed".to_string(),
        });
    }
    negotiate_version(selected_version, selected_version)?;

    // 2. Build manifests from disk files using constant-RAM streaming BLAKE3 (rejecting symlinks)
    let mut manifests = Vec::with_capacity(files.len());
    let mut total_bytes = 0u64;
    for spec in files {
        let meta = fs::symlink_metadata(&spec.local_disk_path)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if meta.file_type().is_symlink() {
            return Err(CoreError::IoError {
                message: format!(
                    "Refusing symlink source file: {}",
                    spec.local_disk_path.display()
                ),
            });
        }
        let clean_rel = sanitize_relative_path(&spec.relative_path)?;
        let (size_bytes, full_file_blake3_hex) = stream_hash_file(&spec.local_disk_path).await?;
        total_bytes += size_bytes;
        let total_chunks = if size_bytes == 0 {
            1
        } else {
            size_bytes.div_ceil(effective_chunk_size as u64) as u32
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

    sender_core.register_outgoing_transfer(
        &tid,
        &channel.peer_profile,
        TransportKind::Lan,
        manifests.clone(),
        now_unix_ms(),
    );

    let send_offer_res = channel
        .send_frame(&ProtocolFrame::TransferOffer {
            transfer_id: tid.clone(),
            sender_device_id: local_id.profile.device_id.clone(),
            sender_name: local_id.profile.display_name.clone(),
            items: manifests.clone(),
            total_bytes,
            chunk_size_bytes: effective_chunk_size,
            text_preview: if snap_settings.encrypt_files_before_send && snap_settings.secure_share_aes256 {
                Some("E2E Encrypted (ChaCha20-Poly1305 + BLAKE3)".to_string())
            } else {
                None
            },
        })
        .await;
    if let Err(e) = send_offer_res {
        sender_core.fail_transfer(&tid, e.to_string());
        return Err(e);
    }

    // 3. Await Receiver Decision & Resume Bitmap
    let decision_frame = match channel.recv_frame().await {
        Ok(f) => f,
        Err(e) => {
            sender_core.fail_transfer(&tid, e.to_string());
            return Err(e);
        }
    };
    let ProtocolFrame::TransferDecision {
        choice,
        completed_chunks_by_file,
        decline_reason,
        ..
    } = decision_frame
    else {
        sender_core.fail_transfer(&tid, "Expected TransferDecision frame");
        return Err(CoreError::IoError {
            message: "Expected TransferDecision frame".to_string(),
        });
    };

    if choice == ReceiverDecisionChoice::Decline {
        let msg = decline_reason.unwrap_or_else(|| "Receiver declined transfer".to_string());
        sender_core.fail_transfer(&tid, &msg);
        return Err(CoreError::IoError { message: msg });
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

        let mut disk_file = match fs::File::open(&spec.local_disk_path).await {
            Ok(f) => f,
            Err(e) => {
                let msg = e.to_string();
                sender_core.fail_transfer(&tid, &msg);
                return Err(CoreError::IoError { message: msg });
            }
        };

        let allow_compress =
            should_attempt_compression(&spec.relative_path, &spec.mime_type);

        for chunk_index in 0..manifest.total_chunks {
            if let Err(status) = sender_core
                .wait_while_paused_or_cancelled(&tid, &spec.file_id)
                .await
            {
                let _ = channel
                    .send_frame(&ProtocolFrame::TransferControl {
                        transfer_id: tid.clone(),
                        action: TransferControlAction::Cancel {
                            reason: format!("{status:?}"),
                        },
                    })
                    .await;
                let msg = format!("Transfer stopped: {status:?}");
                sender_core.fail_transfer(&tid, &msg);
                return Err(CoreError::IoError { message: msg });
            }

            if already_done.contains(&chunk_index) {
                let _ = sender_core.mark_outgoing_chunk_acked(
                    &tid,
                    &spec.file_id,
                    chunk_index,
                    0,
                    now_unix_ms(),
                );
                continue;
            }
            let offset = (chunk_index as u64) * (effective_chunk_size as u64);
            let end = (offset + (effective_chunk_size as u64)).min(manifest.size_bytes);
            let slice_len = (end - offset) as usize;

            chunk_buf.resize(slice_len, 0);
            if slice_len > 0 {
                if let Err(e) = disk_file.seek(std::io::SeekFrom::Start(offset)).await {
                    let msg = e.to_string();
                    sender_core.fail_transfer(&tid, &msg);
                    return Err(CoreError::IoError { message: msg });
                }
                if let Err(e) = disk_file.read_exact(&mut chunk_buf).await {
                    let msg = e.to_string();
                    sender_core.fail_transfer(&tid, &msg);
                    return Err(CoreError::IoError { message: msg });
                }
            }
            let slice = &chunk_buf[..];
            let chunk_hash = compute_blake3_hex(slice);
            let (wire_payload, is_compressed) =
                compress_if_beneficial(slice, allow_compress);

            if let Err(e) = channel
                .send_frame(&ProtocolFrame::ChunkData {
                    transfer_id: tid.clone(),
                    file_id: spec.file_id.clone(),
                    chunk_index,
                    offset_bytes: offset,
                    blake3_hex: chunk_hash,
                    compressed: is_compressed,
                    payload_base64: BASE64.encode(&wire_payload),
                })
                .await
            {
                sender_core.fail_transfer(&tid, e.to_string());
                return Err(e);
            }

            let ack_frame = match channel.recv_frame().await {
                Ok(frame) => frame,
                Err(e) => {
                    sender_core.fail_transfer(&tid, e.to_string());
                    return Err(e);
                }
            };
            match ack_frame {
                ProtocolFrame::ChunkAck { verified_ok: true, .. } => {
                    let _ = sender_core.mark_outgoing_chunk_acked(
                        &tid,
                        &spec.file_id,
                        chunk_index,
                        slice_len as u64,
                        now_unix_ms(),
                    );
                }
                ProtocolFrame::TransferControl {
                    action: TransferControlAction::Cancel { reason },
                    ..
                } => {
                    sender_core.fail_transfer(&tid, &reason);
                    return Err(CoreError::IoError { message: reason });
                }
                _ => {
                    sender_core.fail_transfer(&tid, "Chunk integrity mismatch reported by receiver");
                    return Err(CoreError::ChunkIntegrityMismatch {
                        file_id: spec.file_id.clone(),
                        chunk_index,
                    });
                }
            }
        }
    }

    // 5. Complete & await final BLAKE3 root verification from receiver
    if let Err(e) = channel
        .send_frame(&ProtocolFrame::TransferComplete {
            transfer_id: tid.clone(),
        })
        .await
    {
        sender_core.fail_transfer(&tid, e.to_string());
        return Err(e);
    }

    let verified = match channel.recv_frame().await {
        Ok(f) => f,
        Err(e) => {
            sender_core.fail_transfer(&tid, e.to_string());
            return Err(e);
        }
    };
    match verified {
        ProtocolFrame::TransferVerified {
            all_files_verified: true,
            ..
        } => {
            sender_core.complete_outgoing_transfer(&tid, now_unix_ms());
            Ok(CompletedLanTransfer {
                transfer_id: tid,
                peer_profile: channel.peer_profile,
                sas: channel.sas,
                saved_files: files.iter().map(|f| f.local_disk_path.clone()).collect(),
                total_bytes,
            })
        }
        _ => {
            sender_core.fail_transfer(&tid, "Receiver reported full-file integrity verification failure");
            Err(CoreError::IoError {
                message: "Receiver reported full-file integrity verification failure".to_string(),
            })
        }
    }
}

/// Sends an instant text/URL snippet over an encrypted LAN peer connection.
pub async fn send_text_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    text_content: &str,
) -> CoreResult<CompletedLanTransfer> {
    let tid = transfer_id.into();
    let local_id = sender_core.local_identity();
    let stream = tokio::time::timeout(SOCKET_CONNECT_TIMEOUT, TcpStream::connect(target_addr))
        .await
        .map_err(|_| CoreError::IoError {
            message: format!("Timed out connecting to peer {target_addr}"),
        })?
        .map_err(|e| CoreError::IoError {
            message: format!("Failed to connect to peer {target_addr}: {e}"),
        })?;

    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;
    let hello_nonce_hex = hex::encode(channel.sas_context_bytes);
    let hello_sig = sign_hello(&local_id, &hello_nonce_hex);
    channel
        .send_frame(&ProtocolFrame::Hello {
            min_version: NEXSEND_MIN_SUPPORTED_VERSION,
            max_version: NEXSEND_PROTOCOL_VERSION,
            profile: local_id.profile.clone(),
            capabilities: default_capabilities(),
            endpoints: Vec::new(),
            nonce_hex: hello_nonce_hex.clone(),
            signature_hex: hello_sig,
        })
        .await?;
    let ProtocolFrame::HelloAck {
        selected_version,
        profile: ack_profile,
        signature_hex: ack_sig,
        ..
    } = channel.recv_frame().await?
    else {
        return Err(CoreError::IoError {
            message: "Expected HelloAck frame".to_string(),
        });
    };
    if ack_profile.device_id != channel.peer_profile.device_id
        || !verify_hello_ack(&channel.peer_profile, &hello_nonce_hex, &ack_sig)
    {
        return Err(CoreError::IoError {
            message: "Receiver HelloAck identity/signature verification failed".to_string(),
        });
    }
    negotiate_version(selected_version, selected_version)?;

    let raw_bytes = text_content.as_bytes();
    let full_hash = compute_blake3_hex(raw_bytes);
    let file_id = format!("txt-{}", now_unix_ms());
    let manifest = TransferItemManifest {
        file_id: file_id.clone(),
        relative_path: format!("Received_Note_{}.txt", now_unix_ms()),
        size_bytes: raw_bytes.len() as u64,
        mime_type: "text/plain".to_string(),
        content_kind: TransferContentKind::TextOrLink,
        total_chunks: 1,
        full_file_blake3_hex: full_hash.clone(),
        thumbnail_base64: None,
        is_executable_warning: false,
    };

    sender_core.register_outgoing_transfer(
        &tid,
        &channel.peer_profile,
        TransportKind::Lan,
        vec![manifest.clone()],
        now_unix_ms(),
    );

    channel
        .send_frame(&ProtocolFrame::TransferOffer {
            transfer_id: tid.clone(),
            sender_device_id: local_id.profile.device_id.clone(),
            sender_name: local_id.profile.display_name.clone(),
            items: vec![manifest],
            total_bytes: raw_bytes.len() as u64,
            chunk_size_bytes: raw_bytes.len().max(1) as u32,
            text_preview: Some(text_content.to_string()),
        })
        .await?;

    let ProtocolFrame::TransferDecision { choice, decline_reason, .. } = channel.recv_frame().await? else {
        return Err(CoreError::IoError {
            message: "Expected TransferDecision frame".to_string(),
        });
    };
    if choice == ReceiverDecisionChoice::Decline {
        let msg = decline_reason.unwrap_or_else(|| "Receiver declined text snippet".to_string());
        sender_core.fail_transfer(&tid, &msg);
        return Err(CoreError::IoError { message: msg });
    }

    if let Err(e) = channel
        .send_frame(&ProtocolFrame::ChunkData {
            transfer_id: tid.clone(),
            file_id: file_id.clone(),
            chunk_index: 0,
            offset_bytes: 0,
            blake3_hex: full_hash,
            compressed: false,
            payload_base64: BASE64.encode(raw_bytes),
        })
        .await
    {
        sender_core.fail_transfer(&tid, e.to_string());
        return Err(e);
    }
    match channel.recv_frame().await {
        Ok(ProtocolFrame::ChunkAck { verified_ok: true, .. }) => {}
        Ok(_) => {
            sender_core.fail_transfer(&tid, "Receiver rejected text snippet integrity");
            return Err(CoreError::ChunkIntegrityMismatch {
                file_id,
                chunk_index: 0,
            });
        }
        Err(e) => {
            sender_core.fail_transfer(&tid, e.to_string());
            return Err(e);
        }
    }
    let _ = sender_core.mark_outgoing_chunk_acked(&tid, &file_id, 0, raw_bytes.len() as u64, now_unix_ms());
    channel
        .send_frame(&ProtocolFrame::TransferComplete {
            transfer_id: tid.clone(),
        })
        .await?;
    match channel.recv_frame().await {
        Ok(ProtocolFrame::TransferVerified {
            all_files_verified: true,
            ..
        }) => {}
        Ok(_) => {
            sender_core.fail_transfer(&tid, "Receiver failed final verification for text snippet");
            return Err(CoreError::IoError {
                message: "Receiver failed final verification for text snippet".to_string(),
            });
        }
        Err(e) => {
            sender_core.fail_transfer(&tid, e.to_string());
            return Err(e);
        }
    }
    sender_core.complete_outgoing_transfer(&tid, now_unix_ms());

    Ok(CompletedLanTransfer {
        transfer_id: tid,
        peer_profile: channel.peer_profile,
        sas: channel.sas,
        saved_files: Vec::new(),
        total_bytes: raw_bytes.len() as u64,
    })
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

/// Accepts one incoming encrypted LAN transfer on `listener` and processes it via `receive_stream_over_lan`.
pub async fn receive_once_over_lan(
    receiver_core: &NexSendCore,
    listener: &TcpListener,
    save_dir: &Path,
    pre_existing_resume_bitmap: BTreeMap<String, Vec<u32>>,
) -> CoreResult<CompletedLanTransfer> {
    let (stream, _peer_addr) = listener.accept().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    receive_stream_over_lan(receiver_core, stream, save_dir, pre_existing_resume_bitmap)
        .await?
        .ok_or_else(|| CoreError::IoError {
            message: "Incoming transfer was declined or cancelled".to_string(),
        })
}

/// Handles an already-accepted TCP `stream` for an incoming encrypted LAN transfer,
/// enforcing receiver consent (when `QuickSaveMode != On` / untrusted peer), wire pause/resume/cancel,
/// `.nexsend.part` resumable disk streaming, `SaveLocationRules` routing, and full BLAKE3 verification.
pub async fn receive_stream_over_lan(
    receiver_core: &NexSendCore,
    stream: TcpStream,
    save_dir: &Path,
    pre_existing_resume_bitmap: BTreeMap<String, Vec<u32>>,
) -> CoreResult<Option<CompletedLanTransfer>> {
    ensure_no_symlink_path(save_dir).await?;
    let local_id = receiver_core.local_identity();
    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, false).await?;

    if receiver_core.is_peer_blocked(&channel.peer_profile.device_id) {
        return Err(CoreError::DeviceBlocked {
            device_id: channel.peer_profile.device_id,
        });
    }

    // 1. Receive Hello & reply with signed HelloAck
    let hello = channel.recv_frame().await?;
    let ProtocolFrame::Hello {
        min_version,
        max_version,
        profile: hello_profile,
        capabilities: peer_caps,
        nonce_hex,
        signature_hex,
        ..
    } = hello
    else {
        return Err(CoreError::IoError {
            message: "Expected Hello frame".to_string(),
        });
    };

    let expected_nonce_hex = hex::encode(channel.sas_context_bytes);
    if hello_profile.device_id != channel.peer_profile.device_id
        || nonce_hex != expected_nonce_hex
        || !verify_hello(&channel.peer_profile, &nonce_hex, &signature_hex)
    {
        return Err(CoreError::IoError {
            message: "Peer Hello identity/signature verification failed".to_string(),
        });
    }

    let selected_version = negotiate_version(min_version, max_version)?;
    let agreed_capabilities = negotiate_capabilities(&default_capabilities(), &peer_caps);
    let ack_sig = sign_hello_ack(&local_id, &nonce_hex);

    channel
        .send_frame(&ProtocolFrame::HelloAck {
            selected_version,
            profile: local_id.profile.clone(),
            agreed_capabilities,
            endpoints: Vec::new(),
            requires_sas_confirmation: !receiver_core.is_peer_trusted(&channel.peer_profile.device_id),
            signature_hex: ack_sig,
        })
        .await?;

    // 2. Receive TransferOffer & evaluate receiver consent in NexSendCore
    let offer = channel.recv_frame().await?;
    let ProtocolFrame::TransferOffer {
        transfer_id,
        items,
        total_bytes,
        chunk_size_bytes,
        text_preview,
        ..
    } = offer
    else {
        return Err(CoreError::IoError {
            message: "Expected TransferOffer frame".to_string(),
        });
    };

    if chunk_size_bytes == 0 || chunk_size_bytes > 16 * 1024 * 1024 {
        return Err(CoreError::InvalidConfiguration {
            reason: format!("Invalid chunk_size_bytes {chunk_size_bytes} in TransferOffer"),
        });
    }

    let now = now_unix_ms();
    receiver_core.handle_incoming_transfer_offer(
        &transfer_id,
        channel.peer_profile.clone(),
        items.clone(),
        text_preview.clone(),
        TransportKind::Lan,
        &channel.sas_context_bytes,
        now,
    )?;

    let initial_status = receiver_core
        .state_snapshot(now)
        .active_transfers
        .into_iter()
        .find(|t| t.transfer_id == transfer_id)
        .map(|t| t.status)
        .unwrap_or(TransferStatus::AwaitingReceiverApproval);

    let decision = if initial_status == TransferStatus::InProgress {
        ReceiverDecisionChoice::Accept
    } else {
        receiver_core
            .wait_for_incoming_transfer_decision(&transfer_id)
            .await
    };

    if decision == ReceiverDecisionChoice::Decline {
        let _ = channel
            .send_frame(&ProtocolFrame::TransferDecision {
                transfer_id: transfer_id.clone(),
                choice: ReceiverDecisionChoice::Decline,
                completed_chunks_by_file: BTreeMap::new(),
                decline_reason: Some("Transfer declined by recipient".to_string()),
            })
            .await;
        return Ok(None);
    }

    // Load & validate ResumeJournal parameters against this offer before trusting prior chunks
    let expected_hashes: BTreeMap<String, String> = items
        .iter()
        .map(|i| (i.file_id.clone(), i.full_file_blake3_hex.clone()))
        .collect();
    let mut journal = match ResumeJournal::load_from_dir(save_dir, &transfer_id).await {
        Some(loaded)
            if loaded.peer_device_id == channel.peer_profile.device_id
                && loaded.chunk_size_bytes == chunk_size_bytes
                && (loaded.file_hashes.is_empty() || loaded.file_hashes == expected_hashes) =>
        {
            let mut j = loaded;
            if j.file_hashes.is_empty() {
                j.file_hashes = expected_hashes.clone();
            }
            j
        }
        Some(_) => {
            cleanup_part_files(save_dir, &items, &transfer_id).await;
            let mut j =
                ResumeJournal::new(&transfer_id, &channel.peer_profile.device_id, chunk_size_bytes);
            j.file_hashes = expected_hashes.clone();
            j
        }
        None => {
            let mut j =
                ResumeJournal::new(&transfer_id, &channel.peer_profile.device_id, chunk_size_bytes);
            j.file_hashes = expected_hashes.clone();
            j
        }
    };
    for (fid, indices) in &pre_existing_resume_bitmap {
        for &idx in indices {
            journal.record_verified_chunk(fid, idx);
        }
    }
    let merged_resume_bitmap = journal.to_decision_bitmap();
    receiver_core.restore_verified_chunks(&transfer_id, &merged_resume_bitmap)?;

    if let Err(e) = channel
        .send_frame(&ProtocolFrame::TransferDecision {
            transfer_id: transfer_id.clone(),
            choice: decision,
            completed_chunks_by_file: merged_resume_bitmap,
            decline_reason: None,
        })
        .await
    {
        receiver_core.fail_transfer(&transfer_id, e.to_string());
        return Err(e);
    }

    fs::create_dir_all(save_dir).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    // 3. Receive ChunkData frames (or TransferControl cancel/pause) and write directly to `.nexsend.part`
    let mut verified_since_save = 0u32;
    loop {
        let frame = match channel.recv_frame().await {
            Ok(f) => f,
            Err(e) => {
                let _ = journal.save_to_dir(save_dir).await;
                receiver_core.fail_transfer(&transfer_id, e.to_string());
                return Err(e);
            }
        };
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
                if tid != transfer_id {
                    let err = CoreError::IoError {
                        message: format!("Mismatched transfer_id {tid} in ChunkData"),
                    };
                    receiver_core.fail_transfer(&transfer_id, err.to_string());
                    return Err(err);
                }

                if let Err(status) = receiver_core
                    .wait_while_paused_or_cancelled(&tid, &file_id)
                    .await
                {
                    let reason = format!("Transfer stopped: {status:?}");
                    let _ = channel
                        .send_frame(&ProtocolFrame::TransferControl {
                            transfer_id: tid.clone(),
                            action: TransferControlAction::Cancel {
                                reason: reason.clone(),
                            },
                        })
                        .await;
                    cleanup_part_files(save_dir, &items, &tid).await;
                    return Ok(None);
                }

                let manifest = items
                    .iter()
                    .find(|i| i.file_id == file_id)
                    .ok_or_else(|| CoreError::IoError {
                        message: format!("Unknown file_id {file_id}"),
                    })?;

                let wire_bytes = BASE64.decode(&payload_base64).map_err(|e| CoreError::IoError {
                    message: format!("Invalid base64 chunk payload: {e}"),
                })?;
                let raw_bytes = decompress_chunk(&wire_bytes, compressed)?;

                // Strictly validate chunk index and file offset bounds to block sparse seek DoS
                let expected_offset = (chunk_index as u64).saturating_mul(chunk_size_bytes as u64);
                let end_offset = expected_offset.saturating_add(raw_bytes.len() as u64);
                if chunk_index >= manifest.total_chunks
                    || offset_bytes != expected_offset
                    || end_offset > manifest.size_bytes
                {
                    let err = CoreError::ChunkIntegrityMismatch {
                        file_id: file_id.clone(),
                        chunk_index,
                    };
                    receiver_core.fail_transfer(&transfer_id, err.to_string());
                    return Err(err);
                }

                let verify_res = receiver_core.ingest_transfer_chunk_progress(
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

                let clean_rel = sanitize_relative_path(&manifest.relative_path)?;
                let part_path = save_dir.join(format!("{clean_rel}.nexsend.part"));
                ensure_no_symlink_path(&part_path).await?;
                if let Some(parent) = part_path.parent() {
                    fs::create_dir_all(parent).await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                }

                let mut file = OpenOptions::new()
                    .create(true)
                    .truncate(false)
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

                journal.record_verified_chunk(&file_id, chunk_index);
                verified_since_save += 1;
                if verified_since_save >= JOURNAL_SAVE_BATCH_CHUNKS
                    || chunk_index + 1 == manifest.total_chunks
                {
                    let _ = journal.save_to_dir(save_dir).await;
                    verified_since_save = 0;
                }

                channel
                    .send_frame(&ProtocolFrame::ChunkAck {
                        transfer_id: tid,
                        file_id,
                        chunk_index,
                        verified_ok: true,
                    })
                    .await?;
            }

            ProtocolFrame::TransferControl {
                transfer_id: tid,
                action: TransferControlAction::Cancel { reason },
            } => {
                cleanup_part_files(save_dir, &items, &tid).await;
                receiver_core.fail_transfer(&tid, reason);
                return Ok(None);
            }

            ProtocolFrame::TransferControl { .. } => {}

            ProtocolFrame::TransferComplete { .. } => {
                break;
            }

            other => {
                let err = CoreError::IoError {
                    message: format!("Unexpected frame during transfer: {other:?}"),
                };
                let _ = journal.save_to_dir(save_dir).await;
                receiver_core.fail_transfer(&transfer_id, err.to_string());
                return Err(err);
            }
        }
    }

    // 4. Verify full-file BLAKE3 root hashes and atomically rename `.nexsend.part` into SaveLocationRules target dir
    let mut saved_files = Vec::with_capacity(items.len());
    let mut existing_names_by_dir: BTreeMap<PathBuf, BTreeSet<String>> = BTreeMap::new();

    for manifest in &items {
        let clean_rel = sanitize_relative_path(&manifest.relative_path)?;
        let part_path = save_dir.join(format!("{clean_rel}.nexsend.part"));
        let (_size, actual_hash) = match stream_hash_file(&part_path).await {
            Ok(v) => v,
            Err(e) => {
                receiver_core.fail_transfer(&transfer_id, e.to_string());
                return Err(e);
            }
        };

        if !actual_hash.eq_ignore_ascii_case(&manifest.full_file_blake3_hex) {
            let err = CoreError::ChunkIntegrityMismatch {
                file_id: manifest.file_id.clone(),
                chunk_index: 0,
            };
            receiver_core.fail_transfer(&transfer_id, err.to_string());
            let _ = channel
                .send_frame(&ProtocolFrame::TransferVerified {
                    transfer_id: transfer_id.clone(),
                    all_files_verified: false,
                    summary_message: format!(
                        "Full-file BLAKE3 verification failed for {}",
                        manifest.relative_path
                    ),
                })
                .await;
            return Err(err);
        }

        let dest_base = receiver_core.resolve_save_dir(
            save_dir,
            &manifest.mime_type,
            &channel.peer_profile.display_name,
        );
        ensure_no_symlink_path(&dest_base).await?;
        fs::create_dir_all(&dest_base).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;

        let rel_path = Path::new(&clean_rel);
        let (parent_rel, file_name) = match rel_path.parent() {
            Some(p) if !p.as_os_str().is_empty() => (
                Some(p.to_path_buf()),
                rel_path
                    .file_name()
                    .map(|n| n.to_string_lossy().to_string())
                    .unwrap_or_else(|| clean_rel.clone()),
            ),
            _ => (None, clean_rel.clone()),
        };
        let actual_parent = match &parent_rel {
            Some(p) => dest_base.join(p),
            None => dest_base.clone(),
        };

        let existing_set = if let Some(cached) = existing_names_by_dir.get_mut(&actual_parent) {
            cached
        } else {
            let mut set = BTreeSet::new();
            if let Ok(mut rd) = fs::read_dir(&actual_parent).await {
                while let Ok(Some(entry)) = rd.next_entry().await {
                    let fname = entry.file_name().to_string_lossy().to_string();
                    if !fname.ends_with(".nexsend.part") {
                        set.insert(fname);
                    }
                }
            }
            existing_names_by_dir.insert(actual_parent.clone(), set);
            existing_names_by_dir.get_mut(&actual_parent).unwrap()
        };

        let resolved_name = resolve_name_conflict(&file_name, existing_set);
        existing_set.insert(resolved_name.clone());
        let final_path = actual_parent.join(&resolved_name);
        ensure_no_symlink_path(&final_path).await?;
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

        if manifest.content_kind == TransferContentKind::TextOrLink {
            if let Ok(text_body) = fs::read_to_string(&final_path).await {
                receiver_core.notify_incoming_text_received(
                    channel.peer_profile.display_name.clone(),
                    text_body,
                    Some(final_path.display().to_string()),
                    now_unix_ms(),
                );
            }
        }
        saved_files.push(final_path);
    }

    ResumeJournal::remove_from_dir(save_dir, &transfer_id).await;
    let saved_path_strings: Vec<String> = saved_files
        .iter()
        .map(|p| p.display().to_string())
        .collect();
    receiver_core.finalize_received_transfer(&transfer_id, saved_path_strings, now_unix_ms());

    channel
        .send_frame(&ProtocolFrame::TransferVerified {
            transfer_id: transfer_id.clone(),
            all_files_verified: true,
            summary_message: "All files received and BLAKE3 verified.".to_string(),
        })
        .await?;

    Ok(Some(CompletedLanTransfer {
        transfer_id,
        peer_profile: channel.peer_profile,
        sas: channel.sas,
        saved_files,
        total_bytes,
    }))
}

fn sign_hello(identity: &LocalDeviceIdentity, nonce_hex: &str) -> String {
    let msg = format!("NEXSEND-HELLO-V1:{}:{nonce_hex}", identity.profile.device_id);
    hex::encode(identity.sign(msg.as_bytes()))
}

fn verify_hello(peer: &DeviceProfile, nonce_hex: &str, signature_hex: &str) -> bool {
    let Ok(sig) = hex::decode(signature_hex) else {
        return false;
    };
    let msg = format!("NEXSEND-HELLO-V1:{}:{nonce_hex}", peer.device_id);
    verify_peer_signature(&peer.public_key_hex, msg.as_bytes(), &sig)
}

fn sign_hello_ack(identity: &LocalDeviceIdentity, nonce_hex: &str) -> String {
    let msg = format!(
        "NEXSEND-HELLOACK-V1:{}:{nonce_hex}",
        identity.profile.device_id
    );
    hex::encode(identity.sign(msg.as_bytes()))
}

fn verify_hello_ack(peer: &DeviceProfile, nonce_hex: &str, signature_hex: &str) -> bool {
    let Ok(sig) = hex::decode(signature_hex) else {
        return false;
    };
    let msg = format!("NEXSEND-HELLOACK-V1:{}:{nonce_hex}", peer.device_id);
    verify_peer_signature(&peer.public_key_hex, msg.as_bytes(), &sig)
}

async fn ensure_no_symlink_path(target: &Path) -> CoreResult<()> {
    let mut cur = PathBuf::new();
    for comp in target.components() {
        cur.push(comp);
        if let Ok(meta) = fs::symlink_metadata(&cur).await {
            if meta.file_type().is_symlink() {
                return Err(CoreError::IoError {
                    message: format!("Refusing symlink path component: {}", cur.display()),
                });
            }
        }
    }
    Ok(())
}

async fn cleanup_part_files(save_dir: &Path, items: &[TransferItemManifest], transfer_id: &str) {
    for manifest in items {
        if let Ok(clean_rel) = sanitize_relative_path(&manifest.relative_path) {
            let _ = fs::remove_file(save_dir.join(format!("{clean_rel}.nexsend.part"))).await;
        }
    }
    ResumeJournal::remove_from_dir(save_dir, transfer_id).await;
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

