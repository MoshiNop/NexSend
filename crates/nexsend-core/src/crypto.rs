//! Peer trust store, sliding-window request rate limiter, and BLAKE3 integrity helpers.

use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceId, DeviceProfile};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

/// Trust relationship state for a remote device.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum TrustLevel {
    /// Requires explicit receiver approval per transfer.
    Unknown,
    /// Verified peer eligible for size-bounded auto-accept.
    Trusted,
    /// User's own device; eligible for promptless transfers and remote clipboard sync.
    MyDevice,
    /// Drops all discovery announcements and transfer offers from this `DeviceId`.
    Blocked,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TrustRecord {
    pub profile: DeviceProfile,
    pub trust_level: TrustLevel,
    pub is_favorite: bool,
    pub auto_accept_max_bytes: Option<u64>,
    pub first_seen_unix_ms: u64,
    pub last_seen_unix_ms: u64,
}

/// Persistent registry of known peers indexed by cryptographic `DeviceId`.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct TrustStore {
    records: HashMap<DeviceId, TrustRecord>,
}

impl TrustStore {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn upsert_peer(&mut self, profile: DeviceProfile, now_unix_ms: u64) -> &TrustRecord {
        if self.records.len() >= 4096 && !self.records.contains_key(&profile.device_id) {
            if let Some(evict_id) = self
                .records
                .iter()
                .filter(|(_, r)| r.trust_level == TrustLevel::Unknown && !r.is_favorite)
                .min_by_key(|(_, r)| r.last_seen_unix_ms)
                .map(|(k, _)| k.clone())
            {
                self.records.remove(&evict_id);
            }
        }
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
        // Never allow an identity update with a mismatched public key to inherit existing trust.
        if entry.profile.public_key_hex != profile.public_key_hex {
            entry.trust_level = TrustLevel::Unknown;
            entry.is_favorite = false;
            entry.auto_accept_max_bytes = None;
        }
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

/// Per-peer sliding-window rate limiter to mitigate incoming transfer request spam.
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

    pub fn check_and_record(&mut self, device_id: &str, now_unix_ms: u64) -> CoreResult<()> {
        let cutoff = now_unix_ms.saturating_sub(self.window_ms);
        if self.request_timestamps_ms.len() >= 2048
            && !self.request_timestamps_ms.contains_key(device_id)
        {
            self.request_timestamps_ms.retain(|_, list| {
                list.retain(|&ts| ts >= cutoff);
                !list.is_empty()
            });
            if self.request_timestamps_ms.len() >= 2048 {
                return Err(CoreError::RateLimitExceeded {
                    device_id: device_id.to_string(),
                });
            }
        }
        let history = self
            .request_timestamps_ms
            .entry(device_id.to_string())
            .or_default();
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

pub fn compute_blake3_hex(data: &[u8]) -> String {
    blake3::hash(data).to_hex().to_string()
}

/// Constant-time digest comparison via `blake3::Hash::eq`.
pub fn verify_blake3_hex(data: &[u8], expected_hex: &str) -> bool {
    let Ok(expected_hash) = blake3::Hash::from_hex(expected_hex) else {
        return false;
    };
    let actual_hash = blake3::hash(data);
    actual_hash == expected_hash
}
