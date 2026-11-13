//! Tauri v2 Desktop Rust Shell (Windows & Linux)
//!
//! Links `nexsend-core` directly in-process and exposes zero-logic command handlers
//! for the React Material 3 UI, state persistence, and Windows/Linux firewall helper commands.

use nexsend_core::folder_scanner::scan_paths_for_transfer;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_transport::{send_files_over_lan, CompletedLanTransfer, OutgoingFileSpec};
use nexsend_core::net_web_share::generate_qr_svg;
use nexsend_core::runtime::{NexSendRuntime, RuntimeConfig};
use nexsend_core::settings::AppSettings;
use nexsend_core::{CoreCommand, CoreResult, CoreStateSnapshot, NexSendCore};
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

pub struct DesktopShellState {
    pub core: NexSendCore,
    pub data_dir: Option<PathBuf>,
}

impl DesktopShellState {
    pub fn new(device_name: impl Into<String>, local_ip: impl Into<String>) -> Self {
        let mut settings = AppSettings::default();
        settings.device_name = device_name.into();
        let platform = Self::host_platform();
        let core = NexSendCore::new(
            settings,
            DeviceFormFactor::Desktop,
            platform,
            local_ip,
            None,
        );
        Self {
            core,
            data_dir: None,
        }
    }

    /// Loads persisted device identity, trusted peers, settings, and history from `data_dir`.
    pub fn load_or_init(
        data_dir: impl AsRef<Path>,
        fallback_name: impl Into<String>,
        local_ip: impl Into<String>,
    ) -> Self {
        let dir = data_dir.as_ref().to_path_buf();
        let mut fallback = AppSettings::default();
        fallback.device_name = fallback_name.into();
        let core = NexSendCore::load_or_init(
            &dir,
            fallback,
            DeviceFormFactor::Desktop,
            Self::host_platform(),
            local_ip,
            None,
        )
        .unwrap_or_else(|_| {
            NexSendCore::new(
                AppSettings::default(),
                DeviceFormFactor::Desktop,
                Self::host_platform(),
                "127.0.0.1",
                None,
            )
        });

        Self {
            core,
            data_dir: Some(dir),
        }
    }

    /// Starts the unified background network runtime (UDP discovery, TCP receiver, Browser Share HTTP).
    pub async fn start_runtime(&self, config: RuntimeConfig) -> CoreResult<NexSendRuntime> {
        NexSendRuntime::start(self.core.clone(), config).await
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
            .map_err(|e| e.user_message())?;

        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }
        Ok(())
    }

    /// Scans one or more dropped files/folders and transmits them over an encrypted LAN session.
    pub async fn send_paths_to_peer(
        &self,
        target_addr: SocketAddr,
        paths: &[PathBuf],
    ) -> Result<CompletedLanTransfer, String> {
        let scanned = scan_paths_for_transfer(paths, 1024 * 1024)
            .await
            .map_err(|e| e.user_message())?;
        let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();
        let transfer_id = format!("tx-{}", now_ms());
        let done = send_files_over_lan(&self.core, target_addr, transfer_id, &specs, 1024 * 1024)
            .await
            .map_err(|e| e.user_message())?;
        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }
        Ok(done)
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

    fn host_platform() -> DevicePlatform {
        if cfg!(target_os = "windows") {
            DevicePlatform::Windows
        } else {
            DevicePlatform::Linux
        }
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_desktop_shell_snapshot_qr_and_persistence() {
        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_desktop_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&temp_dir);

        let shell = DesktopShellState::load_or_init(&temp_dir, "Workstation PC", "192.168.1.40");
        shell
            .dispatch(CoreCommand::EnableEveryoneForTenMinutes)
            .unwrap();

        let (snap, qr_svg) = shell.get_snapshot_and_qr();
        assert_eq!(snap.local_profile.display_name, "Workstation PC");
        assert!(qr_svg.contains("<svg"));

        let reloaded = DesktopShellState::load_or_init(&temp_dir, "Ignored", "192.168.1.40");
        let (reloaded_snap, _) = reloaded.get_snapshot_and_qr();
        assert_eq!(
            reloaded_snap.local_profile.device_id,
            snap.local_profile.device_id
        );

        let _ = std::fs::remove_dir_all(&temp_dir);
    }
}
