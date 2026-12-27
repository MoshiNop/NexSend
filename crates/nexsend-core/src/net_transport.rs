//! Live End-to-End Encrypted LAN Transfer Engine (X25519 + Ed25519 + ChaCha20-Poly1305 + BLAKE3).
//!
//! Implements mutually authenticated ephemeral Diffie-Hellman key exchange, SAS session binding,
//! AEAD-encrypted `ProtocolFrame` transport, and resumable `.nexsend.part` disk streaming.

use crate::compression::{
    compress_if_beneficial_v2, decompress_chunk, should_attempt_compression, DEFLATE_MAGIC_HEADER,
};
use crate::crypto::compute_blake3_hex;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::folder_scanner::{
    maybe_encode_small_image_thumbnail, scan_paths_for_transfer, stream_hash_file,
    stream_hash_file_cancellable, MAX_OFFER_THUMBNAILS_COUNT,
    MAX_OFFER_THUMBNAILS_TOTAL_B64_BYTES,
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
use crate::rate_limit::AsyncBandwidthLimiter;
use crate::resume_journal::ResumeJournal;
use crate::settings::ConflictResolutionPolicy;
use crate::transfer::{
    is_executable_or_risky, resolve_name_conflict, sanitize_relative_path, TransferContentKind,
    TransferItemManifest, TransferStatus,
};
use crate::transport::TransportKind;
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use bytes::{BufMut, Bytes, BytesMut};
use chacha20poly1305::{
    aead::{AeadInPlace, KeyInit},
    ChaCha20Poly1305, Key, Nonce, Tag,
};
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashSet, VecDeque};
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
/// Time given to each address when the device has more than one, so a dead one costs little.
const SOCKET_CONNECT_TIMEOUT_WITH_ALTERNATIVES: Duration = Duration::from_secs(4);
const HANDSHAKE_IO_TIMEOUT: Duration = Duration::from_secs(15);
const SOCKET_IO_TIMEOUT: Duration = Duration::from_secs(120);
const PAUSE_KEEPALIVE_INTERVAL: Duration = Duration::from_secs(25);
const PAUSE_IDLE_WAIT_TIMEOUT: Duration = Duration::from_secs(300);
const JOURNAL_SAVE_BATCH_CHUNKS: u32 = 16;
const CHUNK_PIPELINE_WINDOW: usize = 16;
const MAX_CHUNK_RETRIES: u8 = 3;

fn canonical_profile_signing_msg(prefix: &str, profile: &DeviceProfile, token_hex: &str) -> Vec<u8> {
    format!(
        "{prefix}:{}:{}:{}:{:?}:{:?}:{}:{token_hex}",
        profile.device_id,
        profile.display_name,
        profile.avatar_icon,
        profile.form_factor,
        profile.platform,
        profile.public_key_hex,
    )
    .into_bytes()
}

/// Handshake packet exchanged before switching to ChaCha20-Poly1305 AEAD frames.
/// Every `DeviceProfile` field is signed and bound into the X25519 key-derivation transcript.
#[derive(Debug, Clone, Serialize, Deserialize)]
struct KeyExchangeInit {
    profile: DeviceProfile,
    ephemeral_x25519_hex: String,
    signature_hex: String,
}

impl KeyExchangeInit {
    fn new_signed(identity: &LocalDeviceIdentity, ephemeral_pub: &X25519PublicKey) -> Self {
        let eph_hex = hex::encode(ephemeral_pub.as_bytes());
        let msg = canonical_profile_signing_msg("NEXSEND-KX-V2", &identity.profile, &eph_hex);
        let sig = identity.sign(&msg);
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
        let msg =
            canonical_profile_signing_msg("NEXSEND-KX-V2", &self.profile, &self.ephemeral_x25519_hex);
        if !verify_peer_signature(&self.profile.public_key_hex, &msg, &sig_bytes) {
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

/// Size of the commitment the initiator sends before either key-exchange message is revealed.
const KEY_EXCHANGE_COMMITMENT_BYTES: usize = 32;

/// Commitment to a serialized key-exchange message. The message contains a fresh 32-byte
/// ephemeral public key, so the hash reveals nothing useful and cannot be opened to a second
/// message.
fn key_exchange_commitment(kx_bytes: &[u8]) -> [u8; KEY_EXCHANGE_COMMITMENT_BYTES] {
    blake3::derive_key("NEXSEND-V1-KX-COMMITMENT", kx_bytes)
}

/// Leading plaintext magic byte identifying a compact `"binary-chunk-v2"` frame (`0xB2` vs JSON `0x7B`).
pub const BINARY_CHUNK_V2_MAGIC: u8 = 0xB2;

/// Decoded zero-Base64 binary chunk payload (`"binary-chunk-v2"`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BinaryChunkFrame {
    pub transfer_id: String,
    pub file_id: String,
    pub chunk_index: u32,
    pub offset_bytes: u64,
    pub blake3_hash: [u8; 32],
    pub compressed: bool,
    pub is_deflate: bool,
    pub payload: Bytes,
}

/// Decrypted frame received from an `EncryptedPeerChannel` (either JSON control or compact binary chunk).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ReceivedWireFrame {
    Control(ProtocolFrame),
    BinaryChunk(BinaryChunkFrame),
}

/// Appends a compact `"binary-chunk-v2"` plaintext frame directly into `out` (`BytesMut`).
/// Wire layout:
/// `[0xB2 | flags: u8 (bit0=compressed, bit1=deflate) | chunk_index: u32_be | offset_bytes: u64_be
///  | blake3_raw: [u8; 32] | tid_len: u16_be | tid_bytes | fid_len: u16_be | fid_bytes | raw_chunk_payload]`
#[allow(clippy::too_many_arguments)]
pub fn encode_binary_chunk_v2_into(
    out: &mut BytesMut,
    transfer_id: &str,
    file_id: &str,
    chunk_index: u32,
    offset_bytes: u64,
    blake3_raw: &[u8; 32],
    compressed: bool,
    is_deflate: bool,
    payload: &[u8],
) -> CoreResult<()> {
    let tid_bytes = transfer_id.as_bytes();
    let fid_bytes = file_id.as_bytes();
    let tid_len = u16::try_from(tid_bytes.len()).map_err(|_| CoreError::IoError {
        message: "transfer_id exceeds 64 KiB binary header limit".to_string(),
    })?;
    let fid_len = u16::try_from(fid_bytes.len()).map_err(|_| CoreError::IoError {
        message: "file_id exceeds 64 KiB binary header limit".to_string(),
    })?;
    let flags = (if compressed { 0x01u8 } else { 0 }) | (if is_deflate { 0x02u8 } else { 0 });
    out.reserve(50 + tid_bytes.len() + fid_bytes.len() + payload.len() + 16);
    out.put_u8(BINARY_CHUNK_V2_MAGIC);
    out.put_u8(flags);
    out.put_u32(chunk_index);
    out.put_u64(offset_bytes);
    out.extend_from_slice(blake3_raw);
    out.put_u16(tid_len);
    out.extend_from_slice(tid_bytes);
    out.put_u16(fid_len);
    out.extend_from_slice(fid_bytes);
    out.extend_from_slice(payload);
    Ok(())
}

/// Decodes a `"binary-chunk-v2"` plaintext `BytesMut` into a zero-copy `BinaryChunkFrame`.
pub fn decode_binary_chunk_v2(mut pt: BytesMut) -> CoreResult<BinaryChunkFrame> {
    if pt.len() < 50 || pt[0] != BINARY_CHUNK_V2_MAGIC {
        return Err(CoreError::ConnectionFailed {
            detail: "Truncated or invalid binary-chunk-v2 header".to_string(),
        });
    }
    let flags = pt[1];
    let compressed = (flags & 0x01) != 0;
    let is_deflate = (flags & 0x02) != 0;
    let chunk_index = u32::from_be_bytes([pt[2], pt[3], pt[4], pt[5]]);
    let offset_bytes = u64::from_be_bytes([
        pt[6], pt[7], pt[8], pt[9], pt[10], pt[11], pt[12], pt[13],
    ]);
    let mut blake3_hash = [0u8; 32];
    blake3_hash.copy_from_slice(&pt[14..46]);
    let tid_len = u16::from_be_bytes([pt[46], pt[47]]) as usize;
    let fid_len_pos = 48usize.saturating_add(tid_len);
    if fid_len_pos.saturating_add(2) > pt.len() {
        return Err(CoreError::ConnectionFailed {
            detail: "Binary chunk transfer_id length exceeds frame bounds".to_string(),
        });
    }
    let transfer_id = std::str::from_utf8(&pt[48..fid_len_pos])
        .map_err(|_| CoreError::ConnectionFailed {
            detail: "Invalid UTF-8 transfer_id in binary chunk".to_string(),
        })?
        .to_string();
    let fid_len = u16::from_be_bytes([pt[fid_len_pos], pt[fid_len_pos + 1]]) as usize;
    let payload_pos = fid_len_pos.saturating_add(2).saturating_add(fid_len);
    if payload_pos > pt.len() {
        return Err(CoreError::ConnectionFailed {
            detail: "Binary chunk file_id length exceeds frame bounds".to_string(),
        });
    }
    let file_id = std::str::from_utf8(&pt[fid_len_pos + 2..payload_pos])
        .map_err(|_| CoreError::ConnectionFailed {
            detail: "Invalid UTF-8 file_id in binary chunk".to_string(),
        })?
        .to_string();
    let _ = pt.split_to(payload_pos);
    Ok(BinaryChunkFrame {
        transfer_id,
        file_id,
        chunk_index,
        offset_bytes,
        blake3_hash,
        compressed,
        is_deflate,
        payload: pt.freeze(),
    })
}

/// Mutually authenticated, ChaCha20-Poly1305 encrypted peer-to-peer stream.
pub struct EncryptedPeerChannel {
    stream: TcpStream,
    tx_cipher: ChaCha20Poly1305,
    rx_cipher: ChaCha20Poly1305,
    tx_seq: u64,
    rx_seq: u64,
    rx_acc: BytesMut,
    rx_tmp: Vec<u8>,
    tx_buf: BytesMut,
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
        let mut eph_seed = zeroize::Zeroizing::new([0u8; 32]);
        rand::RngCore::fill_bytes(&mut OsRng, &mut *eph_seed);
        let eph_secret = X25519Secret::from(*eph_seed);
        let eph_public = X25519PublicKey::from(&eph_secret);
        let local_kx = KeyExchangeInit::new_signed(local_identity, &eph_public);
        let local_kx_bytes = serde_json::to_vec(&local_kx).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;

        // Commit, then reveal. The initiator first sends only a hash of its key-exchange
        // message, the responder answers with its own message in full, and only then does the
        // initiator reveal the message it committed to. Neither side can pick its message after
        // seeing the other's, so someone in the middle cannot try values until the short
        // verification codes of two separate sessions happen to match.
        let peer_kx_bytes = if is_initiator {
            let commitment = key_exchange_commitment(&local_kx_bytes);
            write_raw_packet_with_timeout(&mut stream, &commitment, HANDSHAKE_IO_TIMEOUT).await?;
            let received = read_raw_packet_bounded_with_timeout(
                &mut stream,
                MAX_PRE_AUTH_FRAME_BYTES,
                HANDSHAKE_IO_TIMEOUT,
            )
            .await?;
            write_raw_packet_with_timeout(&mut stream, &local_kx_bytes, HANDSHAKE_IO_TIMEOUT).await?;
            received
        } else {
            let commitment = read_raw_packet_bounded_with_timeout(
                &mut stream,
                KEY_EXCHANGE_COMMITMENT_BYTES,
                HANDSHAKE_IO_TIMEOUT,
            )
            .await?;
            if commitment.len() != KEY_EXCHANGE_COMMITMENT_BYTES {
                return Err(CoreError::AuthenticationFailed);
            }
            write_raw_packet_with_timeout(&mut stream, &local_kx_bytes, HANDSHAKE_IO_TIMEOUT).await?;
            let revealed = read_raw_packet_bounded_with_timeout(
                &mut stream,
                MAX_PRE_AUTH_FRAME_BYTES,
                HANDSHAKE_IO_TIMEOUT,
            )
            .await?;
            if key_exchange_commitment(&revealed).as_slice() != commitment.as_slice() {
                return Err(CoreError::AuthenticationFailed);
            }
            revealed
        };

