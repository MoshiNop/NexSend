//! Peer trust store, sliding-window request rate limiter, and BLAKE3 integrity helpers.

use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceId, DeviceProfile};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use zeroize::Zeroize;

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

/// How many devices the trust store remembers besides the user's own (`TrustLevel::MyDevice`),
/// which are never forgotten on their own.
pub const MAX_REMEMBERED_DEVICES: usize = 100;

/// Persistent registry of known peers indexed by cryptographic `DeviceId`.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct TrustStore {
    records: HashMap<DeviceId, TrustRecord>,
}

impl TrustStore {
    pub fn new() -> Self {
        Self::default()
    }

    /// Inserts a new peer or updates metadata for an existing peer whose Ed25519 public key matches.
    /// Rejects public-key changes for an existing `DeviceId` to preserve TOFU key pinning.
    pub fn try_upsert_peer(
        &mut self,
        profile: DeviceProfile,
        now_unix_ms: u64,
    ) -> CoreResult<&TrustRecord> {
        if let Some(existing) = self.records.get(&profile.device_id) {
            if existing.profile.public_key_hex != profile.public_key_hex {
                return Err(CoreError::AuthenticationFailed);
            }
        }
        if !self.records.contains_key(&profile.device_id) {
            self.forget_oldest_beyond(MAX_REMEMBERED_DEVICES - 1);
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
        entry.profile = profile;
        entry.last_seen_unix_ms = now_unix_ms;
        Ok(entry)
    }

    /// Updates a peer record when its public key matches, or leaves the pinned key intact on mismatch.
    pub fn upsert_peer(&mut self, profile: DeviceProfile, now_unix_ms: u64) -> &TrustRecord {
        if let Some(existing) = self.records.get(&profile.device_id) {
            if existing.profile.public_key_hex != profile.public_key_hex {
                return self.records.get(&profile.device_id).expect("checked existing");
            }
        }
        let device_id = profile.device_id.clone();
        let _ = self.try_upsert_peer(profile, now_unix_ms);
        self.records.get(&device_id).expect("inserted record")
    }

    pub fn set_trust_level(&mut self, device_id: &str, level: TrustLevel) -> CoreResult<()> {
        let record = self
            .records
            .get_mut(device_id)
            .ok_or_else(|| CoreError::DeviceNotFound {
                device_id: device_id.to_string(),
            })?;
        record.trust_level = level;
        self.enforce_limit();
        Ok(())
    }

    /// Forgets devices until at most [`MAX_REMEMBERED_DEVICES`] are left besides the user's own.
    pub fn enforce_limit(&mut self) {
        self.forget_oldest_beyond(MAX_REMEMBERED_DEVICES);
    }

    /// Devices nobody chose anything for go first, then favorites, then paired and last blocked
    /// ones; within each group the one seen longest ago.
    fn forget_oldest_beyond(&mut self, limit: usize) {
        let mut candidates: Vec<(u8, u64, DeviceId)> = self
            .records
            .iter()
            .filter_map(|(id, r)| {
                let rank = match (r.trust_level, r.is_favorite) {
                    (TrustLevel::MyDevice, _) => return None,
                    (TrustLevel::Unknown, false) => 0,
                    (TrustLevel::Unknown, true) => 1,
                    (TrustLevel::Trusted, _) => 2,
                    (TrustLevel::Blocked, _) => 3,
                };
                Some((rank, r.last_seen_unix_ms, id.clone()))
            })
            .collect();
        if candidates.len() <= limit {
            return;
        }
        candidates.sort();
        let excess = candidates.len() - limit;
        for (_, _, id) in candidates.into_iter().take(excess) {
            self.records.remove(&id);
        }
    }

    /// Forgets one device with everything chosen for it, a pinned key and a block included.
    pub fn remove(&mut self, device_id: &str) -> bool {
        self.records.remove(device_id).is_some()
    }

    /// Forgets the devices nobody paired, favored or blocked, and with `include_paired` the
    /// paired and favorite ones too. The user's own devices and blocked ones always stay.
    /// Returns the ids that were forgotten.
    pub fn clear_known(&mut self, include_paired: bool) -> Vec<DeviceId> {
        let gone: Vec<DeviceId> = self
            .records
            .iter()
            .filter(|(_, r)| match r.trust_level {
                TrustLevel::MyDevice | TrustLevel::Blocked => false,
                TrustLevel::Trusted => include_paired,
                TrustLevel::Unknown => include_paired || !r.is_favorite,
            })
            .map(|(id, _)| id.clone())
            .collect();
        for id in &gone {
            self.records.remove(id);
        }
        gone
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

/// RFC 2104 HMAC-SHA256 with automatic key-material zeroization.
pub fn hmac_sha256(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut padded_key = [0u8; 64];
    if key.len() > 64 {
        let hashed = Sha256::digest(key);
        padded_key[..32].copy_from_slice(&hashed);
    } else {
        padded_key[..key.len()].copy_from_slice(key);
    }

    let mut ipad = [0x36u8; 64];
    let mut opad = [0x5cu8; 64];
    for i in 0..64 {
        ipad[i] ^= padded_key[i];
        opad[i] ^= padded_key[i];
    }

    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(data);
    let mut inner_hash: [u8; 32] = inner.finalize().into();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_hash);
    let out: [u8; 32] = outer.finalize().into();

    padded_key.zeroize();
    ipad.zeroize();
    opad.zeroize();
    inner_hash.zeroize();
    out
}
