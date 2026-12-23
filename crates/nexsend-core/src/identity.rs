//! Cryptographic device identity, peer metadata, and Short Authentication String (SAS) derivation.

use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

/// Canonical 16-character uppercase hex SHA-256 prefix of the peer's Ed25519 public key.
pub type DeviceId = String;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum DeviceFormFactor {
    Phone,
    Tablet,
    Laptop,
    Desktop,
    Browser,
    Tv,
}

impl DeviceFormFactor {
    /// Compact lowercase URI slug used in `nexsend://pair?...&ff=<slug>`.
    pub fn as_uri_slug(self) -> &'static str {
        match self {
            Self::Phone => "phone",
            Self::Tablet => "tablet",
            Self::Laptop => "laptop",
            Self::Desktop => "desktop",
            Self::Browser => "browser",
            Self::Tv => "tv",
        }
    }

    /// Parses a case-insensitive `ff` query parameter from a `nexsend://pair` URI.
    pub fn from_uri_slug(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "phone" | "mobile" | "handset" => Some(Self::Phone),
            "tablet" | "pad" => Some(Self::Tablet),
            "laptop" | "notebook" => Some(Self::Laptop),
            "desktop" | "pc" | "workstation" => Some(Self::Desktop),
            "browser" | "web" => Some(Self::Browser),
            "tv" | "television" => Some(Self::Tv),
            _ => None,
        }
    }
}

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

impl DevicePlatform {
    /// Compact lowercase URI slug used in `nexsend://pair?...&pf=<slug>`.
    pub fn as_uri_slug(self) -> &'static str {
        match self {
            Self::Android => "android",
            Self::Windows => "windows",
            Self::Linux => "linux",
            Self::Browser => "browser",
            Self::MacOs => "macos",
            Self::Ios => "ios",
            Self::ChromeOs => "chromeos",
        }
    }

    /// Parses a case-insensitive `pf` query parameter from a `nexsend://pair` URI.
    pub fn from_uri_slug(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "android" => Some(Self::Android),
            "windows" | "win" | "win32" => Some(Self::Windows),
            "linux" => Some(Self::Linux),
            "browser" | "web" => Some(Self::Browser),
            "macos" | "mac" | "osx" | "darwin" => Some(Self::MacOs),
            "ios" | "ipados" => Some(Self::Ios),
            "chromeos" | "cros" => Some(Self::ChromeOs),
            _ => None,
        }
    }

    /// Default form factor when `pf` is specified without `ff`.
    pub fn default_form_factor(self) -> DeviceFormFactor {
        match self {
            Self::Android | Self::Ios => DeviceFormFactor::Phone,
            Self::Browser => DeviceFormFactor::Browser,
            Self::ChromeOs => DeviceFormFactor::Laptop,
            Self::Windows | Self::Linux | Self::MacOs => DeviceFormFactor::Desktop,
        }
    }
}

/// Curated 32-emoji lookup table for visual SAS verification across platforms.
const SAS_EMOJIS: [&str; 32] = [
    "🚀", "🦊", "🌈", "🎸", "🐬", "🌻", "🍕", "⚡",
    "🦉", "🍀", "🎈", "🐢", "🍉", "🔑", "🧭", "🦋",
    "🔥", "🐳", "🍎", "🎯", "🌵", "🐧", "🍋", "🔔",
    "🌙", "🦁", "🍓", "💎", "🌴", "🐙", "🍒", "👑",
];

/// Out-of-band pairing verification code derived from the session transcript and peer public keys.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SasVerification {
    pub digits: String,
    pub emojis: [String; 4],
}

/// Public identity and capability profile advertised over discovery and handshake frames.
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

/// Local device identity backed by an Ed25519 signing keypair.
#[derive(Clone)]
pub struct LocalDeviceIdentity {
    signing_key: SigningKey,
    pub profile: DeviceProfile,
}

impl LocalDeviceIdentity {
    pub fn generate(
        display_name: impl Into<String>,
        avatar_icon: impl Into<String>,
        form_factor: DeviceFormFactor,
        platform: DevicePlatform,
    ) -> Self {
        // The key is built from OS entropy directly so key generation does not depend on which
        // `rand_core` generation the signature crate happens to use.
        let mut seed = zeroize::Zeroizing::new([0u8; 32]);
        rand::RngCore::fill_bytes(&mut OsRng, &mut *seed);
        let signing_key = SigningKey::from_bytes(&seed);
        Self::from_signing_key(signing_key, display_name, avatar_icon, form_factor, platform)
    }

    /// Reconstructs the identity from a 32-byte seed persisted in platform secure storage.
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

    pub fn secret_bytes(&self) -> [u8; 32] {
        self.signing_key.to_bytes()
    }

    pub fn sign(&self, payload: &[u8]) -> Vec<u8> {
        self.signing_key.sign(payload).to_bytes().to_vec()
    }
}

/// Derives the 64-bit SHA-256 prefix of an Ed25519 public key as a 16-char uppercase hex string.
pub fn derive_device_id(public_key_bytes: &[u8; 32]) -> DeviceId {
    let digest = Sha256::digest(public_key_bytes);
    hex::encode_upper(&digest[..8])
}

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

/// Computes a symmetric Short Authentication String (SAS) from both peers' public keys
/// and the session transcript context. Public keys are sorted lexicographically so both
/// endpoints derive the same value regardless of connection role.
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
