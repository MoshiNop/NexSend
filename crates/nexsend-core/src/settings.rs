use crate::discovery::{VisibilityMode, DEFAULT_DISCOVERY_PORT, DEFAULT_TRANSFER_PORT};
use crate::web_share::DEFAULT_BROWSER_SHARE_PORT;
use serde::{Deserialize, Serialize};
use std::path::PathBuf;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ThemePreference {
    System,
    Light,
    Dark,
    Amoled,
    Dynamic,
}

/// Surface palettes the interface can wear. The first is the default.
pub const UI_SKINS: &[&str] = &["paper", "mist", "sage", "snow"];

/// Accent colors the interface can use. The first is the default. `"dynamic"` takes the
/// accent from the system (Android 12+ wallpaper colors); shells without one use the default.
pub const UI_ACCENTS: &[&str] = &[
    "claret", "ochre", "pine", "azure", "iris", "mulberry", "dynamic",
];

/// Returns the canonical name of a surface palette, or the default for an unknown one.
pub fn normalize_ui_skin(raw: &str) -> &'static str {
    let wanted = raw.trim().to_ascii_lowercase();
    UI_SKINS
        .iter()
        .copied()
        .find(|skin| *skin == wanted)
        .unwrap_or(UI_SKINS[0])
}

/// Returns the canonical name of an accent color, or the default for an unknown one.
pub fn normalize_ui_accent(raw: &str) -> &'static str {
    let wanted = raw.trim().to_ascii_lowercase();
    UI_ACCENTS
        .iter()
        .copied()
        .find(|accent| *accent == wanted)
        .unwrap_or(UI_ACCENTS[0])
}

/// Normalizes cross-platform Web Share link expiry strings into canonical policy codes.
pub fn normalize_link_expiry_code(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "1h" | "1 hour" => "1h",
        "24h" | "24 hours" => "24h",
        "7d" | "7 days" => "7d",
        "one-time" | "one_time" | "onetime" | "1-time" | "1 download" => "one-time",
        _ => "unlimited",
    }
}

/// Strategy used by a receiving device when a file already exists at the destination path.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum ConflictResolutionPolicy {
    /// Keep both files by appending `(1)`, `(2)`, etc. (default).
    #[default]
    Rename,
    /// Atomically replace the existing file once the new copy is BLAKE3-verified.
    Overwrite,
    /// Skip transferring if the destination file already matches the incoming size and BLAKE3 hash; otherwise rename.
    SkipIdentical,
}

/// Quick Save mode for incoming transfers.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum QuickSaveMode {
    /// Always prompt the user to Accept or Decline incoming files.
    Off,
    /// Automatically accept files only from Favorite / Trusted / MyDevice peers.
    Favorites,
    /// Automatically accept incoming files from everyone on the local network.
    On,
}

/// Send Mode controlling how staged items are distributed.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum SendMode {
    /// Send to a single tapped recipient.
    SingleRecipient,
    /// Broadcast to multiple selected recipients simultaneously.
    MultipleRecipients,
    /// Host staged items on the embedded HTTP server and display a QR code + URL link.
    ShareViaLink,
}

/// Generates a memorable `"Adjective Noun"` device alias.
pub fn generate_random_alias(seed: u64) -> String {
    const ADJECTIVES: &[&str] = &[
        "Crimson", "Cobalt", "Emerald", "Solar", "Velvet", "Electric", "Cosmic", "Amber",
        "Glacier", "Swift", "Silent", "Luminous", "Radiant", "Quantum", "Nordic", "Jade",
    ];
    const NOUNS: &[&str] = &[
        "Falcon", "Otter", "Lynx", "Comet", "Orca", "Fox", "Puma", "Heron", "Badger", "Dolphin",
        "Raven", "Phoenix", "Tiger", "Narwhal", "Condor", "Panther",
    ];
    let adj = ADJECTIVES[(seed as usize) % ADJECTIVES.len()];
    let noun = NOUNS[((seed >> 8) as usize) % NOUNS.len()];
    format!("{adj} {noun}")
}

