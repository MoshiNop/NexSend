//! Milestones 6 & 7: Hotspot, Wi-Fi Direct, Bluetooth LE Fast Beacon, and Connection Upgrade Coordinator.

use crate::boundary::{HotspotCredentials, PlatformHardwareAdapter};
use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceFormFactor, DevicePlatform};
use crate::transport::{TransportEndpoint, TransportKind};
use serde::{Deserialize, Serialize};
use std::sync::Arc;

/// Exact 20-byte Bluetooth Low Energy Fast Advertisement frame used for nearby discovery and wake-up.
///
/// Layout (20 bytes total, fits inside a standard BLE 31-byte advertisement packet):
/// - `[0..2]`: Magic `"NX"` (`0x4E, 0x58`)
/// - `[2]`: Protocol version (`1`)
/// - `[3]`: High nibble = `DevicePlatform`, Low nibble = `DeviceFormFactor`
/// - `[4..12]`: 8-byte binary prefix of the SHA-256 `DeviceId` fingerprint
/// - `[12]`: Transport capability bitmask (`bit 0 = LAN`, `bit 1 = WifiDirect`, `bit 2 = Hotspot`, `bit 3 = BLE`)
/// - `[13..20]`: 7-byte ASCII short pairing token
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BleFastBeacon {
    pub version: u8,
    pub platform: DevicePlatform,
    pub form_factor: DeviceFormFactor,
    pub device_id_hex: String,
    pub supports_lan: bool,
    pub supports_wifi_direct: bool,
    pub supports_hotspot: bool,
    pub short_token: String,
}

impl BleFastBeacon {
    /// Encodes this BLE Fast Beacon into a compact 20-byte advertisement payload.
    pub fn to_bytes(&self) -> CoreResult<[u8; 20]> {
        let id_bytes = hex::decode(&self.device_id_hex).map_err(|_| {
            CoreError::InvalidConfiguration {
                reason: "DeviceId must be 16 hex characters (8 bytes)".to_string(),
            }
        })?;
        if id_bytes.len() < 8 {
            return Err(CoreError::InvalidConfiguration {
                reason: "DeviceId too short for BLE beacon".to_string(),
            });
        }

        let mut out = [0u8; 20];
        out[0] = b'N';
        out[1] = b'X';
        out[2] = self.version;
        out[3] = (platform_to_nibble(self.platform) << 4) | form_factor_to_nibble(self.form_factor);
        out[4..12].copy_from_slice(&id_bytes[..8]);

        let mut caps = 0b1000u8; // BLE always supported
        if self.supports_lan {
            caps |= 0b0001;
        }
        if self.supports_wifi_direct {
            caps |= 0b0010;
        }
        if self.supports_hotspot {
            caps |= 0b0100;
        }
        out[12] = caps;

        let token_bytes = self.short_token.as_bytes();
        let copy_len = token_bytes.len().min(7);
        out[13..13 + copy_len].copy_from_slice(&token_bytes[..copy_len]);
        Ok(out)
    }

    /// Parses a 20-byte BLE service data payload back into a `BleFastBeacon`.
    pub fn from_bytes(raw: &[u8]) -> CoreResult<Self> {
        if raw.len() != 20 || raw[0] != b'N' || raw[1] != b'X' {
            return Err(CoreError::IoError {
                message: "Invalid BLE Fast Beacon magic or length".to_string(),
            });
        }
        let version = raw[2];
        let platform = nibble_to_platform(raw[3] >> 4);
        let form_factor = nibble_to_form_factor(raw[3] & 0x0F);
        let device_id_hex = hex::encode_upper(&raw[4..12]);
        let caps = raw[12];
        let short_token = String::from_utf8_lossy(&raw[13..20])
            .trim_end_matches('\0')
            .to_string();

        Ok(Self {
            version,
            platform,
            form_factor,
            device_id_hex,
            supports_lan: (caps & 0b0001) != 0,
            supports_wifi_direct: (caps & 0b0010) != 0,
            supports_hotspot: (caps & 0b0100) != 0,
            short_token,
        })
    }
}

/// Combined Hotspot + NexSend Pairing Bundle generated when the user starts Guided Hotspot Mode.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct GuidedHotspotSession {
    pub credentials: HotspotCredentials,
    pub transfer_endpoint: TransportEndpoint,
    pub browser_share_url: String,
    pub combined_qr_payload: String,
}

/// Starts a guided local Wi-Fi Hotspot via the OS `PlatformHardwareAdapter` and constructs
/// the auto-join QR code and endpoint descriptors.
pub fn start_guided_hotspot_session(
    hardware: &Arc<dyn PlatformHardwareAdapter>,
    transfer_port: u16,
    browser_share_port: u16,
    short_code: &str,
) -> CoreResult<GuidedHotspotSession> {
    let creds = hardware.start_local_hotspot()?;
    let transfer_ep = TransportEndpoint {
        kind: TransportKind::Hotspot,
        address: format!("{}:{transfer_port}", creds.gateway_ip),
        rtt_ms: Some(3),
    };
    let browser_url = format!("https://{}:{browser_share_port}", creds.gateway_ip);
    let combined_qr = format!(
        "{}#NEXSEND:ip={}&port={transfer_port}&code={short_code}",
        creds.wifi_qr_string, creds.gateway_ip
    );

    Ok(GuidedHotspotSession {
        credentials: creds,
        transfer_endpoint: transfer_ep,
        browser_share_url: browser_url,
        combined_qr_payload: combined_qr,
    })
}

fn platform_to_nibble(p: DevicePlatform) -> u8 {
    match p {
        DevicePlatform::Android => 1,
        DevicePlatform::Windows => 2,
        DevicePlatform::Linux => 3,
        DevicePlatform::Browser => 4,
        DevicePlatform::MacOs => 5,
        DevicePlatform::Ios => 6,
        DevicePlatform::ChromeOs => 7,
    }
}

fn nibble_to_platform(n: u8) -> DevicePlatform {
    match n {
        1 => DevicePlatform::Android,
        2 => DevicePlatform::Windows,
        3 => DevicePlatform::Linux,
        4 => DevicePlatform::Browser,
        5 => DevicePlatform::MacOs,
        6 => DevicePlatform::Ios,
        _ => DevicePlatform::ChromeOs,
    }
}

fn form_factor_to_nibble(f: DeviceFormFactor) -> u8 {
    match f {
        DeviceFormFactor::Phone => 1,
        DeviceFormFactor::Tablet => 2,
        DeviceFormFactor::Laptop => 3,
        DeviceFormFactor::Desktop => 4,
        DeviceFormFactor::Browser => 5,
        DeviceFormFactor::Tv => 6,
    }
}

fn nibble_to_form_factor(n: u8) -> DeviceFormFactor {
    match n {
        1 => DeviceFormFactor::Phone,
        2 => DeviceFormFactor::Tablet,
        3 => DeviceFormFactor::Laptop,
        4 => DeviceFormFactor::Desktop,
        5 => DeviceFormFactor::Browser,
        _ => DeviceFormFactor::Tv,
    }
}