        let peer_kx: KeyExchangeInit =
            serde_json::from_slice(&peer_kx_bytes).map_err(|e| CoreError::IoError {
                message: format!("Invalid KeyExchangeInit JSON: {e}"),
            })?;
        let peer_eph_pub = peer_kx.verify()?;

        let shared_secret = eph_secret.diffie_hellman(&peer_eph_pub);
        if !shared_secret.was_contributory() {
            return Err(CoreError::AuthenticationFailed);
        }
        let (init_eph, resp_eph, init_bytes, resp_bytes) = if is_initiator {
            (
                eph_public.as_bytes(),
                peer_eph_pub.as_bytes(),
                local_kx_bytes.as_slice(),
                peer_kx_bytes.as_slice(),
            )
        } else {
            (
                peer_eph_pub.as_bytes(),
                eph_public.as_bytes(),
                peer_kx_bytes.as_slice(),
                local_kx_bytes.as_slice(),
            )
        };

        let mut transcript =
            Vec::with_capacity(104 + init_bytes.len() + resp_bytes.len());
        transcript.extend_from_slice(shared_secret.as_bytes());
        transcript.extend_from_slice(init_eph);
        transcript.extend_from_slice(resp_eph);
        transcript.extend_from_slice(&(init_bytes.len() as u32).to_be_bytes());
        transcript.extend_from_slice(init_bytes);
        transcript.extend_from_slice(&(resp_bytes.len() as u32).to_be_bytes());
        transcript.extend_from_slice(resp_bytes);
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
            rx_acc: BytesMut::with_capacity(64 * 1024),
            rx_tmp: vec![0u8; 64 * 1024],
            tx_buf: BytesMut::with_capacity(64 * 1024),
            peer_profile: peer_kx.profile,
            sas,
            sas_context_bytes,
        })
    }

    async fn flush_encrypted_tx_buf(&mut self) -> CoreResult<()> {
        let pt_len = self.tx_buf.len().saturating_sub(4);
        let ct_len = u32::try_from(pt_len.saturating_add(16)).map_err(|_| CoreError::IoError {
            message: "Frame exceeds 4 GiB framing limit".to_string(),
        })?;
        let len_aad = ct_len.to_be_bytes();
        self.tx_buf[0..4].copy_from_slice(&len_aad);

        let nonce_bytes = seq_to_nonce(self.tx_seq);
        self.tx_seq += 1;

        let tag = self
            .tx_cipher
            .encrypt_in_place_detached(
                Nonce::from_slice(&nonce_bytes),
                &len_aad,
                &mut self.tx_buf[4..4 + pt_len],
            )
            .map_err(|_| CoreError::IoError {
                message: "AEAD frame encryption failed".to_string(),
            })?;
        self.tx_buf.extend_from_slice(tag.as_slice());

        let buf_ref = &self.tx_buf[..];
        let stream = &mut self.stream;
        tokio::time::timeout(SOCKET_IO_TIMEOUT, async move {
            stream.write_all(buf_ref).await?;
            stream.flush().await
        })
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: format!("The connection broke while sending: {e}"),
        })
    }

    /// Encrypts and sends a `ProtocolFrame` in-place using ChaCha20-Poly1305 AEAD, authenticating the 4-byte length header via AAD.
    pub async fn send_frame(&mut self, frame: &ProtocolFrame) -> CoreResult<()> {
        let plaintext = serde_json::to_vec(frame).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        self.tx_buf.clear();
        self.tx_buf.reserve(4 + plaintext.len() + 16);
        self.tx_buf.extend_from_slice(&[0u8; 4]);
        self.tx_buf.extend_from_slice(&plaintext);
        self.flush_encrypted_tx_buf().await
    }

    /// Encrypts and sends a `"binary-chunk-v2"` frame in-place using `BytesMut` + `ChaCha20Poly1305`
    /// with zero Base64 encoding and zero JSON serialization overhead.
    #[allow(clippy::too_many_arguments)]
    pub async fn send_binary_chunk_v2(
        &mut self,
        transfer_id: &str,
        file_id: &str,
        chunk_index: u32,
        offset_bytes: u64,
        blake3_raw: &[u8; 32],
        compressed: bool,
        is_deflate: bool,
        payload: &[u8],
    ) -> CoreResult<()> {
        self.tx_buf.clear();
        self.tx_buf.extend_from_slice(&[0u8; 4]);
        encode_binary_chunk_v2_into(
            &mut self.tx_buf,
            transfer_id,
            file_id,
            chunk_index,
            offset_bytes,
            blake3_raw,
            compressed,
            is_deflate,
            payload,
        )?;
        self.flush_encrypted_tx_buf().await
    }

    async fn recv_decrypted_plaintext_with_timeout(
        &mut self,
        timeout: std::time::Duration,
    ) -> CoreResult<BytesMut> {
        let deadline = tokio::time::Instant::now() + timeout;

        let frame_len = loop {
            if self.rx_acc.len() >= 4 {
                let len = u32::from_be_bytes([
                    self.rx_acc[0],
                    self.rx_acc[1],
                    self.rx_acc[2],
                    self.rx_acc[3],
                ]) as usize;
                if len < 16 {
                    return Err(CoreError::AuthenticationFailed);
                }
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
            let n = tokio::time::timeout(remaining, self.stream.read(&mut self.rx_tmp))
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
            self.rx_acc.extend_from_slice(&self.rx_tmp[..n]);
        };

        let needed = 4 + frame_len;
        while self.rx_acc.len() < needed {
            let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
            if remaining.is_zero() {
                return Err(CoreError::ConnectionTimedOut);
            }
            let n = tokio::time::timeout(remaining, self.stream.read(&mut self.rx_tmp))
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
            self.rx_acc.extend_from_slice(&self.rx_tmp[..n]);
        }

        let mut packet = self.rx_acc.split_to(needed);
        let aad = [packet[0], packet[1], packet[2], packet[3]];
        let ct_end = packet.len() - 16;
        let tag = Tag::clone_from_slice(&packet[ct_end..]);

        self.rx_cipher
            .decrypt_in_place_detached(
                Nonce::from_slice(&seq_to_nonce(self.rx_seq)),
                &aad,
                &mut packet[4..ct_end],
                &tag,
            )
            .map_err(|_| CoreError::AuthenticationFailed)?;
        self.rx_seq += 1;
        packet.truncate(ct_end);
        let _ = packet.split_to(4);
        Ok(packet)
    }

    /// Receives and decrypts either a JSON `ProtocolFrame` or a compact `BinaryChunkFrame` (`0xB2`)
    /// in-place within `timeout`, preserving partial reads in `rx_acc` across `tokio::select!` branches.
    pub async fn recv_wire_frame_with_timeout(
        &mut self,
        timeout: std::time::Duration,
    ) -> CoreResult<ReceivedWireFrame> {
        let plaintext = self.recv_decrypted_plaintext_with_timeout(timeout).await?;
        if plaintext.first() == Some(&BINARY_CHUNK_V2_MAGIC) {
            decode_binary_chunk_v2(plaintext).map(ReceivedWireFrame::BinaryChunk)
        } else {
            serde_json::from_slice(&plaintext)
                .map(ReceivedWireFrame::Control)
                .map_err(|e| CoreError::ConnectionFailed {
                    detail: format!("Invalid protocol message from peer: {e}"),
                })
        }
    }

    /// Receives and decrypts a `ProtocolFrame` within `timeout`, preserving partial reads
    /// in `rx_acc` so callers can safely race this method inside `tokio::select!`.
    pub async fn recv_frame_with_timeout(
        &mut self,
        timeout: std::time::Duration,
    ) -> CoreResult<ProtocolFrame> {
        match self.recv_wire_frame_with_timeout(timeout).await? {
            ReceivedWireFrame::Control(frame) => Ok(frame),
            ReceivedWireFrame::BinaryChunk(bin) => Ok(ProtocolFrame::ChunkData {
                transfer_id: bin.transfer_id,
                file_id: bin.file_id,
                chunk_index: bin.chunk_index,
                offset_bytes: bin.offset_bytes,
                blake3_hex: hex::encode(bin.blake3_hash),
                compressed: bin.compressed,
                payload_base64: BASE64.encode(&bin.payload),
            }),
        }
    }

    /// Receives and decrypts a `ProtocolFrame`, verifying the AEAD authentication tag and sequence number.
    pub async fn recv_frame(&mut self) -> CoreResult<ProtocolFrame> {
        self.recv_frame_with_timeout(SOCKET_IO_TIMEOUT).await
    }

    /// Receives the next frame, returning `Ok(None)` if the peer cleanly closed the TCP stream
    /// on an exact frame boundary (e.g. `probe_peer_profile_over_lan` or standalone control sync).
    pub async fn recv_optional_first_frame_with_timeout(
        &mut self,
        timeout: std::time::Duration,
    ) -> CoreResult<Option<ProtocolFrame>> {
        if self.rx_acc.is_empty() {
            let mut probe_buf = [0u8; 32 * 1024];
            let n = tokio::time::timeout(timeout, self.stream.read(&mut probe_buf))
                .await
                .map_err(|_| CoreError::ConnectionTimedOut)?
                .map_err(|e| CoreError::ConnectionFailed {
                    detail: e.to_string(),
                })?;
            if n == 0 {
                return Ok(None);
            }
            self.rx_acc.extend_from_slice(&probe_buf[..n]);
        }
        self.recv_frame_with_timeout(timeout).await.map(Some)
    }
}

/// Probes a manual `IP:Port` peer over TCP by completing only the mutually-authenticated
/// Ed25519 + X25519 `EncryptedPeerChannel::handshake` (4s timeout) and closing cleanly.
pub async fn probe_peer_profile_over_lan(
    core: &NexSendCore,
    target_addr: SocketAddr,
) -> CoreResult<DeviceProfile> {
    const PROBE_TIMEOUT: Duration = Duration::from_secs(4);
    let local_id = core.local_identity();
    let channel = tokio::time::timeout(PROBE_TIMEOUT, async {
        let stream = crate::local_routes::connect_tcp(target_addr).await.map_err(|e| {
            CoreError::ConnectionFailed {
                detail: format!("Failed to connect to peer {target_addr}: {e}"),
            }
        })?;
        EncryptedPeerChannel::handshake(stream, &local_id, true).await
    })
    .await
    .map_err(|_| CoreError::ConnectionTimedOut)??;

    if channel.peer_profile.device_id == local_id.profile.device_id {
        return Err(CoreError::ActionUnavailable {
            message: "Cannot pair with this device itself.".to_string(),
        });
    }
    Ok(channel.peer_profile)
}

fn seq_to_nonce(seq: u64) -> [u8; 12] {
    let mut nonce = [0u8; 12];
    nonce[4..12].copy_from_slice(&seq.to_be_bytes());
    nonce
}

