//! NexSend Protocol v1 wire messages, capability negotiation, and framing.

use crate::error::{CoreError, CoreResult};
use crate::identity::DeviceProfile;
use crate::rooms_and_relay::RoomDroppedItem;
use crate::transfer::TransferItemManifest;
use crate::transport::TransportEndpoint;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Metadata entry exchanged during incremental folder delta synchronization.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FolderDeltaEntry {
    pub relative_path: String,
    pub size_bytes: u64,
    pub modified_unix_ms: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub blake3_hex: Option<String>,
}

/// Current NexSend protocol version.
pub const NEXSEND_PROTOCOL_VERSION: u16 = 1;

/// Minimum backward-compatible protocol version.
pub const NEXSEND_MIN_SUPPORTED_VERSION: u16 = 1;

/// ALPN identifier used during TLS 1.3 / QUIC negotiation.
pub const NEXSEND_ALPN: &[u8] = b"nexsend/1";

/// Standard capability identifiers advertised in `Hello`.
pub mod capabilities {
    pub const CHUNK_BLAKE3: &str = "chunk-blake3";
    pub const FOLDER_TREE: &str = "folder-tree";
    pub const BINARY_CHUNK_V2: &str = "binary-chunk-v2";
    pub const DEFLATE_V1: &str = "deflate-v1";
    pub const MULTI_STREAM: &str = "multi-stream";
    pub const ZSTD_TEXT: &str = "zstd-text";
    pub const CONNECTION_UPGRADE: &str = "connection-upgrade";
    pub const CLIPBOARD_INSTANT: &str = "clipboard-instant";
    pub const PAIR_VERIFY_REQUIRED: &str = "pair-verify-required";
}

/// Returns the default capability set genuinely implemented by this build of `nexsend-core`.
pub fn default_capabilities() -> Vec<String> {
    vec![
        capabilities::CHUNK_BLAKE3.to_string(),
        capabilities::FOLDER_TREE.to_string(),
        capabilities::BINARY_CHUNK_V2.to_string(),
        capabilities::DEFLATE_V1.to_string(),
        capabilities::CLIPBOARD_INSTANT.to_string(),
    ]
}

/// Receiver decision on an incoming transfer request.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ReceiverDecisionChoice {
    Accept,
    AlwaysAcceptFromDevice,
    Decline,
}

/// Control actions that either side can send during an active transfer.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum TransferControlAction {
    Pause { file_id: Option<String> },
    Resume { file_id: Option<String> },
    Cancel { reason: String },
    SwitchTransport { new_endpoint: TransportEndpoint },
}

/// Wire frames exchanged between two NexSend peers.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "frame_type", rename_all = "snake_case")]
pub enum ProtocolFrame {
    /// Initial introduction frame.
    Hello {
        min_version: u16,
        max_version: u16,
        profile: DeviceProfile,
        capabilities: Vec<String>,
        endpoints: Vec<TransportEndpoint>,
        nonce_hex: String,
        signature_hex: String,
    },

    /// Response to `Hello` agreeing on protocol version and capabilities.
    HelloAck {
        selected_version: u16,
        profile: DeviceProfile,
        agreed_capabilities: Vec<String>,
        endpoints: Vec<TransportEndpoint>,
        requires_sas_confirmation: bool,
        signature_hex: String,
    },

    /// Mutual confirmation of the 6-digit / 4-emoji SAS verification code.
    PairVerify {
        device_id: String,
        confirmed: bool,
    },

    /// Offer to send one or more files, folders, or text snippets.
    TransferOffer {
        transfer_id: String,
        sender_device_id: String,
        sender_name: String,
        items: Vec<TransferItemManifest>,
        total_bytes: u64,
        chunk_size_bytes: u32,
        text_preview: Option<String>,
    },

    /// Receiver's response to a `TransferOffer`, including resume bitmaps for partially received files.
    TransferDecision {
        transfer_id: String,
        choice: ReceiverDecisionChoice,
        /// Maps `file_id` to a list of already-verified `chunk_index` values so resumed transfers skip them.
        completed_chunks_by_file: BTreeMap<String, Vec<u32>>,
        decline_reason: Option<String>,
        /// Optional subset of `file_id`s accepted by the recipient when unchecking unwanted batch items.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        accepted_file_ids: Option<Vec<String>>,
    },

