//! Trust levels, peer rate limiting, and BLAKE3 cryptographic integrity helpers.

use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceId, DeviceProfile};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

/// Trust relationship with a remote device (Section 8).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum TrustLevel {
    /// Default state for newly discovered devices; requires explicit receiver consent.
    Unknown,
    /// Remembered peer verified by the user.
    Trusted,
    /// One of the user's own devices ("My Devices"); eligible for promptless transfers.
    MyDevice,
    /// Explicitly blocked peer; all discovery and transfer requests are dropped.
    Blocked,
}

/// Stored record for a known peer in the Trust Store.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TrustRecord {
    pub profile: DeviceProfile,
    pub trust_level: TrustLevel,
    pub is_favorite: bool,
    pub auto_accept_max_bytes: Option<u64>,
    pub first_seen_unix_ms: u64,
    pub last_seen_unix_ms: u64,
}

/// Manages trusted, favorite, and blocked devices.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct TrustStore {
    records: HashMap<DeviceId, TrustRecord>,
}

impl TrustStore {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn upsert_peer(&mut self, profile: DeviceProfile, now_unix_ms: u64) -> &TrustRecord {
        let entry = self
            .records
            .entry(profile.device_id.clone())
            .or_insert_with(|| TrustRecord {
                profile: profile.clone(),
                trust_level: TrustLevel::Unknown,
                is_favorite: false,
                auto_accept_max_bytes: None,
                first_seen_unix_ms: now_unix_ms,
                last_seen_unix_ms: now_unix_ms,
            });
        entry.profile = profile;
        entry.last_seen_unix_ms = now_unix_ms;
        entry
    }

    pub fn set_trust_level(&mut self, device_id: &str, level: TrustLevel) -> CoreResult<()> {
        let record = self
            .records
            .get_mut(device_id)
            .ok_or_else(|| CoreError::DeviceNotFound {
                device_id: device_id.to_string(),
            })?;
        record.trust_level = level;
        Ok(())
    }

    pub fn set_favorite(&mut self, device_id: &str, is_favorite: bool) -> CoreResult<()> {
        let record = self
            .records
            .get_mut(device_id)
            .ok_or_else(|| CoreError::DeviceNotFound {
                device_id: device_id.to_string(),
            })?;
        record.is_favorite = is_favorite;
        Ok(())
    }

    pub fn trust_level(&self, device_id: &str) -> TrustLevel {
        self.records
            .get(device_id)
            .map(|r| r.trust_level)
            .unwrap_or(TrustLevel::Unknown)
    }

    pub fn is_blocked(&self, device_id: &str) -> bool {
        self.trust_level(device_id) == TrustLevel::Blocked
    }

    pub fn get(&self, device_id: &str) -> Option<&TrustRecord> {
        self.records.get(device_id)
    }

    pub fn all_records(&self) -> Vec<TrustRecord> {
        let mut list: Vec<_> = self.records.values().cloned().collect();
        list.sort_by(|a, b| {
            b.is_favorite
                .cmp(&a.is_favorite)
                .then_with(|| b.last_seen_unix_ms.cmp(&a.last_seen_unix_ms))
        });
        list
    }
}

/// Sliding-window rate limiter to protect against request spam / DoS from nearby devices.
#[derive(Debug, Clone, Default)]
pub struct PeerRateLimiter {
    request_timestamps_ms: HashMap<DeviceId, Vec<u64>>,
    max_requests_per_window: usize,
    window_ms: u64,
}

impl PeerRateLimiter {
    pub fn new(max_requests_per_window: usize, window_ms: u64) -> Self {
        Self {
            request_timestamps_ms: HashMap::new(),
            max_requests_per_window,
            window_ms,
        }
    }

    /// Checks whether a request from `device_id` at `now_unix_ms` is allowed.
    pub fn check_and_record(&mut self, device_id: &str, now_unix_ms: u64) -> CoreResult<()> {
        let history = self
            .request_timestamps_ms
            .entry(device_id.to_string())
            .or_default();
        let cutoff = now_unix_ms.saturating_sub(self.window_ms);
        history.retain(|&ts| ts >= cutoff);

        if history.len() >= self.max_requests_per_window {
            return Err(CoreError::RateLimitExceeded {
                device_id: device_id.to_string(),
            });
        }
        history.push(now_unix_ms);
        Ok(())
    }
}

/// Computes a 64-character lowercase hex BLAKE3 digest of a byte slice.
pub fn compute_blake3_hex(data: &[u8]) -> String {
    blake3::hash(data).to_hex().to_string()
}

/// Verifies a byte slice against an expected hex-encoded BLAKE3 digest in constant time.
pub fn verify_blake3_hex(data: &[u8], expected_hex: &str) -> bool {
    let Ok(expected_hash) = blake3::Hash::from_hex(expected_hex) else {
        return false;
    };
    let actual_hash = blake3::hash(data);
    actual_hash == expected_hash
}

