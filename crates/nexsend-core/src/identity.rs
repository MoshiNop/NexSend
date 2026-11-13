//! Cryptographic device identity, metadata, and Short Authentication String (SAS) pairing verification.

use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

/// Unique cryptographic identifier for a device (hex-encoded SHA-256 prefix of Ed25519 public key).
pub type DeviceId = String;

/// Visual form-factor icon category shown on nearby device cards.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum DeviceFormFactor {
    Phone,
    Tablet,
    Laptop,
    Desktop,
    Browser,
    Tv,
}

/// Operating system / runtime platform of a peer.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum DevicePlatform {
    Android,
    Windows,
    Linux,
    Browser,
    MacOs,
    Ios,
    ChromeOs,
}

/// Curated 32-emoji table for unambiguous visual SAS verification across all platforms.
const SAS_EMOJIS: [&str; 32] = [
    "🚀", "🦊", "🌈", "🎸", "🐬", "🌻", "🍕", "⚡",
    "🦉", "🍀", "🎈", "🐢", "🍉", "🔑", "🧭", "🦋",
    "🔥", "🐳", "🍎", "🎯", "🌵", "🐧", "🍋", "🔔",
    "🌙", "🦁", "🍓", "💎", "🌴", "🐙", "🍒", "👑",
];

/// Human-verifiable Short Authentication String (SAS) shown on both devices during first-time pairing.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SasVerification {
    /// Formatted 6-digit numeric code, e.g. `"482 910"`.
    pub digits: String,
    /// Four distinct emojis, e.g. `["🚀", "🦊", "🌈", "🎸"]`.
    pub emojis: [String; 4],
}

/// Public profile of a NexSend device advertised over discovery and handshake frames.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeviceProfile {
    pub device_id: DeviceId,
    pub display_name: String,
    pub avatar_icon: String,
    pub form_factor: DeviceFormFactor,
    pub platform: DevicePlatform,
    /// Hex-encoded 32-byte Ed25519 verifying key.
    pub public_key_hex: String,
}

/// Local cryptographic identity backed by an Ed25519 signing key.
#[derive(Clone)]
pub struct LocalDeviceIdentity {
    signing_key: SigningKey,
    pub profile: DeviceProfile,
}

impl LocalDeviceIdentity {
    /// Generates a fresh cryptographic identity for a device.
    pub fn generate(
        display_name: impl Into<String>,
        avatar_icon: impl Into<String>,
        form_factor: DeviceFormFactor,
        platform: DevicePlatform,
    ) -> Self {
        let mut csprng = OsRng;
        let signing_key = SigningKey::generate(&mut csprng);
        Self::from_signing_key(signing_key, display_name, avatar_icon, form_factor, platform)
    }

    /// Reconstructs a `LocalDeviceIdentity` from a 32-byte secret key seed stored in the OS keystore.
    pub fn from_secret_bytes(
        secret_bytes: &[u8; 32],
        display_name: impl Into<String>,
        avatar_icon: impl Into<String>,
        form_factor: DeviceFormFactor,
        platform: DevicePlatform,
    ) -> Self {
        let signing_key = SigningKey::from_bytes(secret_bytes);
        Self::from_signing_key(signing_key, display_name, avatar_icon, form_factor, platform)
    }

    fn from_signing_key(
        signing_key: SigningKey,
        display_name: impl Into<String>,
        avatar_icon: impl Into<String>,
        form_factor: DeviceFormFactor,
        platform: DevicePlatform,
    ) -> Self {
        let verifying_key = signing_key.verifying_key();
        let pub_bytes = verifying_key.to_bytes();
        let public_key_hex = hex::encode(pub_bytes);
        let device_id = derive_device_id(&pub_bytes);

        Self {
            signing_key,
            profile: DeviceProfile {
                device_id,
                display_name: display_name.into(),
                avatar_icon: avatar_icon.into(),
                form_factor,
                platform,
                public_key_hex,
            },
        }
    }

    /// Exports the 32-byte secret seed for persisting in platform secure storage (Android Keystore, Windows DPAPI, Linux Secret Service).
    pub fn secret_bytes(&self) -> [u8; 32] {
        self.signing_key.to_bytes()
    }

    /// Signs arbitrary handshake or beacon bytes.
    pub fn sign(&self, payload: &[u8]) -> Vec<u8> {
        self.signing_key.sign(payload).to_bytes().to_vec()
    }
}

/// Derives a canonical 16-character uppercase fingerprint ID from a 32-byte Ed25519 public key.
pub fn derive_device_id(public_key_bytes: &[u8; 32]) -> DeviceId {
    let digest = Sha256::digest(public_key_bytes);
    hex::encode_upper(&digest[..8])
}

/// Verifies an Ed25519 signature against a peer's hex-encoded public key.
pub fn verify_peer_signature(public_key_hex: &str, payload: &[u8], signature_bytes: &[u8]) -> bool {
    let Ok(pub_vec) = hex::decode(public_key_hex) else {
        return false;
    };
    let Ok(pub_array): Result<[u8; 32], _> = pub_vec.try_into() else {
        return false;
    };
    let Ok(verifying_key) = VerifyingKey::from_bytes(&pub_array) else {
        return false;
    };
    let Ok(sig) = Signature::from_slice(signature_bytes) else {
        return false;
    };
    verifying_key.verify(payload, &sig).is_ok()
}

/// Computes a symmetric, order-independent Short Authentication String (SAS) from both peers'
/// public keys and a shared session transcript/nonce.
///
/// Sorting the two public keys lexicographically guarantees both sender and receiver compute the
/// exact same 6-digit code and 4-emoji sequence.
pub fn derive_sas_verification(
    public_key_a_hex: &str,
    public_key_b_hex: &str,
    session_context: &[u8],
) -> SasVerification {
    let (first, second) = if public_key_a_hex <= public_key_b_hex {
        (public_key_a_hex, public_key_b_hex)
    } else {
        (public_key_b_hex, public_key_a_hex)
    };

    let mut hasher = Sha256::new();
    hasher.update(b"NEXSEND-SAS-V1:");
    hasher.update(first.as_bytes());
    hasher.update(b":");
    hasher.update(second.as_bytes());
    hasher.update(b":");
    hasher.update(session_context);
    let digest = hasher.finalize();

    let raw_num = u32::from_be_bytes([digest[0], digest[1], digest[2], digest[3]]) % 1_000_000;
    let digits = format!("{:03} {:03}", raw_num / 1_000, raw_num % 1_000);

    let emojis = [
        SAS_EMOJIS[(digest[4] as usize) % SAS_EMOJIS.len()].to_string(),
        SAS_EMOJIS[(digest[5] as usize) % SAS_EMOJIS.len()].to_string(),
        SAS_EMOJIS[(digest[6] as usize) % SAS_EMOJIS.len()].to_string(),
        SAS_EMOJIS[(digest[7] as usize) % SAS_EMOJIS.len()].to_string(),
    ];

    SasVerification { digits, emojis }
}

