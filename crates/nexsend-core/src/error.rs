//! Unified error types for `nexsend-core` with user-facing diagnostic messages.

use serde::{Deserialize, Serialize};
use thiserror::Error;

pub type CoreResult<T> = Result<T, CoreError>;

/// Structured error returned across all `nexsend-core` subsystems.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Error)]
pub enum CoreError {
    #[error("Device not found: {device_id}")]
    DeviceNotFound { device_id: String },

    #[error("Device is blocked: {device_id}")]
    DeviceBlocked { device_id: String },

    #[error("Rate limit exceeded for device: {device_id}")]
    RateLimitExceeded { device_id: String },

    #[error("Insufficient storage space: required {required_bytes} B, available {available_bytes} B")]
    InsufficientStorage {
        required_bytes: u64,
        available_bytes: u64,
    },

    #[error("Unsafe file path rejected: {raw_path}")]
    UnsafePathRejected { raw_path: String },

    #[error("Chunk integrity verification failed for file {file_id} chunk {chunk_index}")]
    ChunkIntegrityMismatch { file_id: String, chunk_index: u32 },

    #[error("Protocol version incompatible: peer supports {peer_min}..={peer_max}, local is {local_version}")]
    ProtocolIncompatible {
        peer_min: u16,
        peer_max: u16,
        local_version: u16,
    },

    #[error("Transfer not found: {transfer_id}")]
    TransferNotFound { transfer_id: String },

    #[error("Invalid pairing or PIN code")]
    InvalidPairingCode,

    #[error("No usable transport available between devices")]
    NoTransportAvailable,

    #[error("Invalid configuration: {reason}")]
    InvalidConfiguration { reason: String },

    #[error("Action unavailable: {message}")]
    ActionUnavailable { message: String },

    #[error("Connection failed: {detail}")]
    ConnectionFailed { detail: String },

    #[error("Connection timed out")]
    ConnectionTimedOut,

    #[error("Security authentication failed")]
    AuthenticationFailed,

    #[error("Network port {port} is already in use")]
    PortInUse { port: u16 },

    #[error("Saved state file could not be read")]
    CorruptState,

    #[error("I/O or system error: {message}")]
    IoError { message: String },
}

impl CoreError {
    /// Maps internal error variants to plain-language UI messages (English-only).
    pub fn user_message(&self) -> String {
        match self {
            Self::DeviceNotFound { .. } => {
                "That device is no longer nearby. Make sure NexSend is open on it and try again."
                    .to_string()
            }
            Self::DeviceBlocked { .. } => {
                "This device is on your blocked list. You can unblock it in Settings → Trusted & Blocked Devices."
                    .to_string()
            }
            Self::RateLimitExceeded { .. } => {
                "Too many requests arrived from this device in a short time, so we paused it to protect you."
                    .to_string()
            }
            Self::InsufficientStorage {
                required_bytes,
                available_bytes,
            } => {
                let needed_mb = (*required_bytes as f64) / (1024.0 * 1024.0);
                let free_mb = (*available_bytes as f64) / (1024.0 * 1024.0);
                format!(
                    "Not enough free space to save these files (need {needed_mb:.1} MB, only {free_mb:.1} MB available)."
                )
            }
            Self::UnsafePathRejected { .. } => {
                "A file had an unsafe name or folder path and was blocked for your security."
                    .to_string()
            }
            Self::ChunkIntegrityMismatch { .. } => {
                "A piece of the file was damaged in transit. NexSend is automatically re-requesting it."
                    .to_string()
            }
            Self::ProtocolIncompatible { .. } => {
                "The other device is running a version of NexSend that cannot use this feature yet. Updating both devices will fix this."
                    .to_string()
            }
            Self::TransferNotFound { .. } => "That transfer is no longer active.".to_string(),
            Self::InvalidPairingCode => {
                "That code didn't match. Please check the code on the other screen and try again."
                    .to_string()
            }
            Self::NoTransportAvailable => {
                "Couldn't find a direct connection to that device. Try joining the same Wi-Fi, starting a NexSend Hotspot, or scanning its QR code."
                    .to_string()
            }
            Self::InvalidConfiguration { reason } => reason.clone(),
            Self::ActionUnavailable { message } => message.clone(),
            Self::ConnectionFailed { .. } => {
                "Couldn't reach that device. Make sure both devices are on the same Wi-Fi or Hotspot and NexSend is open."
                    .to_string()
            }
            Self::ConnectionTimedOut => {
                "The connection timed out while waiting for the other device. Check your Wi-Fi connection and try again."
                    .to_string()
            }
            Self::AuthenticationFailed => {
                "Security verification failed while protecting this connection. Please try pairing again."
                    .to_string()
            }
            Self::PortInUse { port } => {
                format!(
                    "Network port {port} is already being used by another app. Try changing it in Network Settings or restarting NexSend."
                )
            }
            Self::CorruptState => {
                "Saved preferences or history could not be read, so NexSend restored defaults (a backup was kept)."
                    .to_string()
            }
            Self::IoError { .. } => {
                "Couldn't read or save a file. Make sure the file still exists and the folder is writable."
                    .to_string()
            }
        }
    }

    /// Retains signature compatibility while strictly returning English UI messages.
    pub fn user_message_localized(&self, _locale_code: &str) -> String {
        self.user_message()
    }
}