pub use crate::i18n::{supported_locales, LocaleInfo};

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
                .map(|c| {
                    if c.is_alphanumeric() || c == '-' || c == '_' || c == ' ' {
                        c
                    } else {
                        '_'
                    }
                })
                .collect();
            let trimmed = safe_sender.trim();
            if !trimmed.is_empty() {
                base.push(trimmed);
            }
        }

        base
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct AppSettings {
    pub device_name: String,
    pub avatar_icon: String,
    pub visibility_mode: VisibilityMode,
    pub save_rules: SaveLocationRules,
    pub auto_accept_trusted_devices: bool,
    pub auto_accept_my_devices: bool,
    pub auto_accept_max_size_mb: u64,
    pub enable_lan_wifi: bool,
    pub enable_wifi_direct: bool,
    pub enable_hotspot: bool,
    pub enable_bluetooth: bool,
    pub enable_internet_relay_opt_in: bool,
    pub preferred_network_interface: Option<String>,
    pub discovery_port: u16,
    pub transfer_port: u16,
    pub multicast_address: String,
    pub quick_save_mode: QuickSaveMode,
    pub conflict_resolution_policy: ConflictResolutionPolicy,
    pub send_mode: SendMode,
    pub encryption_enabled: bool,
    pub save_to_gallery: bool,
    pub auto_finish_transfers: bool,
    pub ignore_virtual_vpn_interfaces: bool,
    pub speed_boost_enabled: bool,
    pub auto_close_when_done: bool,
    pub encrypt_files_before_send: bool,
    pub secure_share_aes256: bool,
    pub large_file_link_expiry: String,
    pub large_file_link_password_enabled: bool,
    pub large_file_link_password: String,
    pub browser_share_auto_start: bool,
    pub browser_share_auto_open_desktop_window: bool,
    pub browser_share_port: u16,
    pub browser_share_pin: Option<String>,
    pub browser_share_require_upload_approval: bool,
    #[serde(default = "default_true")]
    pub browser_share_require_visitor_approval: bool,
    pub require_sas_verification_on_first_connect: bool,
    pub enable_notifications: bool,
    pub enable_sound_and_haptics: bool,
    pub theme: ThemePreference,
    pub accent_color_hex: String,
    /// Surface palette, one of [`UI_SKINS`].
    pub ui_skin: String,
    /// Accent color, one of [`UI_ACCENTS`].
    pub ui_accent: String,
    pub locale_code: String,
    pub privacy_no_history_mode: bool,
    pub auto_clear_history_days: Option<u32>,
    pub pause_large_transfers_on_low_battery: bool,
    #[serde(default = "default_true")]
    pub close_to_tray: bool,
    #[serde(default)]
    pub launch_minimized: bool,
    #[serde(default)]
    pub max_upload_bytes_per_sec: u64,
    #[serde(default)]
    pub max_download_bytes_per_sec: u64,
    #[serde(default)]
    pub relay_server_url: String,
    #[serde(default)]
    pub enable_clipboard_sync: bool,
    #[serde(default = "default_true")]
    pub enable_localsend_compat: bool,
    #[serde(default)]
    pub localsend_pin: Option<String>,
    /// PairDrop compatibility keeps a connection to a signalling server outside the local
    /// network (`pairdrop_server_url`), so it is opt-in: off unless the user turns it on.
    #[serde(default)]
    pub enable_pairdrop_compat: bool,
    #[serde(default = "default_pairdrop_server_url")]
    pub pairdrop_server_url: String,
    #[serde(default)]
    pub pairdrop_room_secrets: Vec<String>,
    /// Quick Share compatibility announces the name of this device to every phone and computer
    /// on the network, like LocalSend compatibility, and only while it is visible to everyone.
    #[serde(default = "default_true")]
    pub enable_quickshare_compat: bool,
}

