//! UI text catalog owned by `nexsend-core`. NexSend ships in English only; the locale
//! fields stay in the data contract so stored settings and front ends keep working.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Metadata describing a supported UI language locale.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocaleInfo {
    pub code: String,
    pub native_name: String,
    pub is_rtl: bool,
}

/// Key-value UI text bundle with RTL layout direction metadata.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocalizedBundle {
    pub locale_code: String,
    pub is_rtl: bool,
    pub strings: BTreeMap<String, String>,
}

const LOCALE_TABLE: &[(&str, &str, bool)] = &[("en", "English", false)];

/// Returns the supported UI locales: English only.
pub fn supported_locales() -> Vec<LocaleInfo> {
    LOCALE_TABLE
        .iter()
        .map(|&(code, native_name, is_rtl)| LocaleInfo {
            code: code.to_string(),
            native_name: native_name.to_string(),
            is_rtl,
        })
        .collect()
}

/// Maps any locale tag to `"en"`, the only shipped language. A settings file written by
/// an earlier build that offered other languages therefore loads as English.
pub fn normalize_locale(_locale_code: &str) -> &'static str {
    "en"
}

const EN_TRANSLATIONS: &[(&str, &str)] = &[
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
    ("web.subtitle", "Local Wi-Fi connection (HTTP) • No app needed"),
    ("web.connected", "Connected"),
    ("web.awaiting", "Awaiting Host Approval"),
    ("web.declined", "Access Declined"),
    ("web.paused", "Paused"),
    ("web.expired_short", "Link Expired"),
    ("web.offline", "Offline"),
    ("web.drop_hint", "Drag & drop files here or click to upload"),
    ("web.drop_title", "Tap or drag files here"),
    ("web.drop_sub", "Integrity checked on receipt"),
    ("web.upload_title", "Send Files or Folders to This Device"),
    ("web.upload_title_mobile", "Send Files to This Device"),
    ("web.upload_button", "Send to Device"),
    ("web.select_files", "Select Files"),
    ("web.select_folder", "Select Folder"),
    ("web.text_title", "Send Instant Text / Link / Clipboard"),
    ("web.send_text", "Send Text Instantly"),
    ("web.avail_title", "Available to Download"),
    ("web.download_all", "Download All"),
    ("web.refresh", "Refresh"),
    ("web.download_button", "Download"),
    ("web.download_zip", "Download ZIP"),
    ("web.preparing", "Preparing…"),
    ("web.preparing_zip", "Preparing ZIP…"),
    ("web.no_items", "No files are shared for download right now."),
    ("web.waiting_approval", "Waiting for approval on the receiving device…"),
    ("web.pin_title", "Host Session PIN Required"),
    ("web.pin_prompt", "Enter PIN to unlock shared files"),
    ("web.pin_btn", "Unlock Session"),
    ("web.paused_msg", "Browser sharing is currently paused by the host device."),
    ("web.locked_msg", "Locked with PIN. Enter the PIN above to view and download shared files."),
    ("web.expired", "This share link has expired."),
    ("web.e2ee_active", "Fragment E2EE Active (AES-256-GCM)"),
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

/// Returns the UI text bundle. NexSend ships in English only, so every requested
/// locale resolves to the English catalog with left-to-right layout.
pub fn get_localized_bundle(locale_code: &str) -> LocalizedBundle {
    let canonical = normalize_locale(locale_code);
    let strings = EN_TRANSLATIONS
        .iter()
        .map(|&(key, value)| (key.to_string(), value.to_string()))
        .collect::<BTreeMap<_, _>>();

    LocalizedBundle {
        locale_code: canonical.to_string(),
        is_rtl: false,
        strings,
    }
}
