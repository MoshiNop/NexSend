//! Opt-in End-to-End Encrypted relay envelopes, group sharing rooms,
//! and "My Devices" remote clipboard sync.

use crate::crypto::{compute_blake3_hex, TrustLevel, TrustStore};
use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceId, DeviceProfile};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    ChaCha20Poly1305, Key, Nonce,
};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use zeroize::Zeroize;

/// Ciphertext envelope transmitted through an opt-in Internet Relay.
/// The relay server sees only `room_code`, `sequence`, random `nonce_hex`, and `ciphertext_base64`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RelayEnvelope {
    pub room_code: String,
    pub sequence: u64,
    #[serde(default)]
    pub nonce_hex: String,
    pub ciphertext_base64: String,
}

impl RelayEnvelope {
    /// Encrypts a plaintext payload end-to-end using a random 96-bit nonce and key derived from
    /// `room_code` + `shared_secret`, authenticating `(room_code, sequence)` as AEAD AAD.
    pub fn seal(
        room_code: &str,
        shared_secret: &[u8],
        sequence: u64,
        plaintext: &[u8],
    ) -> CoreResult<Self> {
        let normalized_room = room_code.trim().to_uppercase();
        let mut key_bytes = derive_relay_key(&normalized_room, shared_secret);
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&key_bytes));
        key_bytes.zeroize();

        let mut nonce = [0u8; 12];
        rand::thread_rng().fill_bytes(&mut nonce);
        let aad = format!("{normalized_room}:{sequence}");

        let ciphertext = cipher
            .encrypt(
                Nonce::from_slice(&nonce),
                Payload {
                    msg: plaintext,
                    aad: aad.as_bytes(),
                },
            )
            .map_err(|_| CoreError::AuthenticationFailed)?;

        Ok(Self {
            room_code: normalized_room,
            sequence,
            nonce_hex: hex::encode(nonce),
            ciphertext_base64: BASE64.encode(&ciphertext),
        })
    }

    /// Decrypts and authenticates an incoming `RelayEnvelope` using `room_code`, `shared_secret`,
    /// `nonce_hex`, and authenticated `(room_code, sequence)` AAD.
    pub fn open(&self, shared_secret: &[u8]) -> CoreResult<Vec<u8>> {
        let normalized_room = self.room_code.trim().to_uppercase();
        let mut key_bytes = derive_relay_key(&normalized_room, shared_secret);
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&key_bytes));
        key_bytes.zeroize();

        let nonce_vec = hex::decode(&self.nonce_hex).map_err(|_| CoreError::InvalidPairingCode)?;
        let nonce_arr: [u8; 12] = nonce_vec
            .try_into()
            .map_err(|_| CoreError::InvalidPairingCode)?;
        let aad = format!("{normalized_room}:{}", self.sequence);

        let ciphertext = BASE64
            .decode(&self.ciphertext_base64)
            .map_err(|_| CoreError::InvalidPairingCode)?;

        cipher
            .decrypt(
                Nonce::from_slice(&nonce_arr),
                Payload {
                    msg: ciphertext.as_ref(),
                    aad: aad.as_bytes(),
                },
            )
            .map_err(|_| CoreError::InvalidPairingCode)
    }
}

fn derive_relay_key(room_code: &str, shared_secret: &[u8]) -> [u8; 32] {
    let mut material = Vec::with_capacity(room_code.len() + shared_secret.len() + 1);
    material.extend_from_slice(room_code.trim().to_uppercase().as_bytes());
    material.push(b':');
    material.extend_from_slice(shared_secret);
    let derived = blake3::derive_key("NEXSEND-RELAY-E2EE-V1", &material);
    material.zeroize();
    derived
}

/// A shared item dropped into a temporary Group Room.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RoomDroppedItem {
    pub item_id: String,
    pub sender_id: DeviceId,
    pub sender_name: String,
    pub title: String,
    pub size_bytes: u64,
    pub blake3_hex: String,
}

/// Temporary multi-person Group Room where members join by a short code and drop files for everyone.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct GroupRoomSession {
    pub room_code: String,
    pub host_device_id: DeviceId,
    pub members: BTreeMap<DeviceId, DeviceProfile>,
    pub dropped_items: Vec<RoomDroppedItem>,
}