    /// A verifiable piece of a file.
    ChunkData {
        transfer_id: String,
        file_id: String,
        chunk_index: u32,
        offset_bytes: u64,
        blake3_hex: String,
        compressed: bool,
        payload_base64: String,
    },

    /// Receiver acknowledgment of a chunk (or request to re-send a corrupted chunk).
    ChunkAck {
        transfer_id: String,
        file_id: String,
        chunk_index: u32,
        verified_ok: bool,
    },

    /// Mid-transfer pause, resume, cancel, or transport upgrade notification.
    TransferControl {
        transfer_id: String,
        action: TransferControlAction,
    },

    /// Sent by the sender once all chunks have been transmitted.
    TransferComplete {
        transfer_id: String,
    },

    /// Sent by the receiver once full-file BLAKE3 hashes are verified and files are moved into place.
    TransferVerified {
        transfer_id: String,
        all_files_verified: bool,
        summary_message: String,
    },

    /// Synchronizes a Group Room's shared manifest (`dropped_items`) across room members.
    RoomManifestSync {
        room_code: String,
        sender: DeviceProfile,
        dropped_items: Vec<RoomDroppedItem>,
    },

    /// Opt-in End-to-End Encrypted clipboard push restricted strictly to `TrustLevel::MyDevice` peers.
    ClipboardSyncPush {
        sender_device_id: String,
        text_content: String,
        timestamp_unix_ms: u64,
    },

    /// Queries a remote peer for which entries in `root_folder` are missing or modified on disk.
    FolderSyncQuery {
        root_folder: String,
        entries: Vec<FolderDeltaEntry>,
    },

    /// Receiver's delta plan listing only the `needed_relative_paths` that must be transferred.
    FolderSyncPlan {
        needed_relative_paths: Vec<String>,
        skipped_unchanged_count: u32,
    },

    /// Polite backward/forward compatibility notification when an optional feature is unavailable.
    FeatureUnsupported {
        feature: String,
        human_message: String,
    },

    /// Structured protocol error.
    Error {
        code: String,
        human_message: String,
    },
}

/// Negotiates the highest mutually supported protocol version between two NexSend peers.
pub fn negotiate_version(peer_min: u16, peer_max: u16) -> CoreResult<u16> {
    let overlap_min = peer_min.max(NEXSEND_MIN_SUPPORTED_VERSION);
    let overlap_max = peer_max.min(NEXSEND_PROTOCOL_VERSION);

    if overlap_min <= overlap_max {
        Ok(overlap_max)
    } else {
        Err(CoreError::ProtocolIncompatible {
            peer_min,
            peer_max,
            local_version: NEXSEND_PROTOCOL_VERSION,
        })
    }
}

/// Computes the intersection of local and remote capabilities while preserving order.
pub fn negotiate_capabilities(local: &[String], remote: &[String]) -> Vec<String> {
    local
        .iter()
        .filter(|cap| remote.contains(cap))
        .cloned()
        .collect()
}

/// Encodes a `ProtocolFrame` with a 4-byte big-endian length prefix for stream transports.
pub fn encode_frame(frame: &ProtocolFrame) -> CoreResult<Vec<u8>> {
    let json = serde_json::to_vec(frame).map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let len = json.len() as u32;
    let mut out = Vec::with_capacity(4 + json.len());
    out.extend_from_slice(&len.to_be_bytes());
    out.extend_from_slice(&json);
    Ok(out)
}

/// Decodes a length-prefixed `ProtocolFrame` from a buffer.
pub fn decode_frame(framed_bytes: &[u8]) -> CoreResult<ProtocolFrame> {
    if framed_bytes.len() < 4 {
        return Err(CoreError::IoError {
            message: "Frame shorter than 4-byte length header".to_string(),
        });
    }
    let expected_len = u32::from_be_bytes([
        framed_bytes[0],
        framed_bytes[1],
        framed_bytes[2],
        framed_bytes[3],
    ]) as usize;
    let body = &framed_bytes[4..];
    if body.len() < expected_len {
        return Err(CoreError::IoError {
            message: format!(
                "Incomplete frame body: expected {expected_len} bytes, got {}",
                body.len()
            ),
        });
    }
    serde_json::from_slice(&body[..expected_len]).map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

