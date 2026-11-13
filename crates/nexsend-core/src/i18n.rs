//! Shared Localization Engine (`i18n`) owned by `nexsend-core`.
//!
//! Provides consistent UI translations across Android, Windows, Linux, and Browser Sharing,
//! with first-class support for English (`en`), Bangla (`bn`), and RTL Arabic (`ar`).

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Complete bundle of localized UI strings for a given locale.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocalizedBundle {
    pub locale_code: String,
    pub is_rtl: bool,
    pub strings: BTreeMap<String, String>,
}

/// Returns the localized UI string catalog for `locale_code` (falling back to `"en"`).
pub fn get_localized_bundle(locale_code: &str) -> LocalizedBundle {
    let mut strings = BTreeMap::new();
    match locale_code.trim().to_ascii_lowercase().as_str() {
        "bn" => {
            strings.insert("app.tagline".into(), "দ্রুত, গোপনীয় এবং নিরাপদ ফাইল শেয়ারিং".into());
            strings.insert("nav.nearby".into(), "কাছাকাছি ডিভাইস".into());
            strings.insert("nav.browser_share".into(), "ব্রাউজার শেয়ার".into());
            strings.insert("nav.transfers".into(), "ট্রান্সফার ও হিস্ট্রি".into());
            strings.insert("nav.settings".into(), "সেটিংস".into());
            strings.insert("nav.diagnostics".into(), "ডায়াগনস্টিকস".into());
            strings.insert("action.send".into(), "পাঠান".into());
            strings.insert("action.accept".into(), "গ্রহণ করুন".into());
            strings.insert("action.decline".into(), "বাতিল করুন".into());
            strings.insert("visibility.everyone_10m".into(), "সবার জন্য দৃশ্যমান (১০ মিনিট)".into());
            strings.insert("status.wifi_fast".into(), "ওয়াই-ফাই এর মাধ্যমে সংযুক্ত — অত্যন্ত দ্রুত".into());
            LocalizedBundle {
                locale_code: "bn".to_string(),
                is_rtl: false,
                strings,
            }
        }
        "ar" => {
            strings.insert("app.tagline".into(), "مشاركة ملفات سريعة وخاصة وآمنة".into());
            strings.insert("nav.nearby".into(), "الأجهزة القريبة".into());
            strings.insert("nav.browser_share".into(), "المشاركة عبر المتصفح".into());
            strings.insert("nav.transfers".into(), "التحويلات والسجل".into());
            strings.insert("nav.settings".into(), "الإعدادات".into());
            strings.insert("nav.diagnostics".into(), "التشخيص".into());
            strings.insert("action.send".into(), "إرسال".into());
            strings.insert("action.accept".into(), "قبول".into());
            strings.insert("action.decline".into(), "رفض".into());
            strings.insert("visibility.everyone_10m".into(), "مرئي للجميع (10 دقائق)".into());
            strings.insert("status.wifi_fast".into(), "متصل عبر الشبكة المحلية — سريع جداً".into());
            LocalizedBundle {
                locale_code: "ar".to_string(),
                is_rtl: true,
                strings,
            }
        }
        _ => {
            strings.insert("app.tagline".into(), "Fast, private, encrypted file sharing".into());
            strings.insert("nav.nearby".into(), "Nearby Devices".into());
            strings.insert("nav.browser_share".into(), "Browser Share".into());
            strings.insert("nav.transfers".into(), "Transfers & History".into());
            strings.insert("nav.settings".into(), "Settings".into());
            strings.insert("nav.diagnostics".into(), "Diagnostics".into());
            strings.insert("action.send".into(), "Send".into());
            strings.insert("action.accept".into(), "Accept".into());
            strings.insert("action.decline".into(), "Decline".into());
            strings.insert("visibility.everyone_10m".into(), "Visible to Everyone (10m)".into());
            strings.insert("status.wifi_fast".into(), "Connected over local Wi-Fi / LAN — very fast".into());
            LocalizedBundle {
                locale_code: "en".to_string(),
                is_rtl: false,
                strings,
            }
        }
    }
}