impl GroupRoomSession {
    pub fn create(room_code: impl Into<String>, host_profile: DeviceProfile) -> Self {
        let mut members = BTreeMap::new();
        let host_id = host_profile.device_id.clone();
        members.insert(host_id.clone(), host_profile);
        Self {
            room_code: room_code.into().to_uppercase(),
            host_device_id: host_id,
            members,
            dropped_items: Vec::new(),
        }
    }

    pub fn join_member(&mut self, profile: DeviceProfile) {
        self.members.insert(profile.device_id.clone(), profile);
    }

    pub fn leave_member(&mut self, device_id: &str) {
        self.members.remove(device_id);
    }

    pub fn drop_item_for_all(&mut self, item: RoomDroppedItem) -> CoreResult<Vec<DeviceId>> {
        if !self.members.contains_key(&item.sender_id) {
            return Err(CoreError::DeviceNotFound {
                device_id: item.sender_id,
            });
        }
        let recipients: Vec<DeviceId> = self
            .members
            .keys()
            .filter(|&id| id != &item.sender_id)
            .cloned()
            .collect();
        self.dropped_items.push(item);
        Ok(recipients)
    }

    /// Merges a peer's synchronized room manifest (`sender` + `dropped_items`) idempotently,
    /// returning `true` if membership or `dropped_items` changed.
    pub fn merge_remote_manifest(
        &mut self,
        sender: DeviceProfile,
        remote_items: Vec<RoomDroppedItem>,
    ) -> bool {
        let mut changed = false;
        if !self.members.contains_key(&sender.device_id) && self.members.len() < 32 {
            self.members.insert(sender.device_id.clone(), sender);
            changed = true;
        }
        for item in remote_items {
            if self.dropped_items.len() >= 512 {
                break;
            }
            if !self.dropped_items.iter().any(|existing| existing.item_id == item.item_id) {
                self.dropped_items.push(item);
                changed = true;
            }
        }
        changed
    }
}

/// Opt-in Remote Clipboard Sync manager restricted strictly to the user's own devices (`TrustLevel::MyDevice`).
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ClipboardSyncManager {
    pub enabled_opt_in: bool,
    last_synced_hash: Option<String>,
}

impl ClipboardSyncManager {
    pub fn new(enabled_opt_in: bool) -> Self {
        Self {
            enabled_opt_in,
            last_synced_hash: None,
        }
    }

    /// Returns the list of target `MyDevice` peer IDs that should receive `clipboard_text`,
    /// deduplicating identical consecutive clipboard copies to prevent sync loops.
    pub fn prepare_outgoing_clipboard(
        &mut self,
        clipboard_text: &str,
        trust_store: &TrustStore,
    ) -> Vec<DeviceId> {
        if !self.enabled_opt_in || clipboard_text.trim().is_empty() {
            return Vec::new();
        }
        let digest = compute_blake3_hex(clipboard_text.as_bytes());
        if self.last_synced_hash.as_deref() == Some(digest.as_str()) {
            return Vec::new();
        }
        self.last_synced_hash = Some(digest);

        trust_store
            .all_records()
            .into_iter()
            .filter(|rec| rec.trust_level == TrustLevel::MyDevice)
            .map(|rec| rec.profile.device_id)
            .collect()
    }

    /// Validates an incoming remote clipboard update, accepting it only if opt-in sync is enabled
    /// and the sender is authenticated as `TrustLevel::MyDevice`.
    pub fn accept_incoming_clipboard(
        &mut self,
        sender_device_id: &str,
        clipboard_text: &str,
        trust_store: &TrustStore,
    ) -> CoreResult<bool> {
        if !self.enabled_opt_in {
            return Ok(false);
        }
        if trust_store.trust_level(sender_device_id) != TrustLevel::MyDevice {
            return Err(CoreError::DeviceBlocked {
                device_id: sender_device_id.to_string(),
            });
        }
        let digest = compute_blake3_hex(clipboard_text.as_bytes());
        if self.last_synced_hash.as_deref() == Some(digest.as_str()) {
            return Ok(false);
        }
        self.last_synced_hash = Some(digest);
        Ok(true)
    }
}