async fn write_raw_packet_with_timeout(
    stream: &mut TcpStream,
    bytes: &[u8],
    timeout: Duration,
) -> CoreResult<()> {
    let len = u32::try_from(bytes.len()).map_err(|_| CoreError::IoError {
        message: "Packet exceeds 4 GiB framing limit".to_string(),
    })?;
    tokio::time::timeout(timeout, async {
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

async fn read_raw_packet_bounded_with_timeout(
    stream: &mut TcpStream,
    max_bytes: usize,
    timeout: Duration,
) -> CoreResult<Vec<u8>> {
    let mut len_buf = [0u8; 4];
    tokio::time::timeout(timeout, stream.read_exact(&mut len_buf))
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
    tokio::time::timeout(timeout, stream.read_exact(&mut buf))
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

pub(crate) fn resolve_effective_chunk_size(
    sender_core: &NexSendCore,
    transport_kind: TransportKind,
    chunk_size_bytes: u32,
) -> u32 {
    if chunk_size_bytes == 0 {
        let snap_settings = sender_core.state_snapshot(now_unix_ms()).settings;
        if snap_settings.speed_boost_enabled {
            transport_kind.recommended_chunk_bytes()
        } else {
            64 * 1024
        }
    } else {
        chunk_size_bytes
    }
}

/// Longest transfer or file identifier accepted from a peer.
const MAX_OFFER_IDENTIFIER_BYTES: usize = 256;

/// Validates the peer-controlled parts of a `TransferOffer` before any state is created for it,
/// returning the total payload size computed from the items.
///
/// Rejects: an out-of-range chunk size, oversized identifiers, duplicate file ids, a chunk count
/// larger than the declared size allows (the receiver iterates and allocates by that count), a
/// total size that overflows, and two files that would be staged at the same path (compared
/// case-insensitively after sanitization, because the partial file is addressed by that path).
pub(crate) fn validate_incoming_offer(
    transfer_id: &str,
    items: &[TransferItemManifest],
    chunk_size_bytes: u32,
) -> CoreResult<u64> {
    let invalid = |reason: String| CoreError::InvalidConfiguration { reason };
    if chunk_size_bytes == 0 || chunk_size_bytes > 16 * 1024 * 1024 {
        return Err(invalid(format!(
            "Invalid chunk_size_bytes {chunk_size_bytes} in TransferOffer"
        )));
    }
    if transfer_id.is_empty() || transfer_id.len() > MAX_OFFER_IDENTIFIER_BYTES {
        return Err(invalid("Invalid transfer identifier in TransferOffer".to_string()));
    }
    let mut seen_file_ids: HashSet<&str> = HashSet::with_capacity(items.len());
    let mut seen_file_paths: HashSet<String> = HashSet::with_capacity(items.len());
    let mut total_bytes = 0u64;
    for item in items {
        if item.file_id.is_empty() || item.file_id.len() > MAX_OFFER_IDENTIFIER_BYTES {
            return Err(invalid("Invalid file identifier in TransferOffer".to_string()));
        }
        if !seen_file_ids.insert(item.file_id.as_str()) {
            return Err(invalid("Duplicate file identifier in TransferOffer".to_string()));
        }
        if item.content_kind == TransferContentKind::Directory {
            if item.size_bytes != 0 || item.total_chunks != 0 {
                return Err(invalid(format!(
                    "Directory manifest '{}' must have zero size and zero chunks",
                    item.relative_path
                )));
            }
            continue;
        }
        let max_chunks = item.size_bytes.div_ceil(u64::from(chunk_size_bytes)).max(1);
        if u64::from(item.total_chunks) > max_chunks {
            return Err(invalid(format!(
                "Chunk count of '{}' does not match its declared size",
                item.relative_path
            )));
        }
        let clean_rel = sanitize_relative_path(&item.relative_path)?;
        if !seen_file_paths.insert(clean_rel.to_lowercase()) {
            return Err(invalid(format!(
                "TransferOffer lists the file path '{clean_rel}' more than once"
            )));
        }
        total_bytes = total_bytes
            .checked_add(item.size_bytes)
            .ok_or_else(|| invalid("TransferOffer total size is out of range".to_string()))?;
    }
    Ok(total_bytes)
}

/// Returns `clean_rel`, or a ` (n)`-suffixed variant of it, such that no two files of one offer
/// share a path (compared case-insensitively). Two picked files with the same name would
/// otherwise be staged into one partial file on the receiver.
fn unique_offer_relative_path(clean_rel: &str, seen_lower: &mut HashSet<String>) -> String {
    if seen_lower.insert(clean_rel.to_lowercase()) {
        return clean_rel.to_string();
    }
    let (dir, name) = match clean_rel.rfind('/') {
        Some(idx) => (&clean_rel[..=idx], &clean_rel[idx + 1..]),
        None => ("", clean_rel),
    };
    let (stem, ext) = match name.rfind('.') {
        Some(idx) if idx > 0 => (&name[..idx], &name[idx..]),
        _ => (name, ""),
    };
    let mut counter = 1u32;
    loop {
        let candidate = format!("{dir}{stem} ({counter}){ext}");
        if seen_lower.insert(candidate.to_lowercase()) {
            return candidate;
        }
        counter = counter.saturating_add(1);
    }
}

pub(crate) async fn build_outgoing_manifests(
    sender_core: &NexSendCore,
    tid: &str,
    files: &[OutgoingFileSpec],
    effective_chunk_size: u32,
) -> CoreResult<(Vec<TransferItemManifest>, u64)> {
    let mut manifests = Vec::with_capacity(files.len());
    let mut total_bytes = 0u64;
    let mut offer_thumbs_count = 0usize;
    let mut offer_thumbs_b64_bytes = 0usize;
    let mut offered_file_paths: HashSet<String> = HashSet::with_capacity(files.len());
    for spec in files {
        if sender_core.is_transfer_stopped(tid) {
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
        if spec.content_kind == TransferContentKind::Directory {
            if !meta.is_dir() {
                return Err(CoreError::IoError {
                    message: format!(
                        "Expected directory at source path: {}",
                        spec.local_disk_path.display()
                    ),
                });
            }
            let modified_unix_ms = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64);
            manifests.push(TransferItemManifest {
                file_id: spec.file_id.clone(),
                relative_path: clean_rel,
                size_bytes: 0,
                mime_type: "inode/directory".to_string(),
                content_kind: TransferContentKind::Directory,
                total_chunks: 0,
                full_file_blake3_hex: compute_blake3_hex(&[]),
                thumbnail_base64: None,
                is_executable_warning: false,
                modified_unix_ms,
            });
            continue;
        }
        let exec_warn = is_executable_or_risky(&clean_rel);
        let (size_bytes, full_file_blake3_hex) = stream_hash_file_cancellable(
            &spec.local_disk_path,
            || sender_core.is_transfer_stopped(tid),
        )
        .await?;
        total_bytes += size_bytes;
        let total_chunks = if size_bytes == 0 {
            1
        } else {
            size_bytes.div_ceil(effective_chunk_size as u64) as u32
        };
        let modified_unix_ms = fs::metadata(&spec.local_disk_path)
            .await
            .ok()
            .and_then(|m| m.modified().ok())
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_millis() as u64);
        let thumbnail_base64 = if let Some(staged_b64) = sender_core
            .staged_thumbnail_for_item(&spec.file_id, &clean_rel)
            .filter(|s| !s.is_empty())
        {
            if offer_thumbs_b64_bytes.saturating_add(staged_b64.len())
                <= MAX_OFFER_THUMBNAILS_TOTAL_B64_BYTES
            {
                offer_thumbs_b64_bytes += staged_b64.len();
                offer_thumbs_count += 1;
                Some(staged_b64)
            } else {
                None
            }
        } else if offer_thumbs_count < MAX_OFFER_THUMBNAILS_COUNT {
            maybe_encode_small_image_thumbnail(
                &spec.local_disk_path,
                &clean_rel,
                size_bytes,
                &mut offer_thumbs_count,
                &mut offer_thumbs_b64_bytes,
            )
            .await
        } else {
            None
        };
        manifests.push(TransferItemManifest {
            file_id: spec.file_id.clone(),
            relative_path: unique_offer_relative_path(&clean_rel, &mut offered_file_paths),
            size_bytes,
            mime_type: spec.mime_type.clone(),
            content_kind: spec.content_kind,
            total_chunks,
            full_file_blake3_hex,
            thumbnail_base64,
            is_executable_warning: exec_warn,
            modified_unix_ms,
        });
    }
    Ok((manifests, total_bytes))
}

/// Sends one or more files from disk over an already-connected `TcpStream` (direct LAN or spliced E2EE Relay),
/// running the full `EncryptedPeerChannel` handshake, SAS/key-pinning check, chunk resume, and BLAKE3 verification.
pub async fn send_files_over_stream(
    sender_core: &NexSendCore,
    stream: TcpStream,
    transport_kind: TransportKind,
    transfer_id: impl Into<String>,
    files: &[OutgoingFileSpec],
    chunk_size_bytes: u32,
) -> CoreResult<CompletedLanTransfer> {
    let tid = transfer_id.into();
    let effective_chunk_size =
        resolve_effective_chunk_size(sender_core, transport_kind, chunk_size_bytes);
    let (manifests, total_bytes) =
        build_outgoing_manifests(sender_core, &tid, files, effective_chunk_size).await?;
    send_files_over_stream_prepared(
        sender_core,
        stream,
        transport_kind,
        tid,
        files,
        manifests,
        total_bytes,
        effective_chunk_size,
    )
    .await
}

/// Sends one or more files from disk to a peer (routing through `ProtocolRegistry` if the
/// endpoint belongs to an external compatibility protocol, or native encrypted LAN otherwise).
pub async fn send_files_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    files: &[OutgoingFileSpec],
    chunk_size_bytes: u32,
) -> CoreResult<CompletedLanTransfer> {
    let tid = transfer_id.into();
    let endpoint = target_addr.to_string();
    crate::protocol_adapter::send_files_to_peer_endpoint(
        sender_core,
        &endpoint,
        &tid,
        files,
        chunk_size_bytes,
    )
    .await
}

/// Sends one or more files from disk to a remote native NexSend peer over an encrypted LAN connection,
/// supporting live progress/pause/cancel, chunk-level resume, and full BLAKE3 integrity verification.
pub(crate) async fn send_files_over_native_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    files: &[OutgoingFileSpec],
    chunk_size_bytes: u32,
) -> CoreResult<CompletedLanTransfer> {
    let tid = transfer_id.into();
    let transport_kind = sender_core.transport_kind_for_addr(target_addr);
    let effective_chunk_size =
        resolve_effective_chunk_size(sender_core, transport_kind, chunk_size_bytes);

    // 1. Build manifests from disk files BEFORE opening the TCP connection so multi-GB file hashing
    // never leaves an open peer socket sitting idle against SOCKET_IO_TIMEOUT.
    let (manifests, total_bytes) =
        build_outgoing_manifests(sender_core, &tid, files, effective_chunk_size).await?;

    let mut decision_rx = sender_core.subscribe_decisions();
    let stream =
        connect_tcp_cancellable(sender_core, &tid, target_addr, &mut decision_rx).await?;
    // The connection may have come up on another address of the same device.
    let transport_kind = stream
        .peer_addr()
        .map_or(transport_kind, |addr| sender_core.transport_kind_for_addr(addr));

    send_files_over_stream_prepared(
        sender_core,
        stream,
        transport_kind,
        tid,
        files,
        manifests,
        total_bytes,
        effective_chunk_size,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub(crate) async fn send_files_over_stream_prepared(
    sender_core: &NexSendCore,
    stream: TcpStream,
    transport_kind: TransportKind,
    tid: String,
    files: &[OutgoingFileSpec],
    manifests: Vec<TransferItemManifest>,
    total_bytes: u64,
    effective_chunk_size: u32,
) -> CoreResult<CompletedLanTransfer> {
    let local_id = sender_core.local_identity();
    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;

    if sender_core.is_transfer_stopped(&tid) {
        return Err(CoreError::IoError {
            message: "Cancelled by sender".to_string(),
        });
    }

    // 2. Exchange signed Hello / HelloAck, enforce key pinning & blocked peer check, and run PairVerify if needed
    sender_core.verify_outgoing_peer_identity(&tid, &channel.peer_profile)?;
    let agreed_caps = initiator_hello_and_sas(sender_core, &mut channel, &local_id).await?;
    send_files_over_established_channel(
        sender_core,
        &mut channel,
        &local_id,
        &agreed_caps,
        transport_kind,
        tid,
        files,
        manifests,
        total_bytes,
        effective_chunk_size,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub(crate) async fn send_files_over_established_channel(
    sender_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    local_id: &LocalDeviceIdentity,
    agreed_caps: &[String],
    transport_kind: TransportKind,
    tid: String,
    files: &[OutgoingFileSpec],
    manifests: Vec<TransferItemManifest>,
    mut total_bytes: u64,
    effective_chunk_size: u32,
) -> CoreResult<CompletedLanTransfer> {
    let mut decision_rx = sender_core.subscribe_decisions();
    let use_binary_v2 = agreed_caps.iter().any(|c| c == capabilities::BINARY_CHUNK_V2);
    let use_deflate = agreed_caps.iter().any(|c| c == capabilities::DEFLATE_V1);

    sender_core.register_outgoing_transfer_with_chunk_size(
        &tid,
        &channel.peer_profile,
        transport_kind,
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
            text_preview: None,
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
        accepted_file_ids,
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

    let active_pairs: Vec<(&OutgoingFileSpec, &TransferItemManifest)> =
        if let Some(ref subset) = accepted_file_ids {
            let allowed: std::collections::HashSet<&str> =
                subset.iter().map(String::as_str).collect();
            let filtered: Vec<(&OutgoingFileSpec, &TransferItemManifest)> = files
                .iter()
                .zip(manifests.iter())
                .filter(|(s, _)| allowed.contains(s.file_id.as_str()))
                .collect();
            if filtered.is_empty() {
                let msg = "Receiver accepted zero offered files".to_string();
                sender_core.fail_transfer(&tid, &msg);
                return Err(CoreError::IoError { message: msg });
            }
            total_bytes = filtered.iter().map(|(_, m)| m.size_bytes).sum();
            sender_core.apply_accepted_file_subset(&tid, subset, now_unix_ms());
            filtered
        } else {
            files.iter().zip(manifests.iter()).collect()
        };

    // 4. Stream unreceived chunks for each file using constant-RAM buffered reads, pipelined window,
    // non-blocking per-file pause deferral, adaptive DEFLATE + binary-chunk-v2,
    // bandwidth rate limiting, and automatic corrupted-chunk retransmission.
    decision_rx.borrow_and_update();
    let mut sent_local_pause = false;
    let mut chunk_buf = Vec::new();
    let mut in_flight: VecDeque<(String, u32, u64)> = VecDeque::with_capacity(CHUNK_PIPELINE_WINDOW);
    let mut resend_queue: VecDeque<(String, u32)> = VecDeque::new();
    let mut retry_counts: BTreeMap<(String, u32), u8> = BTreeMap::new();
    let limiter_core = sender_core.clone();
    let upload_limiter = AsyncBandwidthLimiter::new(move || limiter_core.max_upload_bytes_per_sec());
    let spec_by_id: BTreeMap<&str, (&OutgoingFileSpec, &TransferItemManifest)> = active_pairs
        .iter()
        .map(|&(s, m)| (s.file_id.as_str(), (s, m)))
        .collect();

    let mut work_queue: VecDeque<(&OutgoingFileSpec, &TransferItemManifest, u32)> = active_pairs
        .iter()
        .map(|&(s, m)| (s, m, 0u32))
        .collect();
    let mut deferred_specs: VecDeque<(&OutgoingFileSpec, &TransferItemManifest, u32)> =
        VecDeque::new();

    while !work_queue.is_empty() || !deferred_specs.is_empty() {
        let (spec, manifest, start_chunk) = if let Some(next_item) = work_queue.pop_front() {
            next_item
        } else {
            while !in_flight.is_empty() {
                await_pipelined_chunk_ack(
                    sender_core,
                    channel,
                    &tid,
                    None,
                    &mut decision_rx,
                    &mut sent_local_pause,
                    &mut in_flight,
                    &mut resend_queue,
                    &mut retry_counts,
                )
                .await?;
            }
            wait_for_deferred_file_resume(
                sender_core,
                channel,
                &tid,
                &mut deferred_specs,
                &mut decision_rx,
                &mut sent_local_pause,
            )
            .await?
        };

        if spec.content_kind == TransferContentKind::Directory || manifest.total_chunks == 0 {
            wait_sender_whole_transfer_active(
                sender_core,
                channel,
                &tid,
                &mut decision_rx,
                &mut sent_local_pause,
            )
            .await?;
            continue;
        }

        // Check per-file pause before opening disk file so already-paused files defer with zero I/O
        if matches!(
            sender_core.transfer_pause_state(&tid, Some(&spec.file_id)),
            Some((status, true)) if status != TransferStatus::Paused
                && !matches!(
                    status,
                    TransferStatus::Cancelled
                        | TransferStatus::Declined
                        | TransferStatus::Failed { .. }
                )
        ) {
            deferred_specs.push_back((spec, manifest, start_chunk));
            continue;
        }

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

        for chunk_index in start_chunk..manifest.total_chunks {
            match sender_core.transfer_pause_state(&tid, Some(&spec.file_id)) {
                Some((TransferStatus::Paused, _))
                | Some((TransferStatus::Cancelled, _))
                | Some((TransferStatus::Declined, _))
                | Some((TransferStatus::Failed { .. }, _))
                | None => {
                    while !in_flight.is_empty() {
                        await_pipelined_chunk_ack(
                            sender_core,
                            channel,
                            &tid,
                            None,
                            &mut decision_rx,
                            &mut sent_local_pause,
                            &mut in_flight,
                            &mut resend_queue,
                            &mut retry_counts,
                        )
                        .await?;
                    }
                }
                Some((_, true)) => {
                    // Single file is paused while whole transfer remains active —
                    // defer remaining chunks of this file and immediately send unpaused files first!
                    deferred_specs.push_back((spec, manifest, chunk_index));
                    break;
                }
                _ => {}
            }

            wait_sender_whole_transfer_active(
                sender_core,
                channel,
                &tid,
                &mut decision_rx,
                &mut sent_local_pause,
            )
            .await?;

            // Re-check per-file pause after waking from any whole-transfer pause
            if matches!(
                sender_core.transfer_pause_state(&tid, Some(&spec.file_id)),
                Some((status, true)) if status != TransferStatus::Paused
            ) {
                deferred_specs.push_back((spec, manifest, chunk_index));
                break;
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

            while in_flight.len() >= CHUNK_PIPELINE_WINDOW {
                await_pipelined_chunk_ack(
                    sender_core,
                    channel,
                    &tid,
                    None,
                    &mut decision_rx,
                    &mut sent_local_pause,
                    &mut in_flight,
                    &mut resend_queue,
                    &mut retry_counts,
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
            if let Err(e) = send_encoded_chunk(
                channel,
                &upload_limiter,
                &tid,
                &spec.file_id,
                chunk_index,
                offset,
                slice,
                allow_compress,
                use_deflate,
                use_binary_v2,
            )
            .await
            {
                sender_core.fail_transfer(&tid, e.to_string());
                return Err(e);
            }

            in_flight.push_back((spec.file_id.clone(), chunk_index, slice_len as u64));
        }
    }

    while !in_flight.is_empty() || !resend_queue.is_empty() {
        while let Some((retry_fid, retry_cid)) = resend_queue.pop_front() {
            let Some(&(rspec, rmanifest)) = spec_by_id.get(retry_fid.as_str()) else {
                continue;
            };
            while in_flight.len() >= CHUNK_PIPELINE_WINDOW {
                await_pipelined_chunk_ack(
                    sender_core,
                    channel,
                    &tid,
                    Some(&retry_fid),
                    &mut decision_rx,
                    &mut sent_local_pause,
                    &mut in_flight,
                    &mut resend_queue,
                    &mut retry_counts,
                )
                .await?;
            }
            wait_sender_active_and_handle_remote(
                sender_core,
                channel,
                &tid,
                &retry_fid,
                &mut decision_rx,
                &mut sent_local_pause,
            )
            .await?;

            let offset = (retry_cid as u64) * (effective_chunk_size as u64);
            let end = (offset + (effective_chunk_size as u64)).min(rmanifest.size_bytes);
            let slice_len = (end - offset) as usize;
            chunk_buf.resize(slice_len, 0);
            if slice_len > 0 {
                let mut rfile = fs::File::open(&rspec.local_disk_path)
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                rfile
                    .seek(std::io::SeekFrom::Start(offset))
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                rfile
                    .read_exact(&mut chunk_buf)
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
            }
            let slice = &chunk_buf[..];
            let allow_compress =
                should_attempt_compression(&rspec.relative_path, &rspec.mime_type);
            if let Err(e) = send_encoded_chunk(
                channel,
                &upload_limiter,
                &tid,
                &retry_fid,
                retry_cid,
                offset,
                slice,
                allow_compress,
                use_deflate,
                use_binary_v2,
            )
            .await
            {
                sender_core.fail_transfer(&tid, e.to_string());
                return Err(e);
            }
            in_flight.push_back((retry_fid, retry_cid, slice_len as u64));
        }

        if !in_flight.is_empty() {
            await_pipelined_chunk_ack(
                sender_core,
                channel,
                &tid,
                None,
                &mut decision_rx,
                &mut sent_local_pause,
                &mut in_flight,
                &mut resend_queue,
                &mut retry_counts,
            )
            .await?;
        }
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
            _ = tokio::time::sleep(PAUSE_KEEPALIVE_INTERVAL), if is_paused => {
                let _ = channel
                    .send_frame(&ProtocolFrame::TransferControl {
                        transfer_id: tid.clone(),
                        action: TransferControlAction::Pause { file_id: None },
                    })
                    .await;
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
            let sent_paths: Vec<String> = active_pairs
                .iter()
                .map(|(f, _)| f.local_disk_path.to_string_lossy().into_owned())
                .collect();
            sender_core.complete_outgoing_transfer_with_paths(&tid, Some(sent_paths), now_unix_ms());
            Ok(CompletedLanTransfer {
                transfer_id: tid,
                peer_profile: channel.peer_profile.clone(),
                sas: channel.sas.clone(),
                saved_files: active_pairs
                    .iter()
                    .map(|(f, _)| f.local_disk_path.clone())
                    .collect(),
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

/// Sends an instant text/URL snippet over an encrypted LAN peer connection (routing external
/// compatibility endpoints cleanly via `ProtocolRegistry`).
pub async fn send_text_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    text_content: &str,
) -> CoreResult<CompletedLanTransfer> {
    let tid = transfer_id.into();
    let endpoint = target_addr.to_string();
    crate::protocol_adapter::send_text_to_peer_endpoint(sender_core, &endpoint, &tid, text_content)
        .await
}

/// Sends an instant text/URL snippet over a native encrypted NexSend LAN peer connection.
pub(crate) async fn send_text_over_native_lan(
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
    sender_core.verify_outgoing_peer_identity(&tid, &channel.peer_profile)?;
    let _agreed_caps = initiator_hello_and_sas(sender_core, &mut channel, &local_id).await?;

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
        modified_unix_ms: Some(now_unix_ms()),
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

/// Sends an End-to-End Encrypted `ClipboardSyncPush` frame to a `TrustLevel::MyDevice` peer.
pub async fn send_clipboard_push_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    text_content: &str,
    timestamp_unix_ms: u64,
) -> CoreResult<()> {
    let stream =
        connect_tcp_first_reachable(sender_core.connect_candidates(None, target_addr)).await?;
    send_clipboard_push_over_stream(sender_core, stream, text_content, timestamp_unix_ms).await
}

/// Sends an End-to-End Encrypted `ClipboardSyncPush` frame over an established `TcpStream`.
pub async fn send_clipboard_push_over_stream(
    sender_core: &NexSendCore,
    stream: TcpStream,
    text_content: &str,
    timestamp_unix_ms: u64,
) -> CoreResult<()> {
    let local_id = sender_core.local_identity();
    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;
    let _agreed_caps = initiator_hello_and_sas(sender_core, &mut channel, &local_id).await?;
    channel
        .send_frame(&ProtocolFrame::ClipboardSyncPush {
            sender_device_id: local_id.profile.device_id.clone(),
            text_content: text_content.to_string(),
            timestamp_unix_ms,
        })
        .await?;
    match channel.recv_frame().await? {
        ProtocolFrame::TransferVerified {
            all_files_verified: true,
            ..
        } => Ok(()),
        ProtocolFrame::Error { human_message, .. } => Err(CoreError::DeviceBlocked {
            device_id: human_message,
        }),
        other => Err(CoreError::IoError {
            message: format!("Unexpected response to ClipboardSyncPush: {other:?}"),
        }),
    }
}

/// Synchronizes a Group Room's `dropped_items` manifest over `EncryptedPeerChannel`.
pub async fn send_room_manifest_sync_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    room_code: &str,
    dropped_items: Vec<crate::rooms_and_relay::RoomDroppedItem>,
) -> CoreResult<()> {
    let stream =
        connect_tcp_first_reachable(sender_core.connect_candidates(None, target_addr)).await?;
    let local_id = sender_core.local_identity();
    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;
    let _agreed_caps = initiator_hello_and_sas(sender_core, &mut channel, &local_id).await?;
    channel
        .send_frame(&ProtocolFrame::RoomManifestSync {
            room_code: room_code.to_string(),
            sender: local_id.profile,
            dropped_items,
        })
        .await?;
    match channel.recv_frame().await? {
        ProtocolFrame::TransferVerified {
            all_files_verified: true,
            ..
        } => Ok(()),
        other => Err(CoreError::IoError {
            message: format!("Unexpected response to RoomManifestSync: {other:?}"),
        }),
    }
}

/// Synchronizes `RoomManifestSync` and delivers the room drop snippet over a single `EncryptedPeerChannel`.
pub async fn send_room_drop_and_sync_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    room_code: &str,
    dropped_items: Vec<crate::rooms_and_relay::RoomDroppedItem>,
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
    sender_core.verify_outgoing_peer_identity(&tid, &channel.peer_profile)?;
    let _agreed_caps = initiator_hello_and_sas(sender_core, &mut channel, &local_id).await?;

    channel
        .send_frame(&ProtocolFrame::RoomManifestSync {
            room_code: room_code.to_string(),
            sender: local_id.profile.clone(),
            dropped_items,
        })
        .await?;
    let _ = channel.recv_frame().await?;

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
        modified_unix_ms: Some(now_unix_ms()),
    };
    let txt_chunk_size = raw_bytes.len().max(1) as u32;
    let transport_kind = sender_core.transport_kind_for_addr(target_addr);
    sender_core.register_outgoing_transfer_with_chunk_size(
        &tid,
        &channel.peer_profile,
        transport_kind,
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
            chunk_size_bytes: txt_chunk_size,
            text_preview: Some(text_content.to_string()),
        })
        .await?;
    let ProtocolFrame::TransferDecision {
        choice,
        decline_reason,
        ..
    } = channel.recv_frame().await?
    else {
        return Err(CoreError::IoError {
            message: "Expected TransferDecision frame".to_string(),
        });
    };
    if choice == ReceiverDecisionChoice::Decline {
        let msg = decline_reason.unwrap_or_else(|| "Receiver declined room drop".to_string());
        sender_core.fail_transfer(&tid, &msg);
        return Err(CoreError::IoError { message: msg });
    }
    channel
        .send_frame(&ProtocolFrame::ChunkData {
            transfer_id: tid.clone(),
            file_id: file_id.clone(),
            chunk_index: 0,
            offset_bytes: 0,
            blake3_hex: full_hash,
            compressed: false,
            payload_base64: BASE64.encode(raw_bytes),
        })
        .await?;
    match channel.recv_frame().await? {
        ProtocolFrame::ChunkAck {
            verified_ok: true, ..
        } => {}
        _ => {
            sender_core.fail_transfer(&tid, "Receiver rejected room drop integrity");
            return Err(CoreError::ChunkIntegrityMismatch {
                file_id,
                chunk_index: 0,
            });
        }
    }
    let _ = sender_core.mark_outgoing_chunk_acked(
        &tid,
        &file_id,
        0,
        raw_bytes.len() as u64,
        now_unix_ms(),
    );
    channel
        .send_frame(&ProtocolFrame::TransferComplete {
            transfer_id: tid.clone(),
        })
        .await?;
    match channel.recv_frame().await? {
        ProtocolFrame::TransferVerified {
            all_files_verified: true,
            ..
        } => {}
        _ => {
            sender_core.fail_transfer(&tid, "Receiver failed final verification for room drop");
            return Err(CoreError::IoError {
                message: "Receiver failed final verification for room drop".to_string(),
            });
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
    receive_stream_with_transport(
        receiver_core,
        stream,
        TransportKind::Lan,
        save_dir,
        pre_existing_resume_bitmap,
    )
    .await
}

/// Handles an incoming encrypted peer TCP `stream` over `transport_kind` (`Lan` or `Relay`),
/// supporting `ClipboardSyncPush`, `RoomManifestSync`, `FolderSyncQuery` / `FolderSyncPlan`,
/// receiver consent, `.nexsend.part` resume, and full BLAKE3 root verification.
pub async fn receive_stream_with_transport(
    receiver_core: &NexSendCore,
    stream: TcpStream,
    transport_kind: TransportKind,
    save_dir: &Path,
    pre_existing_resume_bitmap: BTreeMap<String, Vec<u32>>,
) -> CoreResult<Option<CompletedLanTransfer>> {
    let mut registered_transfer_id: Option<String> = None;
    let result = receive_stream_with_transport_inner(
        receiver_core,
        stream,
        transport_kind,
        save_dir,
        pre_existing_resume_bitmap,
        &mut registered_transfer_id,
    )
    .await;
    if let (Err(err), Some(transfer_id)) = (&result, &registered_transfer_id) {
        // Whatever ended the connection (disk full, permission denied, a dropped socket), the
        // session this connection registered must not stay "in progress" forever. This is a
        // no-op when the failing path already settled the session.
        receiver_core.fail_transfer(transfer_id, err.to_string());
    }
    result
}

/// Body of [`receive_stream_with_transport`]. Sets `registered_transfer_id` once this
/// connection owns a transfer session in the core.
async fn receive_stream_with_transport_inner(
    receiver_core: &NexSendCore,
    stream: TcpStream,
    transport_kind: TransportKind,
    save_dir: &Path,
    pre_existing_resume_bitmap: BTreeMap<String, Vec<u32>>,
    registered_transfer_id: &mut Option<String>,
) -> CoreResult<Option<CompletedLanTransfer>> {
    ensure_no_symlink_root(save_dir).await?;
    let local_id = receiver_core.local_identity();
    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, false).await?;

    let Some((agreed_capabilities, selected_version)) =
        responder_hello_and_sas(receiver_core, &mut channel, &local_id).await?
    else {
        return Ok(None);
    };
    let _ = (agreed_capabilities, selected_version);

    // 2. Process pre-offer or standalone frames (`RoomManifestSync`, `ClipboardSyncPush`, `FolderSyncQuery`)
    // and then evaluate `TransferOffer` consent in `NexSendCore`.
    // Paths the receiver itself asked for in a folder-sync plan. Only those may replace an
    // existing file regardless of the user's conflict policy.
    let mut delta_sync_planned_paths: Option<HashSet<String>> = None;
    let offer = loop {
        let Some(next_frame) = channel
            .recv_optional_first_frame_with_timeout(SOCKET_IO_TIMEOUT)
            .await?
        else {
            return Ok(None);
        };
        match next_frame {
            ProtocolFrame::RoomManifestSync {
                room_code,
                sender,
                dropped_items,
            } => {
                if sender.device_id != channel.peer_profile.device_id {
                    return Err(CoreError::AuthenticationFailed);
                }
                receiver_core.apply_incoming_room_manifest_sync(&room_code, sender, dropped_items);
                channel
                    .send_frame(&ProtocolFrame::TransferVerified {
                        transfer_id: format!("room-sync-{room_code}"),
                        all_files_verified: true,
                        summary_message: "Room manifest synchronized".to_string(),
                    })
                    .await?;
            }
            ProtocolFrame::ClipboardSyncPush {
                sender_device_id,
                text_content,
                ..
            } => {
                if sender_device_id != channel.peer_profile.device_id {
                    return Err(CoreError::AuthenticationFailed);
                }
                match receiver_core.handle_incoming_clipboard_push(
                    &channel.peer_profile,
                    &text_content,
                ) {
                    Ok(_) => {
                        channel
                            .send_frame(&ProtocolFrame::TransferVerified {
                                transfer_id: "clipboard-sync".to_string(),
                                all_files_verified: true,
                                summary_message: "Clipboard synchronized".to_string(),
                            })
                            .await?;
                        return Ok(None);
                    }
                    Err(err) => {
                        let _ = channel
                            .send_frame(&ProtocolFrame::Error {
                                code: "clipboard_rejected".to_string(),
                                human_message: err.user_message(),
                            })
                            .await;
                        return Err(err);
                    }
                }
            }
            ProtocolFrame::FolderSyncQuery {
                root_folder,
                entries,
            } => {
                // Comparing the query against local files tells the sender which paths exist here
                // and whether their contents match, all before the user has agreed to anything,
                // and lets the following offer replace files in place. That is reserved for
                // devices the user has marked as trusted. Anyone else gets a plan that asks for
                // everything (no local file is examined) and an ordinary transfer that follows
                // the user's own conflict policy.
                let peer_is_trusted =
                    receiver_core.is_peer_trusted(&channel.peer_profile.device_id);
                let (needed_relative_paths, skipped_unchanged_count) = if peer_is_trusted {
                    crate::folder_sync::evaluate_receiver_folder_delta(
                        receiver_core,
                        save_dir,
                        &channel.peer_profile.display_name,
                        &root_folder,
                        &entries,
                    )
                    .await?
                } else {
                    let everything = entries
                        .iter()
                        .filter_map(|entry| sanitize_relative_path(&entry.relative_path).ok())
                        .collect::<Vec<String>>();
                    (everything, 0)
                };
                let has_needed = !needed_relative_paths.is_empty();
                let planned_paths: HashSet<String> = if peer_is_trusted {
                    needed_relative_paths.iter().cloned().collect()
                } else {
                    HashSet::new()
                };
                channel
                    .send_frame(&ProtocolFrame::FolderSyncPlan {
                        needed_relative_paths,
                        skipped_unchanged_count,
                    })
                    .await?;
                if !has_needed {
                    return Ok(None);
                }
                delta_sync_planned_paths = Some(planned_paths);
            }
            ProtocolFrame::TransferComplete { .. } => {
                return Ok(None);
            }
            other => break other,
        }
    };
    let ProtocolFrame::TransferOffer {
        transfer_id,
        mut items,
        chunk_size_bytes,
        text_preview,
        ..
    } = offer
    else {
        return Err(CoreError::IoError {
            message: "Expected TransferOffer frame".to_string(),
        });
    };

    // The peer's own `total_bytes` is not trusted: the storage check and progress accounting
    // use the checked sum of the item sizes.
    let mut total_bytes = validate_incoming_offer(&transfer_id, &items, chunk_size_bytes)?;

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
        transport_kind,
        chunk_size_bytes,
        &channel.sas_context_bytes,
        false,
        Some(save_dir),
        now,
    )?;
    *registered_transfer_id = Some(transfer_id.clone());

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
                accepted_file_ids: None,
            })
            .await;
        return Ok(None);
    }

    let (override_dir_opt, accepted_ids_opt) =
        receiver_core.incoming_transfer_consent_options(&transfer_id);
    if let Some(ref subset) = accepted_ids_opt {
        let allowed: std::collections::HashSet<&str> = subset.iter().map(String::as_str).collect();
        items.retain(|i| allowed.contains(i.file_id.as_str()));
        total_bytes = items.iter().map(|i| i.size_bytes).sum();
    }
    let (effective_save_dir_buf, has_override_save_dir) = if let Some(override_dir) = override_dir_opt {
        if let Err(e) = ensure_no_symlink_root(&override_dir).await {
            receiver_core.fail_transfer(&transfer_id, e.to_string());
            return Err(e);
        }
        if let Err(e) = fs::create_dir_all(&override_dir).await {
            let err = CoreError::IoError {
                message: e.to_string(),
            };
            receiver_core.fail_transfer(&transfer_id, err.to_string());
            return Err(err);
        }
        let core_storage_override = receiver_core.clone();
        let override_clone = override_dir.clone();
        let override_storage_res = tokio::task::spawn_blocking(move || {
            core_storage_override.verify_sufficient_storage(&override_clone, total_bytes)
        })
        .await
        .map_err(|e| CoreError::IoError {
            message: format!("Storage check task failed: {e}"),
        })?;
        if let Err(e) = override_storage_res {
            receiver_core.fail_transfer(&transfer_id, e.to_string());
            let _ = channel
                .send_frame(&ProtocolFrame::TransferDecision {
                    transfer_id: transfer_id.clone(),
                    choice: ReceiverDecisionChoice::Decline,
                    completed_chunks_by_file: BTreeMap::new(),
                    decline_reason: Some(e.user_message()),
                    accepted_file_ids: None,
                })
                .await;
            return Err(e);
        }
        (override_dir, true)
    } else {
        (save_dir.to_path_buf(), false)
    };
    let save_dir: &Path = &effective_save_dir_buf;
    if has_override_save_dir {
        // The plan compared the files with those in the usual folder. Files of the same name in
        // the folder chosen now are other files.
        delta_sync_planned_paths = None;
    }

    // Load & validate ResumeJournal parameters against this offer before trusting prior chunks.
    // Supports explicit transfer_id lookup as well as deterministic content-addressed lookup across retries.
    let expected_hashes: BTreeMap<String, String> = items
        .iter()
        .map(|i| (i.file_id.clone(), i.full_file_blake3_hex.clone()))
        .collect();
    let expected_paths: BTreeMap<String, String> = items
        .iter()
        .filter_map(|i| {
            sanitize_relative_path(&i.relative_path)
                .ok()
                .map(|clean| (i.file_id.clone(), clean))
        })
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
            let hashes_match_exact = (loaded.file_hashes.is_empty()
                || loaded.file_hashes == expected_hashes)
                && (loaded.file_paths.is_empty() || loaded.file_paths == expected_paths);
            if hashes_match_exact {
                if loaded.file_hashes.is_empty() {
                    loaded.file_hashes = expected_hashes.clone();
                }
                if loaded.file_paths.is_empty() {
                    loaded.file_paths = expected_paths.clone();
                }
                loaded
            } else {
                let mut loaded_vals: Vec<&str> =
                    loaded.file_hashes.values().map(String::as_str).collect();
                let mut exp_vals: Vec<&str> =
                    expected_hashes.values().map(String::as_str).collect();
                loaded_vals.sort_unstable();
                exp_vals.sort_unstable();
                let unique_hashes_count = exp_vals
                    .iter()
                    .copied()
                    .collect::<BTreeSet<&str>>()
                    .len();
                let can_remap = loaded_vals == exp_vals
                    && (!loaded.file_paths.is_empty()
                        || unique_hashes_count == expected_hashes.len());
                if can_remap {
                    let mut remapped_chunks: BTreeMap<String, BTreeSet<u32>> = BTreeMap::new();
                    let mut used_new_ids: BTreeSet<String> = BTreeSet::new();
                    for (old_fid, old_hash) in &loaded.file_hashes {
                        let old_rel = loaded.file_paths.get(old_fid);
                        if let Some((new_fid, _)) = expected_hashes.iter().find(|(nfid, nhash)| {
                            if *nhash != old_hash || used_new_ids.contains(*nfid) {
                                return false;
                            }
                            match old_rel {
                                Some(op) => expected_paths.get(*nfid) == Some(op),
                                None => true,
                            }
                        }) {
                            used_new_ids.insert(new_fid.clone());
                            if let Some(chunks) = loaded.verified_chunks.get(old_fid) {
                                remapped_chunks.insert(new_fid.clone(), chunks.clone());
                            }
                        }
                    }
                    loaded.file_hashes = expected_hashes.clone();
                    loaded.file_paths = expected_paths.clone();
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
                    j.file_paths = expected_paths.clone();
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
            j.file_paths = expected_paths.clone();
            j
        }
        None => {
            let mut j = ResumeJournal::new(
                &resume_storage_id,
                &channel.peer_profile.device_id,
                chunk_size_bytes,
            );
            j.file_hashes = expected_hashes.clone();
            j.file_paths = expected_paths.clone();
            j
        }
    };
    for item in &items {
        if item.content_kind == TransferContentKind::Directory || item.total_chunks == 0 {
            continue;
        }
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
            match fs::metadata(&part_path).await {
                Ok(meta) if meta.is_file() => {
                    let actual_len = meta.len();
                    if let Some(done_set) = journal.verified_chunks.get_mut(&item.file_id) {
                        done_set.retain(|&idx| {
                            let required_end = ((idx as u64 + 1)
                                .saturating_mul(chunk_size_bytes as u64))
                            .min(item.size_bytes);
                            actual_len >= required_end
                        });
                    }
                }
                _ => {
                    journal.verified_chunks.remove(&item.file_id);
                }
            }
        }
    }
    for (fid, indices) in &pre_existing_resume_bitmap {
        for &idx in indices {
            journal.record_verified_chunk(fid, idx);
        }
    }
    let user_conflict_policy = receiver_core.conflict_resolution_policy();
    let conflict_policy = if delta_sync_planned_paths.is_some() {
        ConflictResolutionPolicy::Overwrite
    } else {
        user_conflict_policy
    };
    let mut skipped_identical_paths: BTreeMap<String, PathBuf> = BTreeMap::new();
    if conflict_policy == ConflictResolutionPolicy::SkipIdentical {
        for item in &items {
            if item.content_kind == TransferContentKind::Directory || item.total_chunks == 0 {
                continue;
            }
            if let Some(existing_dest) = find_identical_existing_dest(
                receiver_core,
                save_dir,
                has_override_save_dir,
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

    // Track single-pass incremental BLAKE3 hashers for fresh files so final verification
    // completes in O(1) without re-reading multi-GB `.part` files from disk.
    let mut incremental_hashers: BTreeMap<String, IncrementalFileHasher> = BTreeMap::new();
    for item in &items {
        if item.content_kind != TransferContentKind::Directory
            && !skipped_identical_paths.contains_key(&item.file_id)
            && merged_resume_bitmap
                .get(&item.file_id)
                .is_none_or(|done| done.is_empty())
        {
            incremental_hashers.insert(
                item.file_id.clone(),
                IncrementalFileHasher {
                    hasher: blake3::Hasher::new(),
                    next_chunk: 0,
                    total_bytes_hashed: 0,
                },
            );
        }
    }

    if let Err(e) = channel
        .send_frame(&ProtocolFrame::TransferDecision {
            transfer_id: transfer_id.clone(),
            choice: decision,
            completed_chunks_by_file: merged_resume_bitmap,
            decline_reason: None,
            accepted_file_ids: accepted_ids_opt,
        })
        .await
    {
        receiver_core.fail_transfer(&transfer_id, e.to_string());
        return Err(e);
    }

    fs::create_dir_all(save_dir).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    // 3. Receive BinaryChunk (`0xB2`) or JSON ChunkData frames (plus TransferControl cancel/pause)
    // and stream directly to `.nexsend.<id>.part` with single-pass BLAKE3 + QoS rate limiting.
    let mut verified_since_save = 0u32;
    let mut decision_rx = receiver_core.subscribe_decisions();
    let mut sent_local_pause = false;
    let mut open_part_files: BTreeMap<String, tokio::fs::File> = BTreeMap::new();
    let rx_limiter_core = receiver_core.clone();
    let download_limiter =
        AsyncBandwidthLimiter::new(move || rx_limiter_core.max_download_bytes_per_sec());
    loop {
        let wire_frame = loop {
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
                res = channel.recv_wire_frame_with_timeout(io_wait) => match res {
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

        enum NormalizedChunk {
            Binary {
                tid: String,
                file_id: String,
                chunk_index: u32,
                offset_bytes: u64,
                expected_hash: [u8; 32],
                compressed: bool,
                payload: Bytes,
            },
            JsonV1 {
                tid: String,
                file_id: String,
                chunk_index: u32,
                offset_bytes: u64,
                expected_hex: String,
                compressed: bool,
                payload_base64: String,
            },
        }

        let maybe_chunk = match wire_frame {
            ReceivedWireFrame::BinaryChunk(bin) => Some(NormalizedChunk::Binary {
                tid: bin.transfer_id,
                file_id: bin.file_id,
                chunk_index: bin.chunk_index,
                offset_bytes: bin.offset_bytes,
                expected_hash: bin.blake3_hash,
                compressed: bin.compressed,
                payload: bin.payload,
            }),
            ReceivedWireFrame::Control(ProtocolFrame::ChunkData {
                transfer_id: tid,
                file_id,
                chunk_index,
                offset_bytes,
                blake3_hex,
                compressed,
                payload_base64,
            }) => Some(NormalizedChunk::JsonV1 {
                tid,
                file_id,
                chunk_index,
                offset_bytes,
                expected_hex: blake3_hex,
                compressed,
                payload_base64,
            }),
            // A control frame always applies to the transfer carried by this connection. The
            // transfer id inside the frame is peer-supplied and is deliberately ignored: honouring
            // it would let one accepted transfer pause, resume, or cancel any other session,
            // including one that is still waiting for the user's approval.
            ReceivedWireFrame::Control(ProtocolFrame::TransferControl {
                action: TransferControlAction::Cancel { reason },
                ..
            }) => {
                open_part_files.clear();
                cleanup_part_files(save_dir, &items, &resume_storage_id).await;
                if resume_storage_id != transfer_id {
                    cleanup_part_files(save_dir, &items, &transfer_id).await;
                }
                receiver_core.fail_transfer(&transfer_id, reason);
                return Ok(None);
            }
            ReceivedWireFrame::Control(ProtocolFrame::TransferControl { action, .. }) => {
                receiver_core.apply_remote_transfer_control(&transfer_id, &action, now_unix_ms());
                None
            }
            ReceivedWireFrame::Control(ProtocolFrame::TransferComplete { .. }) => {
                for f in open_part_files.values_mut() {
                    f.flush().await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                }
                open_part_files.clear();
                break;
            }
            ReceivedWireFrame::Control(other) => {
                let err = CoreError::IoError {
                    message: format!("Unexpected frame during transfer: {other:?}"),
                };
                open_part_files.clear();
                let _ = journal.save_to_dir(save_dir).await;
                receiver_core.fail_transfer(&transfer_id, err.to_string());
                return Err(err);
            }
        };

        if let Some(chunk) = maybe_chunk {
            let (tid, file_id, chunk_index, offset_bytes, wire_len, decompressed_opt, raw_bin_opt, expected_raw_opt, expected_hex_opt) =
                match chunk {
                    NormalizedChunk::Binary {
                        tid,
                        file_id,
                        chunk_index,
                        offset_bytes,
                        expected_hash,
                        compressed,
                        payload,
                    } => {
                        let wlen = payload.len();
                        if compressed {
                            let dec: Vec<u8> = match decompress_chunk(&payload, true) {
                                Ok(v) => v.into_owned(),
                                Err(_) => {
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
                            };
                            (
                                tid,
                                file_id,
                                chunk_index,
                                offset_bytes,
                                wlen,
                                Some(dec),
                                None,
                                Some(expected_hash),
                                None,
                            )
                        } else {
                            (
                                tid,
                                file_id,
                                chunk_index,
                                offset_bytes,
                                wlen,
                                None,
                                Some(payload),
                                Some(expected_hash),
                                None,
                            )
                        }
                    }
                    NormalizedChunk::JsonV1 {
                        tid,
                        file_id,
                        chunk_index,
                        offset_bytes,
                        expected_hex,
                        compressed,
                        payload_base64,
                    } => {
                        let wire_bytes = BASE64.decode(&payload_base64).map_err(|e| CoreError::IoError {
                            message: format!("Invalid base64 chunk payload: {e}"),
                        })?;
                        let wlen = wire_bytes.len();
                        let dec: Vec<u8> = if compressed {
                            match decompress_chunk(&wire_bytes, true) {
                                Ok(v) => v.into_owned(),
                                Err(_) => {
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
                            }
                        } else {
                            wire_bytes
                        };
                        (
                            tid,
                            file_id,
                            chunk_index,
                            offset_bytes,
                            wlen,
                            Some(dec),
                            None,
                            None,
                            Some(expected_hex),
                        )
                    }
                };

            if tid != transfer_id {
                let err = CoreError::IoError {
                    message: format!("Mismatched transfer_id {tid} in ChunkData"),
                };
                open_part_files.clear();
                receiver_core.fail_transfer(&transfer_id, err.to_string());
                return Err(err);
            }

            download_limiter.consume(wire_len as u64).await;

            let manifest = items
                .iter()
                .find(|i| i.file_id == file_id)
                .ok_or_else(|| CoreError::IoError {
                    message: format!("Unknown file_id {file_id}"),
                })?;

            let raw_slice: &[u8] = match (&decompressed_opt, &raw_bin_opt) {
                (Some(v), _) => v.as_slice(),
                (None, Some(b)) => b.as_ref(),
                (None, None) => &[],
            };

            // Strictly validate chunk index and file offset bounds to block sparse seek DoS
            let expected_offset = (chunk_index as u64).saturating_mul(chunk_size_bytes as u64);
            let end_offset = expected_offset.saturating_add(raw_slice.len() as u64);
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

            let digest = blake3::hash(raw_slice);
            let hash_matches = if let Some(expected_raw) = expected_raw_opt {
                digest.as_bytes() == &expected_raw
            } else if let Some(ref expected_hex) = expected_hex_opt {
                digest.to_hex().as_str().eq_ignore_ascii_case(expected_hex)
            } else {
                false
            };

            if !hash_matches {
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

            receiver_core.ingest_transfer_chunk_preverified(
                &tid,
                &file_id,
                chunk_index,
                now_unix_ms(),
            )?;

            if let Some(inc) = incremental_hashers.get_mut(&file_id) {
                if chunk_index == inc.next_chunk {
                    inc.hasher.update(raw_slice);
                    inc.next_chunk += 1;
                    inc.total_bytes_hashed += raw_slice.len() as u64;
                } else if chunk_index > inc.next_chunk {
                    // Out-of-order chunk arrival: fall back cleanly to disk hashing at TransferComplete
                    incremental_hashers.remove(&file_id);
                }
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
                if journal.verified_chunks.get(&file_id).is_none_or(BTreeSet::is_empty) {
                    // Nothing in a file left from an earlier attempt can be used.
                    opened.set_len(0).await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                }
                open_part_files.insert(file_id.clone(), opened);
            }
            let file = open_part_files.get_mut(&file_id).expect("opened part file");
            file.seek(std::io::SeekFrom::Start(offset_bytes))
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            file.write_all(raw_slice)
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
    }

    // 4. Verify full-file BLAKE3 root hashes (O(1) via incremental hasher for fresh sequential files,
    // or concurrent keepalive-protected disk hash for resumed files) and atomically rename `.part`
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
        if manifest.content_kind == TransferContentKind::Directory {
            let dest_base = if has_override_save_dir {
                save_dir.to_path_buf()
            } else {
                receiver_core.resolve_save_dir(
                    save_dir,
                    &manifest.mime_type,
                    &channel.peer_profile.display_name,
                )
            };
            ensure_no_symlink_within_root(save_dir, &dest_base).await?;
            let dir_target = dest_base.join(Path::new(&clean_rel));
            ensure_no_symlink_within_root(save_dir, &dir_target).await?;
            if let Ok(existing_meta) = fs::symlink_metadata(&dir_target).await {
                if !existing_meta.is_dir() {
                    let err = CoreError::IoError {
                        message: format!(
                            "Cannot create directory over existing non-directory: {}",
                            dir_target.display()
                        ),
                    };
                    receiver_core.fail_transfer(&transfer_id, err.to_string());
                    return Err(err);
                }
            }
            fs::create_dir_all(&dir_target).await.map_err(|e| {
                let err = CoreError::IoError {
                    message: e.to_string(),
                };
                receiver_core.fail_transfer(&transfer_id, err.to_string());
                err
            })?;
            ensure_no_symlink_within_root(save_dir, &dir_target).await?;
            saved_files.push(dir_target);
            continue;
        }

        let part_path = part_file_path(save_dir, &clean_rel, &resume_storage_id);
        let actual_hash = match incremental_hashers.remove(&manifest.file_id) {
            Some(inc)
                if inc.next_chunk == manifest.total_chunks
                    && inc.total_bytes_hashed == manifest.size_bytes =>
            {
                inc.hasher.finalize().to_hex().to_string()
            }
            _ => {
                let hash_fut = stream_hash_file(&part_path);
                tokio::pin!(hash_fut);
                let mut keepalive_ticker = tokio::time::interval(PAUSE_KEEPALIVE_INTERVAL);
                keepalive_ticker.tick().await;
                let (_size, disk_hash) = loop {
                    tokio::select! {
                        res = &mut hash_fut => match res {
                            Ok(v) => break v,
                            Err(e) => {
                                receiver_core.fail_transfer(&transfer_id, e.to_string());
                                return Err(e);
                            }
                        },
                        _ = keepalive_ticker.tick() => {
                            let _ = channel
                                .send_frame(&ProtocolFrame::TransferControl {
                                    transfer_id: transfer_id.clone(),
                                    action: TransferControlAction::Resume { file_id: None },
                                })
                                .await;
                        }
                    }
                };
                disk_hash
            }
        };

        if receiver_core.is_transfer_stopped(&transfer_id) {
            let _ = channel
                .send_frame(&ProtocolFrame::TransferControl {
                    transfer_id: transfer_id.clone(),
                    action: TransferControlAction::Cancel {
                        reason: "Cancelled by receiver".to_string(),
                    },
                })
                .await;
            cleanup_part_files(save_dir, &items, &resume_storage_id).await;
            return Ok(None);
        }

        if !actual_hash.eq_ignore_ascii_case(&manifest.full_file_blake3_hex) {
            // Kept, the damaged file would fail every later attempt as well.
            let _ = fs::remove_file(&part_path).await;
            journal.verified_chunks.remove(&manifest.file_id);
            let _ = journal.save_to_dir(save_dir).await;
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

        let dest_base = if has_override_save_dir {
            save_dir.to_path_buf()
        } else {
            receiver_core.resolve_save_dir(
                save_dir,
                &manifest.mime_type,
                &channel.peer_profile.display_name,
            )
        };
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

        fs::create_dir_all(&actual_parent)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;

        // A folder-sync query does not bind the offer that follows it: a file the plan did not
        // ask for is saved under the user's own conflict policy, never force-overwritten.
        let conflict_policy = match &delta_sync_planned_paths {
            Some(planned)
                if !sanitize_relative_path(&manifest.relative_path)
                    .is_ok_and(|clean_rel| planned.contains(&clean_rel)) =>
            {
                user_conflict_policy
            }
            _ => conflict_policy,
        };
        let final_path = if conflict_policy == ConflictResolutionPolicy::Overwrite {
            let candidate = actual_parent.join(&file_name);
            ensure_no_symlink_within_root(&dest_base, &candidate).await?;
            if let Ok(meta) = fs::symlink_metadata(&candidate).await {
                if !meta.is_file() {
                    return Err(CoreError::IoError {
                        message: format!(
                            "Cannot overwrite non-file destination: {}",
                            candidate.display()
                        ),
                    });
                }
            }
            // Note: `fs::rename` atomically replaces an existing target file on both POSIX (`rename(2)`)
            // and Windows (`MoveFileExW` with `MOVEFILE_REPLACE_EXISTING`) without any pre-unlink data-loss window.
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

            let candidate =
                reserve_unique_destination_file(&dest_base, &actual_parent, &file_name, existing_set)
                    .await?;
            candidate
        };
        if matches!(
            manifest.content_kind,
            TransferContentKind::File
                | TransferContentKind::FolderItem
                | TransferContentKind::PhotoOrVideo
        ) {
            if let Some(ms) = manifest.modified_unix_ms.filter(|&ms| ms > 0) {
                if let Some(target_mtime) = UNIX_EPOCH.checked_add(Duration::from_millis(ms)) {
                    let part_for_mtime = part_path.clone();
                    let _ = tokio::task::spawn_blocking(move || {
                        if let Ok(f) = std::fs::OpenOptions::new().write(true).open(&part_for_mtime)
                        {
                            let _ = f.set_modified(target_mtime);
                        }
                    })
                    .await;
                }
            }
        }

        if let Err(e) = fs::rename(&part_path, &final_path).await {
            if conflict_policy != ConflictResolutionPolicy::Overwrite {
                let _ = fs::remove_file(&final_path).await;
            }
            return Err(CoreError::IoError {
                message: e.to_string(),
            });
        }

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

struct IncrementalFileHasher {
    hasher: blake3::Hasher,
    next_chunk: u32,
    total_bytes_hashed: u64,
}

async fn find_identical_existing_dest(
    receiver_core: &NexSendCore,
    save_dir: &Path,
    has_override_save_dir: bool,
    sender_display_name: &str,
    item: &TransferItemManifest,
) -> Option<PathBuf> {
    let clean_rel = sanitize_relative_path(&item.relative_path).ok()?;
    let dest_base = if has_override_save_dir {
        save_dir.to_path_buf()
    } else {
        receiver_core.resolve_save_dir(save_dir, &item.mime_type, sender_display_name)
    };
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

/// Atomically reserves a conflict-free destination filename using `create_new(true)` so concurrent
/// incoming transfers can never clobber each other between directory listing and `fs::rename`.
pub(crate) async fn reserve_unique_destination_file(
    dest_root: &Path,
    actual_parent: &Path,
    desired_file_name: &str,
    existing_set: &mut BTreeSet<String>,
) -> CoreResult<PathBuf> {
    for _ in 0..256 {
        let resolved_name = resolve_name_conflict(desired_file_name, existing_set);
        existing_set.insert(resolved_name.clone());
        let candidate = actual_parent.join(&resolved_name);
        ensure_no_symlink_within_root(dest_root, &candidate).await?;
        match OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&candidate)
            .await
        {
            Ok(placeholder) => {
                drop(placeholder);
                return Ok(candidate);
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                continue;
            }
            Err(e) => {
                return Err(CoreError::IoError {
                    message: e.to_string(),
                });
            }
        }
    }
    Err(CoreError::IoError {
        message: format!("Could not reserve unique destination filename for {desired_file_name}"),
    })
}

fn sign_hello(identity: &LocalDeviceIdentity, nonce_hex: &str) -> String {
    let msg = canonical_profile_signing_msg("NEXSEND-HELLO-V2", &identity.profile, nonce_hex);
    hex::encode(identity.sign(&msg))
}

fn verify_hello(peer: &DeviceProfile, nonce_hex: &str, signature_hex: &str) -> bool {
    let Ok(sig) = hex::decode(signature_hex) else {
        return false;
    };
    let msg = canonical_profile_signing_msg("NEXSEND-HELLO-V2", peer, nonce_hex);
    verify_peer_signature(&peer.public_key_hex, &msg, &sig)
}

fn sign_hello_ack(identity: &LocalDeviceIdentity, nonce_hex: &str) -> String {
    let msg = canonical_profile_signing_msg("NEXSEND-HELLOACK-V2", &identity.profile, nonce_hex);
    hex::encode(identity.sign(&msg))
}

fn verify_hello_ack(peer: &DeviceProfile, nonce_hex: &str, signature_hex: &str) -> bool {
    let Ok(sig) = hex::decode(signature_hex) else {
        return false;
    };
    let msg = canonical_profile_signing_msg("NEXSEND-HELLOACK-V2", peer, nonce_hex);
    verify_peer_signature(&peer.public_key_hex, &msg, &sig)
}

pub(crate) async fn initiator_hello_and_sas(
    sender_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    local_id: &LocalDeviceIdentity,
) -> CoreResult<Vec<String>> {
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
            capabilities: caps.clone(),
            endpoints: Vec::new(),
            nonce_hex: hello_nonce_hex.clone(),
            signature_hex: hello_sig,
        })
        .await?;

    let hello_ack = channel.recv_frame().await?;
    let ProtocolFrame::HelloAck {
        selected_version,
        profile: ack_profile,
        agreed_capabilities: peer_agreed_caps,
        requires_sas_confirmation: receiver_needs_sas,
        signature_hex: ack_sig,
        ..
    } = hello_ack
    else {
        return Err(CoreError::ConnectionFailed {
            detail: "Expected HelloAck frame from receiver".to_string(),
        });
    };
    if ack_profile != channel.peer_profile
        || !verify_hello_ack(&channel.peer_profile, &hello_nonce_hex, &ack_sig)
    {
        return Err(CoreError::AuthenticationFailed);
    }
    negotiate_version(selected_version, selected_version)?;
    let agreed_caps = negotiate_capabilities(&caps, &peer_agreed_caps);

    if sender_needs_sas || receiver_needs_sas {
        let local_confirmed = if sender_needs_sas {
            sender_core
                .run_serialized_sas_verification(
                    channel.peer_profile.clone(),
                    channel.sas.clone(),
                )
                .await?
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

    Ok(agreed_caps)
}

async fn responder_hello_and_sas(
    receiver_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    local_id: &LocalDeviceIdentity,
) -> CoreResult<Option<(Vec<String>, u16)>> {
    let Some(hello) = channel
        .recv_optional_first_frame_with_timeout(SOCKET_IO_TIMEOUT)
        .await?
    else {
        return Ok(None);
    };

    let now = now_unix_ms();
    receiver_core.verify_and_pin_peer_identity(&channel.peer_profile, now)?;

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
    if hello_profile != channel.peer_profile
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
            let (local_ok_res, peer_pv_res) = tokio::join!(
                receiver_core.run_serialized_sas_verification(
                    channel.peer_profile.clone(),
                    channel.sas.clone(),
                ),
                channel.recv_frame()
            );
            let local_ok = local_ok_res?;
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

    Ok(Some((agreed_capabilities, selected_version)))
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

#[allow(clippy::too_many_arguments)]
async fn send_encoded_chunk(
    channel: &mut EncryptedPeerChannel,
    upload_limiter: &AsyncBandwidthLimiter,
    tid: &str,
    file_id: &str,
    chunk_index: u32,
    offset: u64,
    slice: &[u8],
    allow_compress: bool,
    use_deflate: bool,
    use_binary_v2: bool,
) -> CoreResult<()> {
    let blake3_hash = blake3::hash(slice);
    let (wire_payload, is_compressed) =
        compress_if_beneficial_v2(slice, allow_compress, use_deflate);
    upload_limiter.consume(wire_payload.len() as u64).await;
    if use_binary_v2 {
        let is_deflate_wire = is_compressed && wire_payload.starts_with(DEFLATE_MAGIC_HEADER);
        channel
            .send_binary_chunk_v2(
                tid,
                file_id,
                chunk_index,
                offset,
                blake3_hash.as_bytes(),
                is_compressed,
                is_deflate_wire,
                &wire_payload,
            )
            .await
    } else {
        channel
            .send_frame(&ProtocolFrame::ChunkData {
                transfer_id: tid.to_string(),
                file_id: file_id.to_string(),
                chunk_index,
                offset_bytes: offset,
                blake3_hex: blake3_hash.to_hex().to_string(),
                compressed: is_compressed,
                payload_base64: BASE64.encode(&wire_payload),
            })
            .await
    }
}

async fn wait_sender_whole_transfer_active(
    sender_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    tid: &str,
    decision_rx: &mut tokio::sync::watch::Receiver<u64>,
    sent_local_pause: &mut bool,
) -> CoreResult<()> {
    loop {
        match sender_core.transfer_pause_state(tid, None) {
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
            Some((TransferStatus::Paused, _)) => {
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

async fn wait_for_deferred_file_resume<'a>(
    sender_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    tid: &str,
    deferred_specs: &mut VecDeque<(&'a OutgoingFileSpec, &'a TransferItemManifest, u32)>,
    decision_rx: &mut tokio::sync::watch::Receiver<u64>,
    sent_local_pause: &mut bool,
) -> CoreResult<(&'a OutgoingFileSpec, &'a TransferItemManifest, u32)> {
    loop {
        match sender_core.transfer_pause_state(tid, None) {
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
            Some((TransferStatus::Paused, _)) => {}
            Some(_) => {
                if let Some(pos) = deferred_specs.iter().position(|(s, _, _)| {
                    matches!(
                        sender_core.transfer_pause_state(tid, Some(&s.file_id)),
                        Some((_, false))
                    )
                }) {
                    if *sent_local_pause {
                        *sent_local_pause = false;
                        channel
                            .send_frame(&ProtocolFrame::TransferControl {
                                transfer_id: tid.to_string(),
                                action: TransferControlAction::Resume { file_id: None },
                            })
                            .await?;
                    }
                    return Ok(deferred_specs.remove(pos).expect("valid deferred index"));
                }
            }
        }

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

/// Opens a connection to the first address that answers.
///
/// Only the TCP connection is tried on several addresses. Nothing has been sent at that point, so
/// moving on can never repeat or mix file data; the handshake that follows still proves which
/// device answered.
async fn connect_tcp_first_reachable(candidates: Vec<SocketAddr>) -> CoreResult<TcpStream> {
    let timeout = if candidates.len() > 1 {
        SOCKET_CONNECT_TIMEOUT_WITH_ALTERNATIVES
    } else {
        SOCKET_CONNECT_TIMEOUT
    };
    let mut last_error = CoreError::ConnectionTimedOut;
    for addr in candidates {
        last_error = match tokio::time::timeout(timeout, crate::local_routes::connect_tcp(addr)).await {
            Ok(Ok(stream)) => return Ok(stream),
            Ok(Err(e)) => CoreError::ConnectionFailed {
                detail: format!("Failed to connect to peer {addr}: {e}"),
            },
            Err(_) => CoreError::ConnectionTimedOut,
        };
    }
    Err(last_error)
}

pub(crate) async fn connect_tcp_cancellable(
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
    let connect_fut = connect_tcp_first_reachable(
        sender_core.connect_candidates(Some(tid), target_addr),
    );
    tokio::pin!(connect_fut);
    loop {
        tokio::select! {
            _ = decision_rx.changed() => {
                if sender_core.is_transfer_stopped(tid) {
                    return Err(CoreError::IoError {
                        message: "Cancelled by sender".to_string(),
                    });
                }
            }
            res = &mut connect_fut => return res,
        }
    }
}

#[allow(clippy::too_many_arguments)]
async fn await_pipelined_chunk_ack(
    sender_core: &NexSendCore,
    channel: &mut EncryptedPeerChannel,
    tid: &str,
    active_file_id: Option<&str>,
    decision_rx: &mut tokio::sync::watch::Receiver<u64>,
    sent_local_pause: &mut bool,
    in_flight: &mut VecDeque<(String, u32, u64)>,
    resend_queue: &mut VecDeque<(String, u32)>,
    retry_counts: &mut BTreeMap<(String, u32), u8>,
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
                // Only a chunk that is actually awaiting its ack can be rejected. The file id and
                // chunk index are peer-supplied; resending an index we never sent would read
                // past the end of the file (and, for a huge index, overflow the offset math).
                let Some(pos) = in_flight
                    .iter()
                    .position(|(fid, cid, _)| fid == &bad_file_id && *cid == bad_chunk_index)
                else {
                    return Ok(());
                };
                in_flight.remove(pos);
                let attempts = retry_counts
                    .entry((bad_file_id.clone(), bad_chunk_index))
                    .or_insert(0);
                *attempts = attempts.saturating_add(1);
                if *attempts <= MAX_CHUNK_RETRIES {
                    resend_queue.push_back((bad_file_id, bad_chunk_index));
                    return Ok(());
                }
                sender_core.fail_transfer(
                    tid,
                    "Chunk integrity mismatch persisted after automatic retries",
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

#[cfg(test)]
mod handshake_commitment_tests {
    use super::*;
    use crate::identity::{DeviceFormFactor, DevicePlatform};
    use tokio::net::TcpListener;

    fn test_identity(name: &str) -> LocalDeviceIdentity {
        LocalDeviceIdentity::generate(
            name,
            "laptop",
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
        )
    }

    fn signed_kx_bytes(identity: &LocalDeviceIdentity) -> Vec<u8> {
        let secret = X25519Secret::from([7u8; 32]);
        let public = X25519PublicKey::from(&secret);
        serde_json::to_vec(&KeyExchangeInit::new_signed(identity, &public)).unwrap()
    }

    async fn responder_result(listener: TcpListener) -> CoreResult<()> {
        let (stream, _) = listener.accept().await.unwrap();
        EncryptedPeerChannel::handshake(stream, &test_identity("Responder"), false)
            .await
            .map(|_| ())
    }

    /// Regression: the responder used to accept whatever key-exchange message arrived, so a
    /// man in the middle could choose it after seeing the responder's. It must now match the
    /// commitment sent before the responder revealed anything.
    #[tokio::test]
    async fn responder_rejects_key_exchange_that_does_not_match_commitment() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let responder = tokio::spawn(responder_result(listener));

        let attacker = test_identity("Grinder");
        let committed = signed_kx_bytes(&attacker);
        // A second, equally valid message: same keys, different serialization.
        let mut swapped = committed.clone();
        swapped.push(b' ');
        assert!(serde_json::from_slice::<KeyExchangeInit>(&swapped)
            .unwrap()
            .verify()
            .is_ok());

        let mut stream = TcpStream::connect(addr).await.unwrap();
        write_raw_packet_with_timeout(
            &mut stream,
            &key_exchange_commitment(&committed),
            HANDSHAKE_IO_TIMEOUT,
        )
        .await
        .unwrap();
        let responder_kx = read_raw_packet_bounded_with_timeout(
            &mut stream,
            MAX_PRE_AUTH_FRAME_BYTES,
            HANDSHAKE_IO_TIMEOUT,
        )
        .await
        .unwrap();
        assert!(serde_json::from_slice::<KeyExchangeInit>(&responder_kx).is_ok());
        write_raw_packet_with_timeout(&mut stream, &swapped, HANDSHAKE_IO_TIMEOUT)
            .await
            .unwrap();

        assert_eq!(
            responder.await.unwrap(),
            Err(CoreError::AuthenticationFailed)
        );
    }

    #[tokio::test]
    async fn responder_rejects_key_exchange_sent_without_commitment() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let responder = tokio::spawn(responder_result(listener));

        let mut stream = TcpStream::connect(addr).await.unwrap();
        let kx = signed_kx_bytes(&test_identity("No Commitment"));
        write_raw_packet_with_timeout(&mut stream, &kx, HANDSHAKE_IO_TIMEOUT)
            .await
            .unwrap();
        assert!(responder.await.unwrap().is_err());
    }

    #[tokio::test]
    async fn initiator_reveals_its_key_exchange_only_after_the_responders() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let initiator = tokio::spawn(async move {
            let stream = TcpStream::connect(addr).await.unwrap();
            EncryptedPeerChannel::handshake(stream, &test_identity("Initiator"), true)
                .await
                .map(|_| ())
        });

        let (mut stream, _) = listener.accept().await.unwrap();
        let commitment = read_raw_packet_bounded_with_timeout(
            &mut stream,
            MAX_PRE_AUTH_FRAME_BYTES,
            HANDSHAKE_IO_TIMEOUT,
        )
        .await
        .unwrap();
        assert_eq!(commitment.len(), KEY_EXCHANGE_COMMITMENT_BYTES);
        // Nothing else arrives until the responder has shown its own message.
        let mut probe = [0u8; 1];
        assert!(
            tokio::time::timeout(Duration::from_millis(300), stream.peek(&mut probe))
                .await
                .is_err()
        );

        let responder_kx = signed_kx_bytes(&test_identity("Responder"));
        write_raw_packet_with_timeout(&mut stream, &responder_kx, HANDSHAKE_IO_TIMEOUT)
            .await
            .unwrap();
        let revealed = read_raw_packet_bounded_with_timeout(
            &mut stream,
            MAX_PRE_AUTH_FRAME_BYTES,
            HANDSHAKE_IO_TIMEOUT,
        )
        .await
        .unwrap();
        assert_eq!(
            key_exchange_commitment(&revealed).as_slice(),
            commitment.as_slice()
        );
        assert!(initiator.await.unwrap().is_ok());
    }
}
