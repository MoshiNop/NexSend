//! User-controllable settings model (Section 11) with per-type save routing and localization metadata.

use crate::discovery::{
    VisibilityMode, DEFAULT_DISCOVERY_PORT, DEFAULT_TRANSFER_PORT,
};
use crate::web_share::DEFAULT_BROWSER_SHARE_PORT;
use serde::{Deserialize, Serialize};
use std::path::PathBuf;

/// UI theme mode.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ThemePreference {
    System,
    Light,
    Dark,
}

/// Supported UI locales with native script names and RTL awareness (Section 11).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocaleInfo {
    pub code: String,
    pub native_name: String,
    pub is_rtl: bool,
}

/// Built-in locales supported by NexSend's localization catalog (including Bangla and RTL scripts).
pub fn supported_locales() -> Vec<LocaleInfo> {
    vec![
        LocaleInfo {
            code: "en".to_string(),
            native_name: "English".to_string(),
            is_rtl: false,
        },
        LocaleInfo {
            code: "bn".to_string(),
            native_name: "বাংলা (Bangla)".to_string(),
            is_rtl: false,
        },
        LocaleInfo {
            code: "ar".to_string(),
            native_name: "العربية (Arabic)".to_string(),
            is_rtl: true,
        },
        LocaleInfo {
            code: "es".to_string(),
            native_name: "Español".to_string(),
            is_rtl: false,
        },
        LocaleInfo {
            code: "hi".to_string(),
            native_name: "हिन्दी (Hindi)".to_string(),
            is_rtl: false,
        },
    ]
}

/// Rules for routing incoming files into organized folders (Section 7 & 11).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SaveLocationRules {
    pub default_download_dir: String,
    pub route_images_to_pictures: bool,
    pub route_videos_to_videos: bool,
    pub route_documents_to_documents: bool,
    pub route_audio_to_music: bool,
    pub create_per_sender_subfolder: bool,
}

impl Default for SaveLocationRules {
    fn default() -> Self {
        Self {
            default_download_dir: "Downloads/NexSend".to_string(),
            route_images_to_pictures: false,
            route_videos_to_videos: false,
            route_documents_to_documents: false,
            route_audio_to_music: false,
            create_per_sender_subfolder: false,
        }
    }
}

impl SaveLocationRules {
    /// Resolves the target directory for an incoming file based on its MIME type and sender name.
    pub fn resolve_target_dir(&self, mime_type: &str, sender_name: &str) -> PathBuf {
        let mut base = PathBuf::from(&self.default_download_dir);

        if self.route_images_to_pictures && mime_type.starts_with("image/") {
            base.push("Pictures");
        } else if self.route_videos_to_videos && mime_type.starts_with("video/") {
            base.push("Videos");
        } else if self.route_audio_to_music && mime_type.starts_with("audio/") {
            base.push("Music");
        } else if self.route_documents_to_documents
            && (mime_type.starts_with("application/pdf")
                || mime_type.starts_with("text/")
                || mime_type.contains("document"))
        {
            base.push("Documents");
        }

        if self.create_per_sender_subfolder {
            let safe_sender: String = sender_name
                .chars()
                .map(|c| if c.is_alphanumeric() || c == '-' || c == '_' || c == ' ' { c } else { '_' })
                .collect();
            let trimmed = safe_sender.trim();
            if !trimmed.is_empty() {
                base.push(trimmed);
            }
        }

        base
    }
}

/// Complete user settings model managed by `nexsend-core` (Section 11).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AppSettings {
    // Identity & Visibility
    pub device_name: String,
    pub avatar_icon: String,
    pub visibility_mode: VisibilityMode,

    // Save Location & Auto-Accept
    pub save_rules: SaveLocationRules,
    pub auto_accept_trusted_devices: bool,
    pub auto_accept_my_devices: bool,
    pub auto_accept_max_size_mb: u64,

    // Connection & Transport toggles
    pub enable_lan_wifi: bool,
    pub enable_wifi_direct: bool,
    pub enable_hotspot: bool,
    pub enable_bluetooth: bool,
    pub enable_internet_relay_opt_in: bool,
    pub preferred_network_interface: Option<String>,
    pub discovery_port: u16,
    pub transfer_port: u16,

    // Browser Sharing (Section 6 & 11)
    pub browser_share_auto_start: bool,
    pub browser_share_auto_open_desktop_window: bool,
    pub browser_share_port: u16,
    pub browser_share_pin: Option<String>,
    pub browser_share_require_upload_approval: bool,

    // Security & Pairing
    pub require_sas_verification_on_first_connect: bool,

    // Notifications, Theme & Localization
    pub enable_notifications: bool,
    pub enable_sound_and_haptics: bool,
    pub theme: ThemePreference,
    pub accent_color_hex: String,
    pub locale_code: String,

    // Privacy, History & Battery
    pub privacy_no_history_mode: bool,
    pub auto_clear_history_days: Option<u32>,
    pub pause_large_transfers_on_low_battery: bool,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            device_name: "NexSend Device".to_string(),
            avatar_icon: "radar_teal".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            save_rules: SaveLocationRules::default(),
            auto_accept_trusted_devices: true,
            auto_accept_my_devices: true,
            auto_accept_max_size_mb: 2_048, // 2 GiB default auto-accept limit for trusted peers
            enable_lan_wifi: true,
            enable_wifi_direct: true,
            enable_hotspot: true,
            enable_bluetooth: true,
            enable_internet_relay_opt_in: false, // Opt-in only
            preferred_network_interface: None,
            discovery_port: DEFAULT_DISCOVERY_PORT,
            transfer_port: DEFAULT_TRANSFER_PORT,
            browser_share_auto_start: true, // On by default per Section 6 & 11
            browser_share_auto_open_desktop_window: false,
            browser_share_port: DEFAULT_BROWSER_SHARE_PORT,
            browser_share_pin: None,
            browser_share_require_upload_approval: true,
            require_sas_verification_on_first_connect: true,
            enable_notifications: true,
            enable_sound_and_haptics: true,
            theme: ThemePreference::System,
            accent_color_hex: "#006874".to_string(),
            locale_code: "en".to_string(),
            privacy_no_history_mode: false,
            auto_clear_history_days: None,
            pause_large_transfers_on_low_battery: false,
        }
    }
}

