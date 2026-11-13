//! Shared UI localization catalog owned by `nexsend-core`.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Key-value translation bundle for a target locale.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocalizedBundle {
    pub locale_code: String,
    pub is_rtl: bool,
    pub strings: BTreeMap<String, String>,
}

pub fn get_localized_bundle(_locale_code: &str) -> LocalizedBundle {
    let mut strings = BTreeMap::new();
    strings.insert(
        "app.tagline".into(),
        "Fast, private, encrypted file sharing".into(),
    );
    strings.insert("nav.nearby".into(), "Nearby Devices".into());
    strings.insert("nav.browser_share".into(), "Browser Share".into());
    strings.insert("nav.transfers".into(), "Transfers & History".into());
    strings.insert("nav.settings".into(), "Settings".into());
    strings.insert("nav.diagnostics".into(), "Diagnostics".into());
    strings.insert("action.send".into(), "Send".into());
    strings.insert("action.accept".into(), "Accept".into());
    strings.insert("action.decline".into(), "Decline".into());
    strings.insert(
        "visibility.everyone_10m".into(),
        "Visible to Everyone (10m)".into(),
    );
    strings.insert(
        "status.wifi_fast".into(),
        "Connected over local Wi-Fi / LAN — very fast".into(),
    );
    LocalizedBundle {
        locale_code: "en".to_string(),
        is_rtl: false,
        strings,
    }
}
