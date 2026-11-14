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

pub fn normalize_locale(locale_code: &str) -> &'static str {
    let base = locale_code
        .trim()
        .split(['-', '_'])
        .next()
        .unwrap_or("en")
        .to_ascii_lowercase();
    match base.as_str() {
        "es" => "es",
        "fr" => "fr",
        "de" => "de",
        "ar" => "ar",
        _ => "en",
    }
}

pub fn get_localized_bundle(locale_code: &str) -> LocalizedBundle {
    let code = normalize_locale(locale_code);
    let mut strings = BTreeMap::new();

    match code {
        "es" => {
            strings.insert(
                "app.tagline".into(),
                "Compartición de archivos rápida, privada y cifrada".into(),
            );
            strings.insert("nav.nearby".into(), "Dispositivos cercanos".into());
            strings.insert("nav.browser_share".into(), "Compartir por navegador".into());
            strings.insert("nav.transfers".into(), "Transferencias e historial".into());
            strings.insert("nav.settings".into(), "Ajustes".into());
            strings.insert("nav.diagnostics".into(), "Diagnósticos".into());
            strings.insert("action.send".into(), "Enviar".into());
            strings.insert("action.accept".into(), "Aceptar".into());
            strings.insert("action.decline".into(), "Rechazar".into());
            strings.insert(
                "visibility.everyone_10m".into(),
                "Visible para todos (10m)".into(),
            );
            strings.insert(
                "status.wifi_fast".into(),
                "Conectado por Wi-Fi / LAN local — muy rápido".into(),
            );
        }
        "fr" => {
            strings.insert(
                "app.tagline".into(),
                "Partage de fichiers rapide, privé et chiffré".into(),
            );
            strings.insert("nav.nearby".into(), "Appareils à proximité".into());
            strings.insert("nav.browser_share".into(), "Partage navigateur".into());
            strings.insert("nav.transfers".into(), "Transferts et historique".into());
            strings.insert("nav.settings".into(), "Paramètres".into());
            strings.insert("nav.diagnostics".into(), "Diagnostics".into());
            strings.insert("action.send".into(), "Envoyer".into());
            strings.insert("action.accept".into(), "Accepter".into());
            strings.insert("action.decline".into(), "Refuser".into());
            strings.insert(
                "visibility.everyone_10m".into(),
                "Visible par tous (10m)".into(),
            );
            strings.insert(
                "status.wifi_fast".into(),
                "Connecté en Wi-Fi / LAN local — très rapide".into(),
            );
        }
        "de" => {
            strings.insert(
                "app.tagline".into(),
                "Schnelles, privates und verschlüsseltes Teilen von Dateien".into(),
            );
            strings.insert("nav.nearby".into(), "Geräte in der Nähe".into());
            strings.insert("nav.browser_share".into(), "Browser-Freigabe".into());
            strings.insert("nav.transfers".into(), "Übertragungen & Verlauf".into());
            strings.insert("nav.settings".into(), "Einstellungen".into());
            strings.insert("nav.diagnostics".into(), "Diagnose".into());
            strings.insert("action.send".into(), "Senden".into());
            strings.insert("action.accept".into(), "Annehmen".into());
            strings.insert("action.decline".into(), "Ablehnen".into());
            strings.insert(
                "visibility.everyone_10m".into(),
                "Für alle sichtbar (10m)".into(),
            );
            strings.insert(
                "status.wifi_fast".into(),
                "Über lokales WLAN / LAN verbunden — sehr schnell".into(),
            );
        }
        "ar" => {
            strings.insert(
                "app.tagline".into(),
                "مشاركة ملفات سريعة وخاصة ومشفرة".into(),
            );
            strings.insert("nav.nearby".into(), "الأجهزة القريبة".into());
            strings.insert("nav.browser_share".into(), "المشاركة عبر المتصفح".into());
            strings.insert("nav.transfers".into(), "التحويلات والسجل".into());
            strings.insert("nav.settings".into(), "الإعدادات".into());
            strings.insert("nav.diagnostics".into(), "التشخيص".into());
            strings.insert("action.send".into(), "إرسال".into());
            strings.insert("action.accept".into(), "قبول".into());
            strings.insert("action.decline".into(), "رفض".into());
            strings.insert(
                "visibility.everyone_10m".into(),
                "مرئي للجميع (10 دقائق)".into(),
            );
            strings.insert(
                "status.wifi_fast".into(),
                "متصل عبر Wi-Fi / شبكة محلية — سريع جدًا".into(),
            );
        }
        _ => {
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
        }
    }

    LocalizedBundle {
        locale_code: code.to_string(),
        is_rtl: code == "ar",
        strings,
    }
}
