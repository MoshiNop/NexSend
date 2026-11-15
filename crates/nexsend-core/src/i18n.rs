//! Shared English UI text catalog owned by `nexsend-core`.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Key-value UI text bundle (English-only).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocalizedBundle {
    pub locale_code: String,
    pub is_rtl: bool,
    pub strings: BTreeMap<String, String>,
}

/// Supported UI locales as `(code, native_label)`.
pub fn supported_locales() -> &'static [(&'static str, &'static str)] {
    &[("en", "English")]
}

pub fn normalize_locale(_locale_code: &str) -> &'static str {
    "en"
}

/// `(key, en)`
const TRANSLATIONS: &[(&str, &str)] = &[
    // App & Trust
    ("app.tagline", "Fast, private, encrypted file sharing"),
    ("app.always_encrypted", "Always encrypted on your local network"),
    (
        "app.always_encrypted_detail",
        "All peer transfers are automatically verified and encrypted end-to-end (ChaCha20-Poly1305 + BLAKE3).",
    ),
    // Navigation
    ("nav.nearby", "Nearby Devices"),
    ("nav.receive", "Receive"),
    ("nav.files", "Files"),
    ("nav.browser_share", "Browser Share"),
    ("nav.transfers", "Transfers & History"),
    ("nav.settings", "Settings"),
    ("nav.diagnostics", "Diagnostics"),
    // Actions
    ("action.send", "Send"),
    ("action.accept", "Accept"),
    ("action.decline", "Decline"),
    ("action.cancel", "Cancel"),
    ("action.retry", "Retry"),
    ("action.close", "Close"),
    ("action.save", "Save"),
    ("action.done", "Done"),
    ("action.copy", "Copy"),
    ("action.unlock", "Unlock"),
    ("action.lock", "Lock"),
    ("action.delete", "Delete"),
    ("action.browse", "Choose Folder"),
    // Visibility & Status
    ("visibility.everyone", "Visible to Everyone"),
    ("visibility.everyone_10m", "Visible to Everyone (10m)"),
    ("visibility.trusted_only", "Trusted Devices Only"),
    ("visibility.hidden", "Hidden"),
    ("status.wifi_fast", "Connected over local Wi-Fi / LAN — very fast"),
    ("status.scanning", "Scanning local network for devices…"),
    ("status.ready", "Ready to receive"),
    // Transfers
    ("transfer.staged_files", "Selected files"),
    ("transfer.sending", "Sending…"),
    ("transfer.receiving", "Receiving…"),
    ("transfer.completed", "Completed"),
    ("transfer.failed", "Failed"),
    ("transfer.cancelled", "Cancelled"),
    ("transfer.verify_code", "Confirm 6-digit security code"),
    (
        "transfer.verify_code_hint",
        "Check that this 6-digit code matches on the other device before saving files.",
    ),
    ("transfer.ask_to_save", "Always ask before saving"),
    // Connect & Browser Share
    ("connect.title", "Connect & Share"),
    ("connect.browser_share_title", "Share via Browser"),
    (
        "connect.browser_share_subtitle",
        "Anyone on this Wi-Fi can open the link in a browser — no app needed.",
    ),
    ("connect.access_code", "Web Access Code"),
    ("connect.pin_required", "Require PIN to open link"),
    ("connect.trust_visitor_30m", "Allow & Trust Visitor (30 min)"),
    ("connect.upload_approval", "Approve browser uploads"),
    ("connect.qr_scan", "Scan Pairing QR"),
    // Settings & Privacy
    ("settings.device_name", "Device Name"),
    ("settings.language", "Language"),
    ("settings.theme", "Appearance"),
    ("settings.theme_system", "Follow System"),
    ("settings.theme_light", "Light"),
    ("settings.theme_dark", "Dark"),
    ("settings.theme_dynamic", "Dynamic Color"),
    ("settings.download_folder", "Download Folder"),
    ("settings.quick_save", "Auto-Accept Mode"),
    ("settings.privacy_no_history", "Private mode (do not save transfer history)"),
    ("settings.auto_clear_history", "Auto-clear history (days)"),
    (
        "settings.first_contact_verify",
        "Verify 6-digit security code for new devices",
    ),
    ("settings.trusted_devices", "Trusted & Blocked Devices"),
    ("settings.network_ports", "Advanced Network & Ports"),
    // Web Share Portal
    ("web.title", "NexSend Browser Share"),
    ("web.drop_hint", "Drag & drop files here or click to upload"),
    ("web.upload_button", "Send to Device"),
    ("web.download_button", "Download"),
    ("web.waiting_approval", "Waiting for approval on the receiving device…"),
    ("web.pin_prompt", "Enter PIN to unlock shared files"),
    ("web.expired", "This share link has expired."),
    // Safe Vault
    ("vault.title", "Safe Vault"),
    ("vault.pin_prompt", "Enter your Safe Vault PIN"),
    (
        "vault.confirm_delete",
        "Permanently delete this locked file? This cannot be undone.",
    ),
    (
        "vault.confirm_lock",
        "Encrypt and move this file into Safe Vault?",
    ),
];

pub fn get_localized_bundle(_locale_code: &str) -> LocalizedBundle {
    let mut strings = BTreeMap::new();
    for &(key, en) in TRANSLATIONS {
        strings.insert(key.to_string(), en.to_string());
    }

    LocalizedBundle {
        locale_code: "en".to_string(),
        is_rtl: false,
        strings,
    }
}
