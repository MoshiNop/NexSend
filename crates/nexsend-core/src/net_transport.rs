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
use crate::folder_scanner::{
    scan_paths_for_transfer, stream_hash_file, stream_hash_file_cancellable,
};
use crate::identity::{
    derive_device_id, derive_sas_verification, verify_peer_signature, DeviceProfile,
    LocalDeviceIdentity, SasVerification,
};
use crate::protocol::{
    capabilities, default_capabilities, negotiate_capabilities, negotiate_version, ProtocolFrame,
    ReceiverDecisionChoice, TransferControlAction, NEXSEND_MIN_SUPPORTED_VERSION,
    NEXSEND_PROTOCOL_VERSION,
};
use crate::resume_journal::ResumeJournal;
use crate::settings::ConflictResolutionPolicy;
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
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::fs::{self, OpenOptions};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use x25519_dalek::{PublicKey as X25519PublicKey, StaticSecret as X25519Secret};
use zeroize::Zeroize;

const MAX_PRE_AUTH_FRAME_BYTES: usize = 64 * 1024;
const MAX_AUTH_FRAME_BYTES: usize = 32 * 1024 * 1024;
const SOCKET_CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
const SOCKET_IO_TIMEOUT: Duration = Duration::from_secs(120);
const PAUSE_KEEPALIVE_INTERVAL: Duration = Duration::from_secs(25);
const PAUSE_IDLE_WAIT_TIMEOUT: Duration = Duration::from_secs(300);
const JOURNAL_SAVE_BATCH_CHUNKS: u32 = 16;
const CHUNK_PIPELINE_WINDOW: usize = 16;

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
        let pub_vec = hex::decode(&self.profile.public_key_hex)
            .map_err(|_| CoreError::AuthenticationFailed)?;
        let pub_arr: [u8; 32] = pub_vec
            .try_into()
            .map_err(|_| CoreError::AuthenticationFailed)?;
        if derive_device_id(&pub_arr) != self.profile.device_id {
            return Err(CoreError::AuthenticationFailed);
        }
        let sig_bytes = hex::decode(&self.signature_hex)
            .map_err(|_| CoreError::AuthenticationFailed)?;
        let msg = format!(
            "NEXSEND-KX-V1:{}:{}",
            self.profile.device_id, self.ephemeral_x25519_hex
        );
        if !verify_peer_signature(&self.profile.public_key_hex, msg.as_bytes(), &sig_bytes) {
            return Err(CoreError::AuthenticationFailed);
        }
        let eph_vec = hex::decode(&self.ephemeral_x25519_hex)
            .map_err(|_| CoreError::AuthenticationFailed)?;
        let eph_arr: [u8; 32] = eph_vec
            .try_into()
            .map_err(|_| CoreError::AuthenticationFailed)?;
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
    rx_acc: Vec<u8>,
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
        drop(shared_secret);

        let mut c2s_key = blake3::derive_key("NEXSEND-V1-C2S-CHACHA20POLY1305", &transcript);
        let mut s2c_key = blake3::derive_key("NEXSEND-V1-S2C-CHACHA20POLY1305", &transcript);
        let sas_context_bytes = blake3::derive_key("NEXSEND-V1-SAS-CONTEXT", &transcript);
        transcript.zeroize();

        let (mut tx_key, mut rx_key) = if is_initiator {
            (c2s_key, s2c_key)
        } else {
            (s2c_key, c2s_key)
        };
        c2s_key.zeroize();
        s2c_key.zeroize();

        let tx_cipher = ChaCha20Poly1305::new(Key::from_slice(&tx_key));
        let rx_cipher = ChaCha20Poly1305::new(Key::from_slice(&rx_key));
        tx_key.zeroize();
        rx_key.zeroize();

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
            rx_acc: Vec::new(),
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

    /// Receives and decrypts a `ProtocolFrame` within `timeout`, preserving partial reads
    /// in `rx_acc` so callers can safely race this method inside `tokio::select!`.
    pub async fn recv_frame_with_timeout(
        &mut self,
        timeout: std::time::Duration,
    ) -> CoreResult<ProtocolFrame> {
        let deadline = tokio::time::Instant::now() + timeout;
        let mut tmp = vec![0u8; 32 * 1024];

        let frame_len = loop {
            if self.rx_acc.len() >= 4 {
                let len = u32::from_be_bytes([
                    self.rx_acc[0],
                    self.rx_acc[1],
                    self.rx_acc[2],
                    self.rx_acc[3],
                ]) as usize;
                if len > MAX_AUTH_FRAME_BYTES {
                    return Err(CoreError::IoError {
                        message: format!(
                            "Frame exceeds {MAX_AUTH_FRAME_BYTES}-byte safety limit ({len} bytes)"
                        ),
                    });
                }
                break len;
            }
            let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
            if remaining.is_zero() {
                return Err(CoreError::ConnectionTimedOut);
            }
            let n = tokio::time::timeout(remaining, self.stream.read(&mut tmp))
                .await
                .map_err(|_| CoreError::ConnectionTimedOut)?
                .map_err(|e| CoreError::ConnectionFailed {
                    detail: e.to_string(),
                })?;
            if n == 0 {
                return Err(CoreError::ConnectionFailed {
                    detail: "Peer closed connection unexpectedly".to_string(),
                });
            }
            self.rx_acc.extend_from_slice(&tmp[..n]);
        };

        let needed = 4 + frame_len;
        while self.rx_acc.len() < needed {
            let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
            if remaining.is_zero() {
                return Err(CoreError::ConnectionTimedOut);
            }
            let n = tokio::time::timeout(remaining, self.stream.read(&mut tmp))
                .await
                .map_err(|_| CoreError::ConnectionTimedOut)?
                .map_err(|e| CoreError::ConnectionFailed {
                    detail: e.to_string(),
                })?;
            if n == 0 {
                return Err(CoreError::ConnectionFailed {
                    detail: "Peer closed connection unexpectedly".to_string(),
                });
            }
            self.rx_acc.extend_from_slice(&tmp[..n]);
        }

        let plaintext = self
            .rx_cipher
            .decrypt(Nonce::from_slice(&seq_to_nonce(self.rx_seq)), &self.rx_acc[4..needed])
            .map_err(|_| CoreError::AuthenticationFailed)?;
        self.rx_seq += 1;
        self.rx_acc.drain(..needed);

        serde_json::from_slice(&plaintext).map_err(|e| CoreError::ConnectionFailed {
            detail: format!("Invalid protocol message from peer: {e}"),
        })
    }

    /// Receives and decrypts a `ProtocolFrame`, verifying the AEAD authentication tag and sequence number.
    pub async fn recv_frame(&mut self) -> CoreResult<ProtocolFrame> {
        self.recv_frame_with_timeout(SOCKET_IO_TIMEOUT).await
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
            TransportKind::Lan.recommended_chunk_bytes()
        } else {
            64 * 1024
        }
    } else {
        chunk_size_bytes
    };

    let mut decision_rx = sender_core.subscribe_decisions();
    let stream =
        connect_tcp_cancellable(sender_core, &tid, target_addr, &mut decision_rx).await?;

    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;

    if sender_core.is_transfer_stopped(&tid) {
        return Err(CoreError::IoError {
            message: "Cancelled by sender".to_string(),
        });
    }

    // 1. Exchange signed Hello / HelloAck, enforce key pinning & blocked peer check, and run PairVerify if needed
    initiator_hello_and_sas(sender_core, &mut channel, &local_id).await?;

    // 2. Build manifests from disk files using constant-RAM streaming BLAKE3 (rejecting symlinks)
    let mut manifests = Vec::with_capacity(files.len());
    let mut total_bytes = 0u64;
    for spec in files {
        if sender_core.is_transfer_stopped(&tid) {
            return Err(CoreError::IoError {
                message: "Cancelled by sender".to_string(),
            });
        }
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
        let (size_bytes, full_file_blake3_hex) = stream_hash_file_cancellable(
            &spec.local_disk_path,
            || sender_core.is_transfer_stopped(&tid),
        )
        .await?;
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

    sender_core.register_outgoing_transfer_with_chunk_size(
        &tid,
        &channel.peer_profile,
        TransportKind::Lan,
        manifests.clone(),
        effective_chunk_size,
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

    // 4. Stream unreceived chunks for each file using constant-RAM buffered reads, pipelined window, & live wire pause/resume
    decision_rx.borrow_and_update();
    let mut sent_local_pause = false;
    let mut chunk_buf = Vec::new();
    let mut in_flight: VecDeque<(String, u32, u64)> = VecDeque::with_capacity(CHUNK_PIPELINE_WINDOW);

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
            if matches!(
                sender_core.transfer_pause_state(&tid, Some(&spec.file_id)),
                Some((TransferStatus::Paused, _))
                    | Some((_, true))
                    | Some((TransferStatus::Cancelled, _))
                    | Some((TransferStatus::Declined, _))
                    | Some((TransferStatus::Failed { .. }, _))
                    | None
            ) {
                while !in_flight.is_empty() {
                    await_pipelined_chunk_ack(
                        sender_core,
                        &mut channel,
                        &tid,
                        Some(&spec.file_id),
                        &mut decision_rx,
                        &mut sent_local_pause,
                        &mut in_flight,
                    )
                    .await?;
                }
            }

            wait_sender_active_and_handle_remote(
                sender_core,
                &mut channel,
                &tid,
                &spec.file_id,
                &mut decision_rx,
                &mut sent_local_pause,
            )
            .await?;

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

            while in_flight.len() >= CHUNK_PIPELINE_WINDOW {
                await_pipelined_chunk_ack(
                    sender_core,
                    &mut channel,
                    &tid,
                    Some(&spec.file_id),
                    &mut decision_rx,
                    &mut sent_local_pause,
                    &mut in_flight,
                )
                .await?;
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

            in_flight.push_back((spec.file_id.clone(), chunk_index, slice_len as u64));
        }
    }

    while !in_flight.is_empty() {
        await_pipelined_chunk_ack(
            sender_core,
            &mut channel,
            &tid,
            None,
            &mut decision_rx,
            &mut sent_local_pause,
            &mut in_flight,
        )
        .await?;
    }

    // 5. Complete & await final BLAKE3 root verification from receiver (handling interleaved pause/resume/cancel)
    if let Err(e) = channel
        .send_frame(&ProtocolFrame::TransferComplete {
            transfer_id: tid.clone(),
        })
        .await
    {
        sender_core.fail_transfer(&tid, e.to_string());
        return Err(e);
    }

    let mut observed_remote_pause = matches!(
        sender_core.transfer_pause_state(&tid, None),
        Some((TransferStatus::Paused, _))
    );
    let verified = loop {
        let is_paused = matches!(
            sender_core.transfer_pause_state(&tid, None),
            Some((TransferStatus::Paused, _))
        );
        let io_wait = if is_paused {
            PAUSE_IDLE_WAIT_TIMEOUT
        } else {
            SOCKET_IO_TIMEOUT
        };
        let frame = tokio::select! {
            _ = decision_rx.changed() => {
                match sender_core.transfer_pause_state(&tid, None) {
                    Some((TransferStatus::Cancelled, _))
                    | Some((TransferStatus::Declined, _))
                    | Some((TransferStatus::Failed { .. }, _))
                    | None => {
                        let _ = channel
                            .send_frame(&ProtocolFrame::TransferControl {
                                transfer_id: tid.clone(),
                                action: TransferControlAction::Cancel {
                                    reason: "Cancelled by sender".to_string(),
                                },
                            })
                            .await;
                        return Err(CoreError::IoError {
                            message: "Transfer stopped".to_string(),
                        });
                    }
                    Some((TransferStatus::Paused, _)) if !sent_local_pause => {
                        sent_local_pause = true;
                        let _ = channel
                            .send_frame(&ProtocolFrame::TransferControl {
                                transfer_id: tid.clone(),
                                action: TransferControlAction::Pause { file_id: None },
                            })
                            .await;
                    }
                    Some((status, _)) if status != TransferStatus::Paused && (sent_local_pause || observed_remote_pause) => {
                        sent_local_pause = false;
                        observed_remote_pause = false;
                        let _ = channel
                            .send_frame(&ProtocolFrame::TransferControl {
                                transfer_id: tid.clone(),
                                action: TransferControlAction::Resume { file_id: None },
                            })
                            .await;
                    }
                    _ => {}
                }
                continue;
            }
            res = channel.recv_frame_with_timeout(io_wait) => match res {
                Ok(f) => f,
                Err(e) => {
                    sender_core.fail_transfer(&tid, e.to_string());
                    return Err(e);
                }
            }
        };
        match frame {
            ProtocolFrame::TransferControl { action, .. } => {
                if matches!(action, TransferControlAction::Pause { .. }) {
                    observed_remote_pause = true;
                } else if matches!(action, TransferControlAction::Resume { .. }) {
                    observed_remote_pause = false;
                    sent_local_pause = false;
                }
                sender_core.apply_remote_transfer_control(&tid, &action, now_unix_ms());
                if let TransferControlAction::Cancel { reason } = action {
                    return Err(CoreError::IoError { message: reason });
                }
            }
            other => break other,
        }
    };
    match verified {
        ProtocolFrame::TransferVerified {
            all_files_verified: true,
            ..
        } => {
            let sent_paths: Vec<String> = files
                .iter()
                .map(|f| f.local_disk_path.to_string_lossy().into_owned())
                .collect();
            sender_core.complete_outgoing_transfer_with_paths(&tid, Some(sent_paths), now_unix_ms());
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
    let mut decision_rx = sender_core.subscribe_decisions();
    let stream =
        connect_tcp_cancellable(sender_core, &tid, target_addr, &mut decision_rx).await?;

    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;
    if sender_core.is_transfer_stopped(&tid) {
        return Err(CoreError::IoError {
            message: "Cancelled by sender".to_string(),
        });
    }
    initiator_hello_and_sas(sender_core, &mut channel, &local_id).await?;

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

    let txt_chunk_size = raw_bytes.len().max(1) as u32;
    sender_core.register_outgoing_transfer_with_chunk_size(
        &tid,
        &channel.peer_profile,
        TransportKind::Lan,
        vec![manifest.clone()],
        txt_chunk_size,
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
    ensure_no_symlink_root(save_dir).await?;
    let local_id = receiver_core.local_identity();
    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, false).await?;

    let (agreed_capabilities, selected_version) =
        responder_hello_and_sas(receiver_core, &mut channel, &local_id).await?;
    let _ = (agreed_capabilities, selected_version);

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

    let core_storage = receiver_core.clone();
    let save_dir_owned = save_dir.to_path_buf();
    let storage_res = tokio::task::spawn_blocking(move || {
        core_storage.verify_sufficient_storage(&save_dir_owned, total_bytes)
    })
    .await
    .map_err(|e| CoreError::IoError {
        message: format!("Storage check task failed: {e}"),
    })?;
    storage_res?;

    let now = now_unix_ms();
    receiver_core.handle_incoming_transfer_offer_with_options(
        &transfer_id,
        channel.peer_profile.clone(),
        items.clone(),
        text_preview.clone(),
        TransportKind::Lan,
        chunk_size_bytes,
        &channel.sas_context_bytes,
        false,
        Some(save_dir),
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

    // Load & validate ResumeJournal parameters against this offer before trusting prior chunks.
    // Supports explicit transfer_id lookup as well as deterministic content-addressed lookup across retries.
    let expected_hashes: BTreeMap<String, String> = items
        .iter()
        .map(|i| (i.file_id.clone(), i.full_file_blake3_hex.clone()))
        .collect();
    let det_key = ResumeJournal::deterministic_key(
        &channel.peer_profile.device_id,
        chunk_size_bytes,
        &expected_hashes,
    );
    let (resume_storage_id, maybe_loaded) =
        if let Some(explicit) = ResumeJournal::load_from_dir(save_dir, &transfer_id).await {
            (transfer_id.clone(), Some(explicit))
        } else {
            (
                det_key.clone(),
                ResumeJournal::load_from_dir(save_dir, &det_key).await,
            )
        };

    let mut journal = match maybe_loaded {
        Some(mut loaded)
            if loaded.peer_device_id == channel.peer_profile.device_id
                && loaded.chunk_size_bytes == chunk_size_bytes =>
        {
            let hashes_match_exact =
                loaded.file_hashes.is_empty() || loaded.file_hashes == expected_hashes;
            if hashes_match_exact {
                if loaded.file_hashes.is_empty() {
                    loaded.file_hashes = expected_hashes.clone();
                }
                loaded
            } else {
                let mut loaded_vals: Vec<&str> =
                    loaded.file_hashes.values().map(String::as_str).collect();
                let mut exp_vals: Vec<&str> =
                    expected_hashes.values().map(String::as_str).collect();
                loaded_vals.sort_unstable();
                exp_vals.sort_unstable();
                if loaded_vals == exp_vals {
                    let mut remapped_chunks: BTreeMap<String, BTreeSet<u32>> = BTreeMap::new();
                    let mut used_new_ids: BTreeSet<String> = BTreeSet::new();
                    for (old_fid, old_hash) in &loaded.file_hashes {
                        if let Some((new_fid, _)) = expected_hashes
                            .iter()
                            .find(|(nfid, nhash)| {
                                *nhash == old_hash && !used_new_ids.contains(*nfid)
                            })
                        {
                            used_new_ids.insert(new_fid.clone());
                            if let Some(chunks) = loaded.verified_chunks.get(old_fid) {
                                remapped_chunks.insert(new_fid.clone(), chunks.clone());
                            }
                        }
                    }
                    loaded.file_hashes = expected_hashes.clone();
                    loaded.verified_chunks = remapped_chunks;
                    loaded
                } else {
                    cleanup_part_files(save_dir, &items, &resume_storage_id).await;
                    if resume_storage_id != transfer_id {
                        cleanup_part_files(save_dir, &items, &transfer_id).await;
                    }
                    let mut j = ResumeJournal::new(
                        &resume_storage_id,
                        &channel.peer_profile.device_id,
                        chunk_size_bytes,
                    );
                    j.file_hashes = expected_hashes.clone();
                    j
                }
            }
        }
        Some(_) => {
            cleanup_part_files(save_dir, &items, &resume_storage_id).await;
            if resume_storage_id != transfer_id {
                cleanup_part_files(save_dir, &items, &transfer_id).await;
            }
            let mut j = ResumeJournal::new(
                &resume_storage_id,
                &channel.peer_profile.device_id,
                chunk_size_bytes,
            );
            j.file_hashes = expected_hashes.clone();
            j
        }
        None => {
            let mut j = ResumeJournal::new(
                &resume_storage_id,
                &channel.peer_profile.device_id,
                chunk_size_bytes,
            );
            j.file_hashes = expected_hashes.clone();
            j
        }
    };
    for item in &items {
        if let Ok(clean_rel) = sanitize_relative_path(&item.relative_path) {
            let part_path = part_file_path(save_dir, &clean_rel, &resume_storage_id);
            if !fs::try_exists(&part_path).await.unwrap_or(false) {
                let legacy_part = save_dir.join(format!("{clean_rel}.nexsend.part"));
                if fs::try_exists(&legacy_part).await.unwrap_or(false) {
                    if let Some(parent) = part_path.parent() {
                        let _ = fs::create_dir_all(parent).await;
                    }
                    let _ = fs::rename(&legacy_part, &part_path).await;
                }
            }
            if !fs::try_exists(&part_path).await.unwrap_or(false) {
                journal.verified_chunks.remove(&item.file_id);
            }
        }
    }
    for (fid, indices) in &pre_existing_resume_bitmap {
        for &idx in indices {
            journal.record_verified_chunk(fid, idx);
        }
    }
    let conflict_policy = receiver_core.conflict_resolution_policy();
    let mut skipped_identical_paths: BTreeMap<String, PathBuf> = BTreeMap::new();
    if conflict_policy == ConflictResolutionPolicy::SkipIdentical {
        for item in &items {
            if let Some(existing_dest) = find_identical_existing_dest(
                receiver_core,
                save_dir,
                &channel.peer_profile.display_name,
                item,
            )
            .await
            {
                for idx in 0..item.total_chunks {
                    journal.record_verified_chunk(&item.file_id, idx);
                }
                skipped_identical_paths.insert(item.file_id.clone(), existing_dest);
            }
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

    // 3. Receive ChunkData frames (or TransferControl cancel/pause) and write directly to `.nexsend.<id>.part`
    let mut verified_since_save = 0u32;
    let mut decision_rx = receiver_core.subscribe_decisions();
    let mut sent_local_pause = false;
    let mut open_part_files: BTreeMap<String, tokio::fs::File> = BTreeMap::new();
    loop {
        let frame = loop {
            match receiver_core.transfer_pause_state(&transfer_id, None) {
                Some((TransferStatus::Cancelled, _)) | Some((TransferStatus::Declined, _)) | None => {
                    let _ = channel
                        .send_frame(&ProtocolFrame::TransferControl {
                            transfer_id: transfer_id.clone(),
                            action: TransferControlAction::Cancel {
                                reason: "Cancelled by receiver".to_string(),
                            },
                        })
                        .await;
                    open_part_files.clear();
                    cleanup_part_files(save_dir, &items, &resume_storage_id).await;
                    if resume_storage_id != transfer_id {
                        cleanup_part_files(save_dir, &items, &transfer_id).await;
                    }
                    return Ok(None);
                }
                Some((TransferStatus::Failed { user_reason }, _)) => {
                    let _ = channel
                        .send_frame(&ProtocolFrame::TransferControl {
                            transfer_id: transfer_id.clone(),
                            action: TransferControlAction::Cancel {
                                reason: user_reason.clone(),
                            },
                        })
                        .await;
                    open_part_files.clear();
                    cleanup_part_files(save_dir, &items, &resume_storage_id).await;
                    if resume_storage_id != transfer_id {
                        cleanup_part_files(save_dir, &items, &transfer_id).await;
                    }
                    return Err(CoreError::IoError { message: user_reason });
                }
                Some((TransferStatus::Paused, _)) if !sent_local_pause => {
                    sent_local_pause = true;
                    channel
                        .send_frame(&ProtocolFrame::TransferControl {
                            transfer_id: transfer_id.clone(),
                            action: TransferControlAction::Pause { file_id: None },
                        })
                        .await?;
                }
                Some((TransferStatus::InProgress, _)) if sent_local_pause => {
                    sent_local_pause = false;
                    channel
                        .send_frame(&ProtocolFrame::TransferControl {
                            transfer_id: transfer_id.clone(),
                            action: TransferControlAction::Resume { file_id: None },
                        })
                        .await?;
                }
                _ => {}
            }

            let is_paused = matches!(
                receiver_core.transfer_pause_state(&transfer_id, None),
                Some((TransferStatus::Paused, _))
            );
            let io_wait = if is_paused {
                PAUSE_IDLE_WAIT_TIMEOUT
            } else {
                SOCKET_IO_TIMEOUT
            };
            tokio::select! {
                _ = decision_rx.changed() => continue,
                _ = tokio::time::sleep(PAUSE_KEEPALIVE_INTERVAL), if is_paused && sent_local_pause => {
                    channel
                        .send_frame(&ProtocolFrame::TransferControl {
                            transfer_id: transfer_id.clone(),
                            action: TransferControlAction::Pause { file_id: None },
                        })
                        .await?;
                    continue;
                }
                res = channel.recv_frame_with_timeout(io_wait) => match res {
                    Ok(f) => break f,
                    Err(e) => {
                        open_part_files.clear();
                        let _ = journal.save_to_dir(save_dir).await;
                        receiver_core.fail_transfer(&transfer_id, e.to_string());
                        return Err(e);
                    }
                }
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
                    open_part_files.clear();
                    receiver_core.fail_transfer(&transfer_id, err.to_string());
                    return Err(err);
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
                    open_part_files.clear();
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

                if !open_part_files.contains_key(&file_id) {
                    let clean_rel = sanitize_relative_path(&manifest.relative_path)?;
                    let part_path = part_file_path(save_dir, &clean_rel, &resume_storage_id);
                    ensure_no_symlink_within_root(save_dir, &part_path).await?;
                    if let Some(parent) = part_path.parent() {
                        fs::create_dir_all(parent).await.map_err(|e| CoreError::IoError {
                            message: e.to_string(),
                        })?;
                    }
                    let opened = OpenOptions::new()
                        .create(true)
                        .truncate(false)
                        .write(true)
                        .open(&part_path)
                        .await
                        .map_err(|e| CoreError::IoError {
                            message: e.to_string(),
                        })?;
                    open_part_files.insert(file_id.clone(), opened);
                }
                let file = open_part_files.get_mut(&file_id).expect("opened part file");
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

                journal.record_verified_chunk(&file_id, chunk_index);
                verified_since_save += 1;
                if verified_since_save >= JOURNAL_SAVE_BATCH_CHUNKS
                    || chunk_index + 1 == manifest.total_chunks
                {
                    file.flush().await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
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
                open_part_files.clear();
                cleanup_part_files(save_dir, &items, &resume_storage_id).await;
                if resume_storage_id != transfer_id {
                    cleanup_part_files(save_dir, &items, &transfer_id).await;
                }
                receiver_core.fail_transfer(&tid, reason);
                return Ok(None);
            }

            ProtocolFrame::TransferControl {
                transfer_id: tid,
                action,
            } => {
                receiver_core.apply_remote_transfer_control(&tid, &action, now_unix_ms());
            }

            ProtocolFrame::TransferComplete { .. } => {
                for f in open_part_files.values_mut() {
                    f.flush().await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                }
                open_part_files.clear();
                break;
            }

            other => {
                let err = CoreError::IoError {
                    message: format!("Unexpected frame during transfer: {other:?}"),
                };
                open_part_files.clear();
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
        if let Some(existing_dest) = skipped_identical_paths.get(&manifest.file_id) {
            if manifest.content_kind == TransferContentKind::TextOrLink {
                if let Ok(text_body) = fs::read_to_string(existing_dest).await {
                    receiver_core.notify_incoming_text_received(
                        channel.peer_profile.display_name.clone(),
                        text_body,
                        Some(existing_dest.display().to_string()),
                        now_unix_ms(),
                    );
                }
            }
            saved_files.push(existing_dest.clone());
            continue;
        }

        let clean_rel = sanitize_relative_path(&manifest.relative_path)?;
        let part_path = part_file_path(save_dir, &clean_rel, &resume_storage_id);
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
        ensure_no_symlink_within_root(save_dir, &dest_base).await?;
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

        let final_path = if conflict_policy == ConflictResolutionPolicy::Overwrite {
            let candidate = actual_parent.join(&file_name);
            ensure_no_symlink_within_root(&dest_base, &candidate).await?;
            if let Ok(meta) = fs::symlink_metadata(&candidate).await {
                if meta.is_file() {
                    fs::remove_file(&candidate).await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                } else {
                    return Err(CoreError::IoError {
                        message: format!(
                            "Cannot overwrite non-file destination: {}",
                            candidate.display()
                        ),
                    });
                }
            }
            candidate
        } else {
            let existing_set = if let Some(cached) = existing_names_by_dir.get_mut(&actual_parent) {
                cached
            } else {
                let mut set = BTreeSet::new();
                if let Ok(mut rd) = fs::read_dir(&actual_parent).await {
                    while let Ok(Some(entry)) = rd.next_entry().await {
                        let fname = entry.file_name().to_string_lossy().to_string();
                        if !(fname.ends_with(".nexsend.part")
                            || (fname.contains(".nexsend.") && fname.ends_with(".part")))
                        {
                            set.insert(fname);
                        }
                    }
                }
                existing_names_by_dir.insert(actual_parent.clone(), set);
                existing_names_by_dir.get_mut(&actual_parent).unwrap()
            };

            let resolved_name = resolve_name_conflict(&file_name, existing_set);
            existing_set.insert(resolved_name.clone());
            let candidate = actual_parent.join(&resolved_name);
            ensure_no_symlink_within_root(&dest_base, &candidate).await?;
            candidate
        };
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

    ResumeJournal::remove_from_dir(save_dir, &resume_storage_id).await;
    if resume_storage_id != transfer_id {
        ResumeJournal::remove_from_dir(save_dir, &transfer_id).await;
    }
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

async fn find_identical_existing_dest(
    receiver_core: &NexSendCore,
    save_dir: &Path,
    sender_display_name: &str,
    item: &TransferItemManifest,
) -> Option<PathBuf> {
    let clean_rel = sanitize_relative_path(&item.relative_path).ok()?;
    let dest_base = receiver_core.resolve_save_dir(save_dir, &item.mime_type, sender_display_name);
    let candidate = dest_base.join(&clean_rel);
    if ensure_no_symlink_within_root(save_dir, &candidate).await.is_err() {
        return None;
    }
    let meta = fs::symlink_metadata(&candidate).await.ok()?;
    if !meta.is_file() || meta.len() != item.size_bytes {
        return None;
    }
    let (_, actual_hash) = stream_hash_file(&candidate).await.ok()?;
    actual_hash
        .eq_ignore_ascii_case(&item.full_file_blake3_hex)
        .then_some(candidate)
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

async fn initiator_hello_and_sas(
    sender_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    local_id: &LocalDeviceIdentity,
) -> CoreResult<()> {
    sender_core.verify_and_pin_peer_identity(&channel.peer_profile, now_unix_ms())?;

    let sender_needs_sas =
        sender_core.requires_sas_confirmation_for(&channel.peer_profile.device_id);
    let mut caps = default_capabilities();
    if sender_needs_sas {
        caps.push(capabilities::PAIR_VERIFY_REQUIRED.to_string());
    }

    let hello_nonce_hex = hex::encode(channel.sas_context_bytes);
    let hello_sig = sign_hello(local_id, &hello_nonce_hex);
    channel
        .send_frame(&ProtocolFrame::Hello {
            min_version: NEXSEND_MIN_SUPPORTED_VERSION,
            max_version: NEXSEND_PROTOCOL_VERSION,
            profile: local_id.profile.clone(),
            capabilities: caps,
            endpoints: Vec::new(),
            nonce_hex: hello_nonce_hex.clone(),
            signature_hex: hello_sig,
        })
        .await?;

    let hello_ack = channel.recv_frame().await?;
    let ProtocolFrame::HelloAck {
        selected_version,
        profile: ack_profile,
        requires_sas_confirmation: receiver_needs_sas,
        signature_hex: ack_sig,
        ..
    } = hello_ack
    else {
        return Err(CoreError::ConnectionFailed {
            detail: "Expected HelloAck frame from receiver".to_string(),
        });
    };
    if ack_profile.device_id != channel.peer_profile.device_id
        || !verify_hello_ack(&channel.peer_profile, &hello_nonce_hex, &ack_sig)
    {
        return Err(CoreError::AuthenticationFailed);
    }
    negotiate_version(selected_version, selected_version)?;

    if sender_needs_sas || receiver_needs_sas {
        let local_confirmed = if sender_needs_sas {
            sender_core.begin_sas_verification(channel.peer_profile.clone(), channel.sas.clone());
            sender_core
                .wait_for_sas_verification(&channel.peer_profile.device_id)
                .await
        } else {
            true
        };
        channel
            .send_frame(&ProtocolFrame::PairVerify {
                device_id: local_id.profile.device_id.clone(),
                confirmed: local_confirmed,
            })
            .await?;

        let peer_pv = channel.recv_frame().await?;
        let ProtocolFrame::PairVerify {
            device_id,
            confirmed: peer_confirmed,
        } = peer_pv
        else {
            return Err(CoreError::ConnectionFailed {
                detail: "Expected PairVerify frame from receiver".to_string(),
            });
        };
        if device_id != channel.peer_profile.device_id || !local_confirmed || !peer_confirmed {
            return Err(CoreError::AuthenticationFailed);
        }
    }

    Ok(())
}

async fn responder_hello_and_sas(
    receiver_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    local_id: &LocalDeviceIdentity,
) -> CoreResult<(Vec<String>, u16)> {
    let now = now_unix_ms();
    receiver_core.verify_and_pin_peer_identity(&channel.peer_profile, now)?;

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
        return Err(CoreError::ConnectionFailed {
            detail: "Expected Hello frame".to_string(),
        });
    };

    let expected_nonce_hex = hex::encode(channel.sas_context_bytes);
    if hello_profile.device_id != channel.peer_profile.device_id
        || nonce_hex != expected_nonce_hex
        || !verify_hello(&channel.peer_profile, &nonce_hex, &signature_hex)
    {
        return Err(CoreError::AuthenticationFailed);
    }

    let selected_version = negotiate_version(min_version, max_version)?;
    let agreed_capabilities = negotiate_capabilities(&default_capabilities(), &peer_caps);
    let sender_needs_sas = peer_caps
        .iter()
        .any(|c| c == capabilities::PAIR_VERIFY_REQUIRED);
    let receiver_needs_sas =
        receiver_core.requires_sas_confirmation_for(&channel.peer_profile.device_id);
    let ack_sig = sign_hello_ack(local_id, &nonce_hex);

    channel
        .send_frame(&ProtocolFrame::HelloAck {
            selected_version,
            profile: local_id.profile.clone(),
            agreed_capabilities: agreed_capabilities.clone(),
            endpoints: Vec::new(),
            requires_sas_confirmation: receiver_needs_sas,
            signature_hex: ack_sig,
        })
        .await?;

    if sender_needs_sas || receiver_needs_sas {
        let local_confirmed = if receiver_needs_sas {
            let peer_device_id = channel.peer_profile.device_id.clone();
            receiver_core
                .begin_sas_verification(channel.peer_profile.clone(), channel.sas.clone());
            let (local_ok, peer_pv_res) = tokio::join!(
                receiver_core.wait_for_sas_verification(&peer_device_id),
                channel.recv_frame()
            );
            let ProtocolFrame::PairVerify {
                device_id,
                confirmed: peer_confirmed,
            } = peer_pv_res?
            else {
                return Err(CoreError::IoError {
                    message: "Expected PairVerify frame from sender".to_string(),
                });
            };
            let both_ok = local_ok && peer_confirmed && device_id == channel.peer_profile.device_id;
            channel
                .send_frame(&ProtocolFrame::PairVerify {
                    device_id: local_id.profile.device_id.clone(),
                    confirmed: local_ok,
                })
                .await?;
            if !both_ok {
                return Err(CoreError::IoError {
                    message: "Pre-transfer SAS pairing verification declined or mismatched"
                        .to_string(),
                });
            }
            local_ok
        } else {
            let ProtocolFrame::PairVerify {
                device_id,
                confirmed: peer_confirmed,
            } = channel.recv_frame().await?
            else {
                return Err(CoreError::IoError {
                    message: "Expected PairVerify frame from sender".to_string(),
                });
            };
            let ok = peer_confirmed && device_id == channel.peer_profile.device_id;
            channel
                .send_frame(&ProtocolFrame::PairVerify {
                    device_id: local_id.profile.device_id.clone(),
                    confirmed: ok,
                })
                .await?;
            if !ok {
                return Err(CoreError::IoError {
                    message: "Peer declined pre-transfer SAS pairing verification".to_string(),
                });
            }
            ok
        };
        let _ = local_confirmed;
    }

    Ok((agreed_capabilities, selected_version))
}

pub(crate) async fn ensure_no_symlink_root(root: &Path) -> CoreResult<()> {
    if let Ok(meta) = fs::symlink_metadata(root).await {
        if meta.file_type().is_symlink() {
            return Err(CoreError::IoError {
                message: format!("Refusing symlink root directory: {}", root.display()),
            });
        }
    }
    Ok(())
}

/// Ensures neither `target` nor any path component strictly inside `root` is a symlink.
/// Ancestors above `root` (such as `/tmp -> /private/tmp` on macOS) are allowed.
pub(crate) async fn ensure_no_symlink_within_root(root: &Path, target: &Path) -> CoreResult<()> {
    ensure_no_symlink_root(root).await?;
    let rel = match target.strip_prefix(root) {
        Ok(r) => r,
        Err(_) => {
            if let Ok(meta) = fs::symlink_metadata(target).await {
                if meta.file_type().is_symlink() {
                    return Err(CoreError::IoError {
                        message: format!("Refusing symlink path: {}", target.display()),
                    });
                }
            }
            return Ok(());
        }
    };
    let mut cur = root.to_path_buf();
    for comp in rel.components() {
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

pub(crate) fn part_file_path(save_dir: &Path, clean_rel: &str, transfer_id: &str) -> PathBuf {
    save_dir.join(format!(
        "{clean_rel}.nexsend.{}.part",
        ResumeJournal::safe_id(transfer_id)
    ))
}

async fn wait_sender_active_and_handle_remote(
    sender_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    tid: &str,
    file_id: &str,
    decision_rx: &mut tokio::sync::watch::Receiver<u64>,
    sent_local_pause: &mut bool,
) -> CoreResult<()> {
    loop {
        match sender_core.transfer_pause_state(tid, Some(file_id)) {
            Some((TransferStatus::Cancelled, _))
            | Some((TransferStatus::Declined, _))
            | Some((TransferStatus::Failed { .. }, _))
            | None => {
                let _ = channel
                    .send_frame(&ProtocolFrame::TransferControl {
                        transfer_id: tid.to_string(),
                        action: TransferControlAction::Cancel {
                            reason: "Cancelled by sender".to_string(),
                        },
                    })
                    .await;
                sender_core.fail_transfer(tid, "Transfer cancelled.");
                return Err(CoreError::IoError {
                    message: "Transfer stopped: Cancelled".to_string(),
                });
            }
            Some((TransferStatus::Paused, _)) | Some((_, true)) => {
                if !*sent_local_pause {
                    *sent_local_pause = true;
                    channel
                        .send_frame(&ProtocolFrame::TransferControl {
                            transfer_id: tid.to_string(),
                            action: TransferControlAction::Pause { file_id: None },
                        })
                        .await?;
                }
                tokio::select! {
                    _ = decision_rx.changed() => continue,
                    _ = tokio::time::sleep(PAUSE_KEEPALIVE_INTERVAL) => {
                        channel
                            .send_frame(&ProtocolFrame::TransferControl {
                                transfer_id: tid.to_string(),
                                action: TransferControlAction::Pause { file_id: None },
                            })
                            .await?;
                    }
                    res = channel.recv_frame_with_timeout(PAUSE_IDLE_WAIT_TIMEOUT) => {
                        if let ProtocolFrame::TransferControl { action, .. } = res? {
                            sender_core.apply_remote_transfer_control(tid, &action, now_unix_ms());
                            if let TransferControlAction::Cancel { reason } = action {
                                return Err(CoreError::IoError { message: reason });
                            }
                        }
                    }
                }
            }
            Some(_) => {
                if *sent_local_pause {
                    *sent_local_pause = false;
                    channel
                        .send_frame(&ProtocolFrame::TransferControl {
                            transfer_id: tid.to_string(),
                            action: TransferControlAction::Resume { file_id: None },
                        })
                        .await?;
                }
                return Ok(());
            }
        }
    }
}

async fn connect_tcp_cancellable(
    sender_core: &NexSendCore,
    tid: &str,
    target_addr: SocketAddr,
    decision_rx: &mut tokio::sync::watch::Receiver<u64>,
) -> CoreResult<TcpStream> {
    if sender_core.is_transfer_stopped(tid) {
        return Err(CoreError::IoError {
            message: "Cancelled by sender".to_string(),
        });
    }
    let deadline = tokio::time::Instant::now() + SOCKET_CONNECT_TIMEOUT;
    let connect_fut = TcpStream::connect(target_addr);
    tokio::pin!(connect_fut);
    loop {
        tokio::select! {
            _ = tokio::time::sleep_until(deadline) => {
                return Err(CoreError::ConnectionTimedOut);
            }
            _ = decision_rx.changed() => {
                if sender_core.is_transfer_stopped(tid) {
                    return Err(CoreError::IoError {
                        message: "Cancelled by sender".to_string(),
                    });
                }
            }
            res = &mut connect_fut => {
                return res.map_err(|e| CoreError::ConnectionFailed {
                    detail: format!("Failed to connect to peer {target_addr}: {e}"),
                });
            }
        }
    }
}

async fn await_pipelined_chunk_ack(
    sender_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    tid: &str,
    active_file_id: Option<&str>,
    decision_rx: &mut tokio::sync::watch::Receiver<u64>,
    sent_local_pause: &mut bool,
    in_flight: &mut VecDeque<(String, u32, u64)>,
) -> CoreResult<()> {
    loop {
        let is_paused = matches!(
            sender_core.transfer_pause_state(tid, active_file_id),
            Some((TransferStatus::Paused, _)) | Some((_, true))
        );
        let io_wait = if is_paused {
            PAUSE_IDLE_WAIT_TIMEOUT
        } else {
            SOCKET_IO_TIMEOUT
        };
        let ack_frame = tokio::select! {
            _ = decision_rx.changed() => {
                match sender_core.transfer_pause_state(tid, active_file_id) {
                    Some((TransferStatus::Cancelled, _))
                    | Some((TransferStatus::Declined, _))
                    | Some((TransferStatus::Failed { .. }, _))
                    | None => {
                        let _ = channel
                            .send_frame(&ProtocolFrame::TransferControl {
                                transfer_id: tid.to_string(),
                                action: TransferControlAction::Cancel {
                                    reason: "Cancelled by sender".to_string(),
                                },
                            })
                            .await;
                        return Err(CoreError::IoError {
                            message: "Transfer stopped".to_string(),
                        });
                    }
                    Some((TransferStatus::Paused, _)) | Some((_, true)) if !*sent_local_pause => {
                        *sent_local_pause = true;
                        let _ = channel
                            .send_frame(&ProtocolFrame::TransferControl {
                                transfer_id: tid.to_string(),
                                action: TransferControlAction::Pause { file_id: None },
                            })
                            .await;
                    }
                    Some(_) if *sent_local_pause => {
                        *sent_local_pause = false;
                        let _ = channel
                            .send_frame(&ProtocolFrame::TransferControl {
                                transfer_id: tid.to_string(),
                                action: TransferControlAction::Resume { file_id: None },
                            })
                            .await;
                    }
                    _ => {}
                }
                continue;
            }
            _ = tokio::time::sleep(PAUSE_KEEPALIVE_INTERVAL), if is_paused => {
                let _ = channel
                    .send_frame(&ProtocolFrame::TransferControl {
                        transfer_id: tid.to_string(),
                        action: TransferControlAction::Pause { file_id: None },
                    })
                    .await;
                continue;
            }
            res = channel.recv_frame_with_timeout(io_wait) => match res {
                Ok(frame) => frame,
                Err(e) => {
                    sender_core.fail_transfer(tid, e.to_string());
                    return Err(e);
                }
            }
        };
        match ack_frame {
            ProtocolFrame::ChunkAck {
                file_id: ack_file_id,
                chunk_index: ack_chunk_index,
                verified_ok: true,
                ..
            } => {
                if let Some(pos) = in_flight
                    .iter()
                    .position(|(fid, cid, _)| fid == &ack_file_id && *cid == ack_chunk_index)
                {
                    let (_, _, slice_len) = in_flight.remove(pos).unwrap();
                    let _ = sender_core.mark_outgoing_chunk_acked(
                        tid,
                        &ack_file_id,
                        ack_chunk_index,
                        slice_len,
                        now_unix_ms(),
                    );
                    return Ok(());
                }
            }
            ProtocolFrame::ChunkAck {
                file_id: bad_file_id,
                chunk_index: bad_chunk_index,
                verified_ok: false,
                ..
            } => {
                sender_core.fail_transfer(
                    tid,
                    "Chunk integrity mismatch reported by receiver",
                );
                return Err(CoreError::ChunkIntegrityMismatch {
                    file_id: bad_file_id,
                    chunk_index: bad_chunk_index,
                });
            }
            ProtocolFrame::TransferControl { action, .. } => {
                if matches!(action, TransferControlAction::Pause { .. }) {
                    *sent_local_pause = true;
                } else if matches!(action, TransferControlAction::Resume { .. }) {
                    *sent_local_pause = false;
                }
                sender_core.apply_remote_transfer_control(tid, &action, now_unix_ms());
                if let TransferControlAction::Cancel { reason } = action {
                    return Err(CoreError::IoError { message: reason });
                }
            }
            _ => {
                let fallback_item = in_flight
                    .front()
                    .map(|(fid, cid, _)| (fid.clone(), *cid))
                    .unwrap_or_else(|| (String::new(), 0));
                sender_core.fail_transfer(tid, "Unexpected frame while awaiting ChunkAck");
                return Err(CoreError::ChunkIntegrityMismatch {
                    file_id: fallback_item.0,
                    chunk_index: fallback_item.1,
                });
            }
        }
    }
}

async fn cleanup_part_files(save_dir: &Path, items: &[TransferItemManifest], transfer_id: &str) {
    for manifest in items {
        if let Ok(clean_rel) = sanitize_relative_path(&manifest.relative_path) {
            let _ = fs::remove_file(part_file_path(save_dir, &clean_rel, transfer_id)).await;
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

