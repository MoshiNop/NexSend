//! Tauri v2 Desktop Rust Shell (Windows & Linux)
//!
//! Links `nexsend-core` directly in-process and exposes zero-logic command handlers
//! for the React Material 3 UI, plus Windows Firewall (`netsh advfirewall`) and Linux
//! (`ufw` / `firewall-cmd`) helper commands.

use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_web_share::generate_qr_svg;
use nexsend_core::settings::AppSettings;
use nexsend_core::{CoreCommand, CoreStateSnapshot, NexSendCore};
use std::time::{SystemTime, UNIX_EPOCH};

pub struct DesktopShellState {
    pub core: NexSendCore,
}

impl DesktopShellState {
    pub fn new(device_name: impl Into<String>, local_ip: impl Into<String>) -> Self {
        let mut settings = AppSettings::default();
        settings.device_name = device_name.into();
        let platform = if cfg!(target_os = "windows") {
            DevicePlatform::Windows
        } else {
            DevicePlatform::Linux
        };
        let core = NexSendCore::new(
            settings,
            DeviceFormFactor::Desktop,
            platform,
            local_ip,
            None,
        );
        Self { core }
    }

    pub fn get_snapshot_and_qr(&self) -> (CoreStateSnapshot, String) {
        let snap = self.core.state_snapshot(now_ms());
        let svg = generate_qr_svg(
            &snap.browser_share.qr_payload,
            &snap.browser_share.short_access_code,
        );
        (snap, svg)
    }

    pub fn dispatch(&self, cmd: CoreCommand) -> Result<(), String> {
        self.core
            .dispatch(cmd, now_ms())
            .map(|_| ())
            .map_err(|e| e.user_message())
    }

    /// Returns the platform-appropriate firewall allow rule command for private/home networks.
    pub fn firewall_remediation_command(executable_path: &str) -> String {
        if cfg!(target_os = "windows") {
            format!(
                "netsh advfirewall firewall add rule name=\"NexSend Local Sharing\" dir=in action=allow program=\"{executable_path}\" enable=yes profile=private"
            )
        } else {
            "sudo ufw allow 53318:53320/tcp && sudo ufw allow 53318:53320/udp".to_string()
        }
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