impl AppSettings {
    /// Synchronizes mirrored settings fields and keeps mandatory wire encryption flags honest.
    pub fn normalize_consistency(&mut self) {
        self.locale_code = crate::i18n::normalize_locale(&self.locale_code).to_string();
        // Appearance is three choices: mode (light, dark or the system's), surface palette and
        // accent. The two older modes fold into them: pure black is the dark Snow palette, and
        // system colors are an accent.
        match self.theme {
            ThemePreference::Amoled => {
                self.theme = ThemePreference::Dark;
                self.ui_skin = "snow".to_string();
            }
            ThemePreference::Dynamic => {
                self.theme = ThemePreference::System;
                self.ui_accent = "dynamic".to_string();
            }
            _ => {}
        }
        self.ui_skin = normalize_ui_skin(&self.ui_skin).to_string();
        self.ui_accent = normalize_ui_accent(&self.ui_accent).to_string();
        self.auto_finish_transfers = self.auto_close_when_done;
        self.large_file_link_expiry =
            normalize_link_expiry_code(&self.large_file_link_expiry).to_string();
        // Wire transport always enforces X25519 + ChaCha20-Poly1305 + BLAKE3 authentication.
        self.encryption_enabled = true;
        self.encrypt_files_before_send = true;
        self.secure_share_aes256 = true;

        match self.quick_save_mode {
            QuickSaveMode::Off => {
                self.auto_accept_trusted_devices = false;
                self.auto_accept_my_devices = false;
            }
            QuickSaveMode::Favorites | QuickSaveMode::On => {
                self.auto_accept_trusted_devices = true;
                self.auto_accept_my_devices = true;
            }
        }

        let normalized_pin = if self.large_file_link_password_enabled {
            let trimmed = self.large_file_link_password.trim();
            if trimmed.len() >= 4 {
                Some(trimmed.chars().take(32).collect::<String>())
            } else {
                self.browser_share_pin
                    .as_deref()
                    .map(str::trim)
                    .filter(|p| p.len() >= 4)
                    .map(|p| p.chars().take(32).collect::<String>())
            }
        } else {
            None
        };
        self.browser_share_pin = normalized_pin.clone();
        self.large_file_link_password_enabled = normalized_pin.is_some();
        self.large_file_link_password = normalized_pin.unwrap_or_default();

        self.localsend_pin = self
            .localsend_pin
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(|s| s.chars().take(32).collect());

        let trimmed_pd = self.pairdrop_server_url.trim();
        self.pairdrop_server_url = if trimmed_pd.is_empty() {
            default_pairdrop_server_url()
        } else {
            trimmed_pd.trim_end_matches('/').to_string()
        };

        let mut dedup_secrets = Vec::new();
        for sec in &self.pairdrop_room_secrets {
            let clean = sec.trim();
            if (64..=256).contains(&clean.len())
                && clean.is_ascii()
                && !dedup_secrets.iter().any(|s: &String| s == clean)
            {
                dedup_secrets.push(clean.to_string());
            }
        }
        self.pairdrop_room_secrets = dedup_secrets;
    }
}

fn default_pairdrop_server_url() -> String {
    "https://pairdrop.net".to_string()
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            device_name: "NexSend Device".to_string(),
            avatar_icon: "radar_teal".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            save_rules: SaveLocationRules::default(),
            auto_accept_trusted_devices: false,
            auto_accept_my_devices: false,
            auto_accept_max_size_mb: 2_048,
            enable_lan_wifi: true,
            enable_wifi_direct: true,
            enable_hotspot: true,
            enable_bluetooth: true,
            enable_internet_relay_opt_in: false,
            preferred_network_interface: None,
            discovery_port: DEFAULT_DISCOVERY_PORT,
            transfer_port: DEFAULT_TRANSFER_PORT,
            multicast_address: "224.0.0.167".to_string(),
            quick_save_mode: QuickSaveMode::Off,
            conflict_resolution_policy: ConflictResolutionPolicy::Rename,
            send_mode: SendMode::SingleRecipient,
            encryption_enabled: true,
            save_to_gallery: true,
            auto_finish_transfers: true,
            ignore_virtual_vpn_interfaces: true,
            speed_boost_enabled: true,
            auto_close_when_done: true,
            encrypt_files_before_send: true,
            secure_share_aes256: true,
            large_file_link_expiry: "24h".to_string(),
            large_file_link_password_enabled: false,
            large_file_link_password: String::new(),
            browser_share_auto_start: true,
            browser_share_auto_open_desktop_window: false,
            browser_share_port: DEFAULT_BROWSER_SHARE_PORT,
            browser_share_pin: None,
            browser_share_require_upload_approval: true,
            browser_share_require_visitor_approval: true,
            require_sas_verification_on_first_connect: true,
            enable_notifications: true,
            enable_sound_and_haptics: true,
            theme: ThemePreference::System,
            accent_color_hex: "#486D9A".to_string(),
            ui_skin: UI_SKINS[0].to_string(),
            ui_accent: UI_ACCENTS[0].to_string(),
            locale_code: "en".to_string(),
            privacy_no_history_mode: false,
            auto_clear_history_days: None,
            pause_large_transfers_on_low_battery: false,
            close_to_tray: true,
            launch_minimized: false,
            max_upload_bytes_per_sec: 0,
            max_download_bytes_per_sec: 0,
            relay_server_url: String::new(),
            enable_clipboard_sync: false,
            enable_localsend_compat: true,
            localsend_pin: None,
            enable_pairdrop_compat: false,
            pairdrop_server_url: default_pairdrop_server_url(),
            pairdrop_room_secrets: Vec::new(),
            enable_quickshare_compat: true,
        }
    }
}

fn default_true() -> bool {
    true
}
