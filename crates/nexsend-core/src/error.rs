//! Unified error types for `nexsend-core` with plain-language user explanations.

use serde::{Deserialize, Serialize};
use thiserror::Error;

/// Core result alias.
pub type CoreResult<T> = Result<T, CoreError>;

/// Structured error returned by `nexsend-core`.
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

    #[error("I/O or system error: {message}")]
    IoError { message: String },
}

impl CoreError {
    /// Returns a friendly, non-technical explanation suitable for showing directly in the UI.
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
                    "Not enough free space to save these files (need {:.1} MB, only {:.1} MB available).",
                    needed_mb, free_mb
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
            Self::TransferNotFound { .. } => {
                "That transfer is no longer active.".to_string()
            }
            Self::InvalidPairingCode => {
                "That code didn't match. Please check the code on the other screen and try again."
                    .to_string()
            }
            Self::NoTransportAvailable => {
                "Couldn't find a direct connection to that device. Try joining the same Wi-Fi, starting a NexSend Hotspot, or scanning its QR code."
                    .to_string()
            }
            Self::InvalidConfiguration { reason } => {
                format!("Please check your settings: {reason}")
            }
            Self::IoError { message } => {
                format!("Couldn't read or save a file ({message}). Please check folder permissions.")
            }
        }
    }
}

