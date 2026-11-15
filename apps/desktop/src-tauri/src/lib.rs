//! Tauri v2 Desktop Rust Shell (Windows, Linux & macOS)
//!
//! Links `nexsend-core` directly in-process and exposes real IPC command handlers,
//! live event forwarding, Safe Vault AEAD storage, Trash & Restore,
//! Storage Summary, native dialogs, diagnostics, system tray, and single-instance launch handoff.

pub mod tools;

use nexsend_core::boundary::{CoreEvent, HotspotCredentials, PlatformHardwareAdapter};
use nexsend_core::diagnostics::{analyze_diagnostics, DiagnosticProbeInput, DiagnosticReport};
use nexsend_core::discovery::{is_safe_local_interface, DiscoveredDevice, NetworkInterfaceInfo};
use nexsend_core::error::{CoreError, CoreResult};
use nexsend_core::folder_scanner::scan_paths_for_transfer;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::{probe_resolved_events, BeaconKind, UdpDiscoveryNode};
use nexsend_core::net_transport::{
    send_files_over_lan, send_text_over_lan, CompletedLanTransfer, OutgoingFileSpec,
};
use nexsend_core::net_web_share::generate_qr_svg;
use nexsend_core::runtime::{NexSendRuntime, RuntimeConfig};
use nexsend_core::settings::{AppSettings, SaveLocationRules};
use nexsend_core::transfer::TransferStatus;
use nexsend_core::web_share::BrowserShareStatus;
use nexsend_core::{CoreCommand, CoreStateSnapshot, NexSendCore};
use serde::Serialize;
use std::collections::{BTreeSet, HashMap};
use std::io::{BufRead, BufReader, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tauri::menu::{MenuBuilder, MenuItemBuilder};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{Emitter, Manager};
use tokio::sync::broadcast::error::RecvError;
use tools::{
    analyze_desktop_storage, list_download_entries, pick_paths_native, query_disk_space,
    DesktopFileEntry, DesktopStorageReport, DesktopTrash, DesktopVault, TrashItem, VaultItem,
    VaultStatus,
};

#[derive(Debug, Clone, Serialize)]
pub struct SnapshotWithQr {
    pub snapshot: CoreStateSnapshot,
    pub qr_svg: String,
    pub pairing_uri: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct TransferStartReceipt {
    pub transfer_id: String,
    pub total_bytes: u64,
    pub peer_name: String,
}

/// Real desktop hardware adapter reporting live OS disk space via `tools::query_disk_space`.
#[derive(Debug, Default)]
pub struct DesktopHardwareAdapter;

impl PlatformHardwareAdapter for DesktopHardwareAdapter {
    fn set_multicast_lock(&self, _enabled: bool) -> CoreResult<()> {
        Ok(())
    }

    fn set_ble_discovery(&self, _enabled: bool, _payload_bytes: &[u8]) -> CoreResult<()> {
        Ok(())
    }

    fn start_local_hotspot(&self) -> CoreResult<HotspotCredentials> {
        Err(CoreError::InvalidConfiguration {
            reason: "Wi-Fi Direct hotspot creation on desktop requires elevated OS network permissions. Use LAN discovery or Browser Share QR instead.".to_string(),
        })
    }

    fn stop_local_hotspot(&self) -> CoreResult<()> {
        Ok(())
    }

    fn query_available_storage_bytes(&self, path: &str) -> CoreResult<u64> {
        let (_total, avail) = query_disk_space(Path::new(path));
        Ok(avail)
    }
}

pub struct DesktopShellState {
    pub core: NexSendCore,
    pub data_dir: Option<PathBuf>,
    download_dir: std::sync::RwLock<PathBuf>,
    runtime: tokio::sync::Mutex<Option<NexSendRuntime>>,
    vault: Arc<Mutex<DesktopVault>>,
    trash: Arc<DesktopTrash>,
    staged_paths: Mutex<HashMap<String, PathBuf>>,
    launch_route: Mutex<Option<String>>,
    allow_close_once: AtomicBool,
}

impl DesktopShellState {
    pub fn new(device_name: impl Into<String>, local_ip: impl Into<String>) -> Self {
        let settings = AppSettings {
            device_name: device_name.into(),
            ..Default::default()
        };
        let platform = Self::host_platform();
        let hw: Arc<dyn PlatformHardwareAdapter> = Arc::new(DesktopHardwareAdapter);
        let core = NexSendCore::new(settings, DeviceFormFactor::Desktop, platform, local_ip, Some(hw));
        let fallback_dir = std::env::temp_dir().join("NexSend");
        Self {
            core,
            data_dir: None,
            download_dir: std::sync::RwLock::new(fallback_dir.join("Downloads")),
            runtime: tokio::sync::Mutex::new(None),
            vault: Arc::new(Mutex::new(DesktopVault::new(&fallback_dir))),
            trash: Arc::new(DesktopTrash::new(&fallback_dir)),
            staged_paths: Mutex::new(HashMap::new()),
            launch_route: Mutex::new(None),
            allow_close_once: AtomicBool::new(false),
        }
    }

    /// Loads persisted device identity, trusted peers, settings, and history from `data_dir`.
    pub fn load_or_init(
        data_dir: impl AsRef<Path>,
        fallback_name: impl Into<String>,
        local_ip: impl Into<String>,
    ) -> Self {
        let dir = data_dir.as_ref().to_path_buf();
        let ip_str = local_ip.into();
        let default_dl = dir.join("Downloads");
        let mut fallback = AppSettings {
            device_name: fallback_name.into(),
            ..Default::default()
        };
        fallback.save_rules.default_download_dir = default_dl.to_string_lossy().to_string();
        let hw: Arc<dyn PlatformHardwareAdapter> = Arc::new(DesktopHardwareAdapter);

        let core = NexSendCore::load_or_init(
            &dir,
            fallback,
            DeviceFormFactor::Desktop,
            Self::host_platform(),
            &ip_str,
            Some(hw.clone()),
        )
        .unwrap_or_else(|_| {
            NexSendCore::new(
                AppSettings::default(),
                DeviceFormFactor::Desktop,
                Self::host_platform(),
                &ip_str,
                Some(hw),
            )
        });

        let snap = core.state_snapshot(now_ms());
        let configured_dl = PathBuf::from(&snap.settings.save_rules.default_download_dir);
        let download_dir = if snap.settings.save_rules.default_download_dir.trim().is_empty() {
            default_dl
        } else {
            configured_dl
        };

        Self {
            core,
            data_dir: Some(dir.clone()),
            download_dir: std::sync::RwLock::new(download_dir),
            runtime: tokio::sync::Mutex::new(None),
            vault: Arc::new(Mutex::new(DesktopVault::new(&dir))),
            trash: Arc::new(DesktopTrash::new(&dir)),
            staged_paths: Mutex::new(HashMap::new()),
            launch_route: Mutex::new(None),
            allow_close_once: AtomicBool::new(false),
        }
    }

    pub fn is_busy_for_close(&self) -> bool {
        let snap = self.core.state_snapshot(now_ms());
        let has_active_transfer = snap.active_transfers.iter().any(|t| {
            matches!(
                t.status,
                TransferStatus::InProgress
                    | TransferStatus::AwaitingReceiverApproval
                    | TransferStatus::VerifyingIntegrity
                    | TransferStatus::Queued
                    | TransferStatus::Paused
            )
        });
        let has_active_web_share = snap.browser_share.status == BrowserShareStatus::Running
            && (!snap.browser_share.shared_items.is_empty()
                || !snap.browser_share.pending_uploads.is_empty());
        has_active_transfer || has_active_web_share
    }

    pub fn current_download_dir(&self) -> PathBuf {
        self.download_dir
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    /// Starts the unified background network runtime and synchronizes actual bound ports into core state.
    pub async fn start_runtime(&self, config: RuntimeConfig) -> CoreResult<()> {
        let snap_before = self.core.state_snapshot(now_ms());
        let rt = NexSendRuntime::start(self.core.clone(), config).await?;
        let actual_disc = rt.discovery_addr.port();
        let actual_xfer = rt.transfer_addr.port();
        let actual_web = rt.browser_share_addr.port();

        if actual_disc != snap_before.settings.discovery_port
            || actual_xfer != snap_before.settings.transfer_port
            || actual_web != snap_before.settings.browser_share_port
        {
            let _ = self.core.dispatch(
                CoreCommand::UpdateNetworkConfig {
                    multicast_address: snap_before.settings.multicast_address,
                    discovery_port: actual_disc,
                    transfer_port: actual_xfer,
                    browser_share_port: actual_web,
                    ignore_vpn: snap_before.settings.ignore_virtual_vpn_interfaces,
                    encryption_enabled: snap_before.settings.encryption_enabled,
                },
                now_ms(),
            );
        }

        let mut guard = self.runtime.lock().await;
        *guard = Some(rt);
        Ok(())
    }

    /// Stops any active runtime gracefully (broadcasting UDP Goodbye).
    pub async fn shutdown_runtime(&self) {
        let mut guard = self.runtime.lock().await;
        if let Some(rt) = guard.take() {
            rt.shutdown().await;
        }
    }

    pub fn get_snapshot_and_qr(&self) -> (CoreStateSnapshot, String) {
        let snap = self.core.state_snapshot(now_ms());
        let svg = generate_qr_svg(
            &snap.browser_share.qr_payload,
            &snap.browser_share.short_access_code,
        );
        (snap, svg)
    }

    pub fn snapshot_with_qr(&self) -> SnapshotWithQr {
        let (snapshot, qr_svg) = self.get_snapshot_and_qr();
        let pairing_uri = self.core.local_pairing_uri();
        SnapshotWithQr {
            snapshot,
            qr_svg,
            pairing_uri,
        }
    }

    pub fn dispatch(&self, cmd: CoreCommand) -> Result<(), String> {
        let updated_dl_dir = match &cmd {
            CoreCommand::RemoveStagedItem { file_id } => {
                self.staged_paths
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .remove(file_id);
                None
            }
            CoreCommand::ClearStagedItems => {
                self.staged_paths
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .clear();
                None
            }
            CoreCommand::UpdateSettings { settings } => {
                let trimmed = settings.save_rules.default_download_dir.trim();
                if trimmed.is_empty() {
                    None
                } else {
                    Some(PathBuf::from(trimmed))
                }
            }
            _ => None,
        };

        self.core
            .dispatch(cmd, now_ms())
            .map(|_| ())
            .map_err(|e| e.user_message())?;

        if let Some(new_dl) = updated_dl_dir {
            *self
                .download_dir
                .write()
                .unwrap_or_else(|e| e.into_inner()) = new_dl;
        }

        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }
        Ok(())
    }

    /// Resolves staged `file_id` tokens or raw filesystem paths into canonical existing `PathBuf`s.
    pub fn resolve_staged_or_disk_paths(&self, inputs: &[String]) -> Result<Vec<PathBuf>, String> {
        let map = self.staged_paths.lock().unwrap_or_else(|e| e.into_inner());
        let mut resolved = Vec::new();
        let mut seen = BTreeSet::new();

        for raw in inputs {
            let candidate = if let Some(mapped) = map.get(raw) {
                mapped.clone()
            } else {
                PathBuf::from(raw)
            };
            if candidate.exists() && seen.insert(candidate.clone()) {
                resolved.push(candidate);
            }
        }

        if resolved.is_empty() {
            return Err("No readable local files match the staged items or paths.".to_string());
        }
        Ok(resolved)
    }

    /// Resolves staged `file_id` tokens (preserving folder relative paths and cached sizes)
    /// or scans raw paths on disk when not yet staged.
    pub async fn resolve_staged_or_scan_specs(
        &self,
        inputs: &[String],
    ) -> Result<(Vec<OutgoingFileSpec>, u64), String> {
        let map = self
            .staged_paths
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        let snap = self.core.state_snapshot(now_ms());
        let manifests: HashMap<String, nexsend_core::transfer::TransferItemManifest> = snap
            .staged_send_items
            .into_iter()
            .map(|m| (m.file_id.clone(), m))
            .collect();

        let mut specs = Vec::new();
        let mut total_bytes = 0u64;
        let mut unmatched_paths = Vec::new();
        let mut seen_paths = BTreeSet::new();
        let mut seen_ids = BTreeSet::new();

        for raw in inputs {
            if let (Some(disk_path), Some(manifest)) = (map.get(raw), manifests.get(raw)) {
                if disk_path.exists() && seen_ids.insert(manifest.file_id.clone()) {
                    seen_paths.insert(disk_path.clone());
                    total_bytes = total_bytes.saturating_add(manifest.size_bytes);
                    specs.push(OutgoingFileSpec {
                        file_id: manifest.file_id.clone(),
                        relative_path: manifest.relative_path.clone(),
                        local_disk_path: disk_path.clone(),
                        mime_type: manifest.mime_type.clone(),
                        content_kind: manifest.content_kind,
                    });
                    continue;
                }
            }

            let candidate = if let Some(mapped) = map.get(raw) {
                mapped.clone()
            } else {
                PathBuf::from(raw)
            };
            if candidate.exists() && seen_paths.insert(candidate.clone()) {
                unmatched_paths.push(candidate);
            }
        }

        if !unmatched_paths.is_empty() {
            let scanned = scan_paths_for_transfer(&unmatched_paths, 256 * 1024)
                .await
                .map_err(|e| e.user_message())?;
            for (spec, manifest) in scanned {
                if seen_ids.insert(spec.file_id.clone()) {
                    total_bytes = total_bytes.saturating_add(manifest.size_bytes);
                    specs.push(spec);
                }
            }
        }

        if specs.is_empty() {
            return Err("No readable local files match the staged items or paths.".to_string());
        }
        Ok((specs, total_bytes))
    }

    /// Scans one or more files/folders and transmits them over an encrypted LAN session.
    pub async fn send_paths_to_peer(
        &self,
        target_addr: SocketAddr,
        paths: &[PathBuf],
        transfer_id: String,
    ) -> Result<CompletedLanTransfer, String> {
        let scanned = scan_paths_for_transfer(paths, 256 * 1024)
            .await
            .map_err(|e| e.user_message())?;
        let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();
        let done = send_files_over_lan(&self.core, target_addr, transfer_id, &specs, 0)
            .await
            .map_err(|e| e.user_message())?;
        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }
        Ok(done)
    }

    pub fn firewall_remediation_command(executable_path: &str) -> String {
        if cfg!(target_os = "windows") {
            format!(
                "netsh advfirewall firewall add rule name=\"NexSend Local Sharing\" dir=in action=allow program=\"{executable_path}\" enable=yes profile=private"
            )
        } else if cfg!(target_os = "macos") {
            format!(
                "sudo /usr/libexec/ApplicationFirewall/socketfilterfw --add \"{executable_path}\" && sudo /usr/libexec/ApplicationFirewall/socketfilterfw --unblockapp \"{executable_path}\""
            )
        } else {
            "sudo ufw allow 53318:53320/tcp && sudo ufw allow 53318:53320/udp".to_string()
        }
    }

    fn host_platform() -> DevicePlatform {
        if cfg!(target_os = "windows") {
            DevicePlatform::Windows
        } else if cfg!(target_os = "macos") {
            DevicePlatform::MacOs
        } else {
            DevicePlatform::Linux
        }
    }
}

/// Enumerates detected local IPv4 network interfaces with VPN/tunnel metadata.
pub fn detect_network_interfaces() -> Vec<NetworkInterfaceInfo> {
    let mut interfaces = Vec::new();
    let mut seen_ips = BTreeSet::new();

    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        if let Ok(out) = std::process::Command::new("ipconfig")
            .creation_flags(CREATE_NO_WINDOW)
            .output()
        {
            let txt = String::from_utf8_lossy(&out.stdout);
            let mut adapter_name = String::new();
            for line in txt.lines() {
                if !line.starts_with(' ') && !line.trim().is_empty() && line.ends_with(':') {
                    adapter_name = line.trim().trim_end_matches(':').to_string();
                    continue;
                }
                if !line.contains("IPv4") {
                    continue;
                }
                if let Some((_, rhs)) = line.split_once(':') {
                    let ip_str = rhs.trim().trim_end_matches("(Preferred)").trim();
                    if let Ok(ip) = ip_str.parse::<Ipv4Addr>() {
                        if !ip.is_link_local() && seen_ips.insert(ip_str.to_string()) {
                            let info = NetworkInterfaceInfo {
                                name: adapter_name.clone(),
                                ip_address: ip_str.to_string(),
                                is_loopback: ip.is_loopback(),
                                is_up: true,
                                is_vpn_or_tunnel: false,
                            };
                            interfaces.push(NetworkInterfaceInfo {
                                is_vpn_or_tunnel: !ip.is_loopback() && !is_safe_local_interface(&info),
                                ..info
                            });
                        }
                    }
                }
            }
        }
    }

    #[cfg(target_os = "macos")]
    {
        if let Ok(out) = std::process::Command::new("ifconfig").output() {
            let txt = String::from_utf8_lossy(&out.stdout);
            let mut iface_name = String::new();
            let mut iface_up = true;
            for line in txt.lines() {
                if !line.starts_with('\t') && !line.starts_with(' ') {
                    if let Some((name, rest)) = line.split_once(':') {
                        iface_name = name.trim().to_string();
                        iface_up = rest.contains("<UP") || rest.contains(",UP,");
                    }
                    continue;
                }
                let trimmed = line.trim();
                if let Some(rest) = trimmed.strip_prefix("inet ") {
                    let ip_str = rest.split_whitespace().next().unwrap_or("");
                    if let Ok(ip) = ip_str.parse::<Ipv4Addr>() {
                        if !ip.is_link_local() && seen_ips.insert(ip_str.to_string()) {
                            let info = NetworkInterfaceInfo {
                                name: iface_name.clone(),
                                ip_address: ip_str.to_string(),
                                is_loopback: ip.is_loopback(),
                                is_up: iface_up,
                                is_vpn_or_tunnel: false,
                            };
                            interfaces.push(NetworkInterfaceInfo {
                                is_vpn_or_tunnel: !ip.is_loopback() && !is_safe_local_interface(&info),
                                ..info
                            });
                        }
                    }
                }
            }
        }
    }

    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    {
        if let Ok(out) = std::process::Command::new("ip")
            .args(["-4", "-o", "addr", "show", "up"])
            .output()
        {
            let txt = String::from_utf8_lossy(&out.stdout);
            for line in txt.lines() {
                let cols: Vec<&str> = line.split_whitespace().collect();
                if cols.len() >= 4 {
                    let if_name = cols[1];
                    let ip_str = cols[3].split('/').next().unwrap_or("");
                    if let Ok(ip) = ip_str.parse::<Ipv4Addr>() {
                        if !ip.is_link_local() && seen_ips.insert(ip_str.to_string()) {
                            let info = NetworkInterfaceInfo {
                                name: if_name.to_string(),
                                ip_address: ip_str.to_string(),
                                is_loopback: ip.is_loopback(),
                                is_up: true,
                                is_vpn_or_tunnel: false,
                            };
                            interfaces.push(NetworkInterfaceInfo {
                                is_vpn_or_tunnel: !ip.is_loopback() && !is_safe_local_interface(&info),
                                ..info
                            });
                        }
                    }
                }
            }
        }
    }

    interfaces
}

/// Enumerates non-loopback local LAN IPv4 addresses without requiring internet connectivity.
pub fn detect_local_ips() -> Vec<String> {
    let mut found = Vec::new();
    let mut seen = BTreeSet::new();

    for iface in detect_network_interfaces() {
        if iface.is_up && is_safe_local_interface(&iface) && seen.insert(iface.ip_address.clone()) {
            found.push(iface.ip_address);
        }
    }

    // UDP outbound socket fallback (prefers RFC1918 offline LAN routes before internet fallback)
    for target in ["192.168.1.1:80", "10.0.0.1:80", "172.16.0.1:80", "8.8.8.8:80"] {
        if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
            if sock.connect(target).is_ok() {
                if let Ok(local) = sock.local_addr() {
                    let ip = local.ip().to_string();
                    if !ip.starts_with("127.") && !ip.contains(':') && seen.insert(ip.clone()) {
                        found.push(ip);
                    }
                }
            }
        }
    }

    if found.is_empty() {
        found.push("127.0.0.1".to_string());
    }
    found
}

pub fn detect_local_ipv4() -> String {
    detect_local_ips()
        .into_iter()
        .next()
        .unwrap_or_else(|| "127.0.0.1".to_string())
}

fn default_data_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        std::env::var("LOCALAPPDATA")
            .map(PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir())
            .join("NexSend")
    }
    #[cfg(not(target_os = "windows"))]
    {
        if let Ok(xdg) = std::env::var("XDG_DATA_HOME") {
            return PathBuf::from(xdg).join("nexsend");
        }
        std::env::var("HOME")
            .map(|h| PathBuf::from(h).join(".local").join("share").join("nexsend"))
            .unwrap_or_else(|_| std::env::temp_dir().join("NexSend"))
    }
}

#[tauri::command]
fn cmd_get_snapshot(state: tauri::State<'_, Arc<DesktopShellState>>) -> SnapshotWithQr {
    state.snapshot_with_qr()
}

#[tauri::command]
async fn cmd_dispatch(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    command: CoreCommand,
) -> Result<SnapshotWithQr, String> {
    if let CoreCommand::ConnectByManualCode { ref code } = command {
        let udp_node = {
            let rt_guard = state.runtime.lock().await;
            rt_guard.as_ref().map(|rt| rt.udp_node())
        };
        let events = UdpDiscoveryNode::connect_by_manual_code_with_probe(
            &state.core,
            udp_node.as_deref(),
            code,
            now_ms,
        )
        .await
        .map_err(|e| e.user_message())?;
        if let Some(ref node) = udp_node {
            probe_resolved_events(node, &state.core, &events).await;
        }
        if let Some(dir) = &state.data_dir {
            let _ = state.core.save_to_dir(dir);
        }
        return Ok(state.snapshot_with_qr());
    }

    let is_add_manual = matches!(command, CoreCommand::AddManualPeer { .. });
    state.dispatch(command)?;
    if is_add_manual {
        let udp_node = {
            let rt_guard = state.runtime.lock().await;
            rt_guard.as_ref().map(|rt| rt.udp_node())
        };
        if let Some(node) = udp_node {
            node.probe_local_subnets_for_core(&state.core).await;
        }
    }
    Ok(state.snapshot_with_qr())
}

#[tauri::command]
async fn cmd_scan_network(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    subnet_prefix: Option<String>,
) -> Result<bool, String> {
    let snap = state.core.state_snapshot(now_ms());
    let disc_port = snap.settings.discovery_port;

    let udp_node = {
        let rt_guard = state.runtime.lock().await;
        rt_guard.as_ref().map(|rt| rt.udp_node())
    };
    let Some(node) = udp_node else {
        return Ok(false);
    };

    if let Some(prefix_str) = subnet_prefix {
        let mcast_ip: [u8; 4] = snap
            .settings
            .multicast_address
            .parse::<Ipv4Addr>()
            .map(|ip| ip.octets())
            .unwrap_or([224, 0, 0, 167]);
        let identity = state.core.local_identity();
        let tx_port = snap.settings.transfer_port;
        let room = state.core.active_room_code();
        let short_code = Some(state.core.local_short_access_code());
        let _ = node
            .send_beacon_with_identity_and_code(
                BeaconKind::Probe,
                SocketAddr::from(([255, 255, 255, 255], disc_port)),
                &identity,
                tx_port,
                room.clone(),
                short_code.clone(),
            )
            .await;
        let _ = node
            .send_beacon_with_identity_and_code(
                BeaconKind::Probe,
                SocketAddr::from((mcast_ip, disc_port)),
                &identity,
                tx_port,
                room.clone(),
                short_code.clone(),
            )
            .await;
        let octets: Vec<u8> = prefix_str
            .trim_end_matches('.')
            .split('.')
            .filter_map(|p| p.parse::<u8>().ok())
            .collect();
        if octets.len() == 3 {
            node.scan_subnet_with_identity_and_code(
                &identity,
                tx_port,
                [octets[0], octets[1], octets[2]],
                disc_port,
                room,
                short_code,
            )
            .await;
        }
    } else {
        node.probe_local_subnets_for_core(&state.core).await;
    }
    Ok(true)
}

#[tauri::command]
async fn cmd_pick_paths(pick_folder: bool) -> Result<Vec<String>, String> {
    tokio::task::spawn_blocking(move || pick_paths_native(pick_folder))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_stage_paths(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    paths: Vec<String>,
    share_to_web: Option<bool>,
) -> Result<SnapshotWithQr, String> {
    let pb: Vec<PathBuf> = paths.into_iter().map(PathBuf::from).collect();
    let scanned = scan_paths_for_transfer(&pb, 256 * 1024)
        .await
        .map_err(|e| e.user_message())?;

    let expose_to_web = share_to_web.unwrap_or(false);
    let now = now_ms();
    {
        let mut map = state
            .staged_paths
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        for (spec, manifest) in scanned {
            map.insert(manifest.file_id.clone(), spec.local_disk_path.clone());
            state
                .core
                .dispatch(CoreCommand::StageSendItem { item: manifest.clone() }, now)
                .map_err(|e| e.user_message())?;
            if expose_to_web {
                let _ = state.core.dispatch(
                    CoreCommand::AddBrowserSharedItem {
                        item: nexsend_core::web_share::BrowserSharedItem {
                            item_id: manifest.file_id,
                            display_name: manifest.relative_path,
                            local_path: spec.local_disk_path.to_string_lossy().to_string(),
                            size_bytes: manifest.size_bytes,
                            mime_type: spec.mime_type,
                            is_folder: false,
                        },
                    },
                    now,
                );
            }
        }
    }
    if let Some(dir) = &state.data_dir {
        let _ = state.core.save_to_dir(dir);
    }

    Ok(state.snapshot_with_qr())
}

#[tauri::command]
async fn cmd_share_staged_to_web(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<SnapshotWithQr, String> {
    let snap = state.core.state_snapshot(now_ms());
    let map = state
        .staged_paths
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clone();
    let now = now_ms();

    for item in snap.staged_send_items {
        let disk_path = map
            .get(&item.file_id)
            .cloned()
            .unwrap_or_else(|| PathBuf::from(&item.file_id));
        if !disk_path.exists() {
            continue;
        }
        let _ = state.core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: nexsend_core::web_share::BrowserSharedItem {
                    item_id: item.file_id,
                    display_name: item.relative_path,
                    local_path: disk_path.to_string_lossy().to_string(),
                    size_bytes: item.size_bytes,
                    mime_type: item.mime_type,
                    is_folder: false,
                },
            },
            now,
        );
    }
    if let Some(dir) = &state.data_dir {
        let _ = state.core.save_to_dir(dir);
    }

    Ok(state.snapshot_with_qr())
}

#[tauri::command]
async fn cmd_send_files(
    app: tauri::AppHandle,
    state: tauri::State<'_, Arc<DesktopShellState>>,
    target_device_id: String,
    paths: Vec<String>,
) -> Result<TransferStartReceipt, String> {
    let (peer, addr) = resolve_peer_socket_addr(&state.core, &target_device_id)?;
    let (specs, total_bytes) = state.resolve_staged_or_scan_specs(&paths).await?;
    let transfer_id = state.core.next_transfer_id("tx", now_ms());

    let shell = state.inner().clone();
    let tid = transfer_id.clone();
    let peer_name = peer.profile.display_name.clone();
    tokio::spawn(async move {
        if let Err(err) = send_files_over_lan(&shell.core, addr, tid.clone(), &specs, 0).await {
            let already_recorded = shell
                .core
                .state_snapshot(now_ms())
                .active_transfers
                .iter()
                .any(|t| t.transfer_id == tid);
            if !already_recorded {
                let _ = app.emit(
                    "nexsend-event",
                    &CoreEvent::TransferFailed {
                        transfer_id: tid,
                        user_message: err.user_message(),
                    },
                );
            }
        } else if let Some(dir) = &shell.data_dir {
            let _ = shell.core.save_to_dir(dir);
        }
    });

    Ok(TransferStartReceipt {
        transfer_id,
        total_bytes,
        peer_name,
    })
}

#[tauri::command]
async fn cmd_send_text(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    target_device_id: String,
    text: String,
) -> Result<TransferStartReceipt, String> {
    let (_, addr) = resolve_peer_socket_addr(&state.core, &target_device_id)?;
    let tx_id = state.core.next_transfer_id("tx-txt", now_ms());
    let done = send_text_over_lan(&state.core, addr, tx_id, &text)
        .await
        .map_err(|e| e.user_message())?;
    Ok(TransferStartReceipt {
        transfer_id: done.transfer_id,
        total_bytes: done.total_bytes,
        peer_name: done.peer_profile.display_name,
    })
}

#[tauri::command]
async fn cmd_list_downloads(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<Vec<DesktopFileEntry>, String> {
    let dl = state.current_download_dir();
    tokio::task::spawn_blocking(move || list_download_entries(&dl))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_storage_report(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<DesktopStorageReport, String> {
    let dl = state.current_download_dir();
    tokio::task::spawn_blocking(move || analyze_desktop_storage(&dl))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_vault_status(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<VaultStatus, String> {
    let vault = state.vault.clone();
    tokio::task::spawn_blocking(move || vault.lock().unwrap_or_else(|e| e.into_inner()).status())
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_vault_list(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<Vec<VaultItem>, String> {
    let vault = state.vault.clone();
    tokio::task::spawn_blocking(move || {
        vault
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .list_items()
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_vault_unlock(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    pin: String,
) -> Result<Vec<VaultItem>, String> {
    let vault = state.vault.clone();
    tokio::task::spawn_blocking(move || {
        vault
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .setup_or_unlock(&pin)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn cmd_vault_lock_vault(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<VaultStatus, String> {
    let vault = state.vault.clone();
    tokio::task::spawn_blocking(move || {
        let mut guard = vault.lock().unwrap_or_else(|e| e.into_inner());
        guard.lock_vault();
        guard.status()
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_vault_lock(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    path: String,
) -> Result<Vec<VaultItem>, String> {
    let vault = state.vault.clone();
    tokio::task::spawn_blocking(move || {
        vault
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .lock_file(Path::new(&path))
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn cmd_vault_restore(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    id: String,
) -> Result<Vec<VaultItem>, String> {
    let vault = state.vault.clone();
    let dl = state.current_download_dir();
    tokio::task::spawn_blocking(move || {
        vault
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .restore_item(&id, &dl)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn cmd_trash_list(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<Vec<TrashItem>, String> {
    let trash = state.trash.clone();
    tokio::task::spawn_blocking(move || trash.list())
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_trash_move(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    path: String,
) -> Result<Vec<TrashItem>, String> {
    let trash = state.trash.clone();
    tokio::task::spawn_blocking(move || trash.move_to_trash(Path::new(&path)))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn cmd_trash_restore(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    id: String,
) -> Result<Vec<TrashItem>, String> {
    let trash = state.trash.clone();
    let dl = state.current_download_dir();
    tokio::task::spawn_blocking(move || trash.restore(&id, &dl))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn cmd_trash_empty(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<Vec<TrashItem>, String> {
    let trash = state.trash.clone();
    tokio::task::spawn_blocking(move || trash.empty())
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
fn cmd_firewall_command() -> String {
    let exe = std::env::current_exe()
        .map(|p| p.display().to_string())
        .unwrap_or_else(|_| "nexsend-desktop".to_string());
    DesktopShellState::firewall_remediation_command(&exe)
}

#[tauri::command]
fn cmd_open_downloads(state: tauri::State<'_, Arc<DesktopShellState>>) -> Result<(), String> {
    let dl = state.current_download_dir();
    let _ = std::fs::create_dir_all(&dl);
    open_path_in_os_shell(&dl)
}

fn verify_allowed_desktop_file_target(
    state: &DesktopShellState,
    path: &str,
) -> Result<PathBuf, String> {
    let target = PathBuf::from(path);
    let meta = std::fs::symlink_metadata(&target)
        .map_err(|_| "File could not be found on disk.".to_string())?;
    if meta.file_type().is_symlink() || meta.is_dir() {
        return Err("Only regular files can be opened here.".to_string());
    }
    let dl = state.current_download_dir();
    let dl_canon = std::fs::canonicalize(&dl).ok();
    let target_canon = std::fs::canonicalize(&target)
        .map_err(|_| "File could not be accessed on disk.".to_string())?;
    let in_downloads = dl_canon
        .map(|base| target_canon.starts_with(&base))
        .unwrap_or(false);
    let in_history = state
        .core
        .state_snapshot(now_ms())
        .history
        .iter()
        .any(|h| {
            h.saved_paths.iter().any(|p| {
                let pp = Path::new(p);
                pp == target
                    || std::fs::canonicalize(pp)
                        .map(|canon| canon == target_canon)
                        .unwrap_or(false)
            })
        });
    if !in_downloads && !in_history {
        return Err("Only files inside the NexSend downloads folder or transfer history can be opened.".to_string());
    }
    Ok(target_canon)
}

#[tauri::command]
fn cmd_open_file(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    path: String,
) -> Result<(), String> {
    let target_canon = verify_allowed_desktop_file_target(&state, &path)?;
    open_path_in_os_shell(&target_canon)
}

#[tauri::command]
fn cmd_reveal_in_folder(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    path: String,
) -> Result<(), String> {
    let target_canon = verify_allowed_desktop_file_target(&state, &path)?;
    reveal_path_in_os_shell(&target_canon)
}

fn reveal_path_in_os_shell(path: &Path) -> Result<(), String> {
    #[cfg(target_os = "windows")]
    {
        // Strip Windows verbatim prefix `\\?\` when passing to Explorer `/select,`.
        let raw = path.to_string_lossy();
        let clean = raw.strip_prefix(r"\\?\").unwrap_or(&raw);
        std::process::Command::new("explorer")
            .arg(format!("/select,{clean}"))
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open")
            .arg("-R")
            .arg(path)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    {
        let dir = path.parent().unwrap_or(path);
        std::process::Command::new("xdg-open")
            .arg(dir)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    Ok(())
}

fn open_path_in_os_shell(path: &Path) -> Result<(), String> {
    #[cfg(target_os = "windows")]
    {
        std::process::Command::new("explorer")
            .arg(path)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open")
            .arg(path)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    {
        std::process::Command::new("xdg-open")
            .arg(path)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[tauri::command]
async fn cmd_pick_download_folder(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<Option<SnapshotWithQr>, String> {
    let picked = tokio::task::spawn_blocking(|| pick_paths_native(true))
        .await
        .map_err(|e| e.to_string())?;
    let Some(folder) = picked.into_iter().next() else {
        return Ok(None);
    };
    let folder_path = PathBuf::from(&folder);
    std::fs::create_dir_all(&folder_path)
        .map_err(|e| format!("Could not prepare selected download folder: {e}"))?;
    let mut settings = state.core.state_snapshot(now_ms()).settings;
    settings.save_rules.default_download_dir = folder;
    state.dispatch(CoreCommand::UpdateSettings { settings })?;
    Ok(Some(state.snapshot_with_qr()))
}

#[tauri::command]
fn cmd_update_save_rules(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    save_rules: SaveLocationRules,
) -> Result<SnapshotWithQr, String> {
    let mut settings = state.core.state_snapshot(now_ms()).settings;
    let effective_dir = if save_rules.default_download_dir.trim().is_empty() {
        settings.save_rules.default_download_dir.clone()
    } else {
        save_rules.default_download_dir
    };
    settings.save_rules = SaveLocationRules {
        default_download_dir: effective_dir,
        ..save_rules
    };
    state.dispatch(CoreCommand::UpdateSettings { settings })?;
    Ok(state.snapshot_with_qr())
}

#[tauri::command]
async fn cmd_run_diagnostics(
    app: tauri::AppHandle,
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<DiagnosticReport, String> {
    let snap = state.core.state_snapshot(now_ms());
    let transfer_port = snap.settings.transfer_port;
    let discovery_port = snap.settings.discovery_port;
    let core = state.core.clone();
    let (probe, report) = tokio::task::spawn_blocking(move || {
        let interfaces = detect_network_interfaces();
        let tcp_listener_reachable = TcpStream::connect_timeout(
            &SocketAddr::from(([127, 0, 0, 1], transfer_port)),
            Duration::from_millis(300),
        )
        .is_ok();
        let udp_broadcast_receiving = UdpSocket::bind("0.0.0.0:0")
            .and_then(|sock| sock.send_to(b"NEXSEND_DIAG", SocketAddr::from(([127, 0, 0, 1], discovery_port))))
            .is_ok();
        let multicast_receiving = interfaces.iter().any(|i| i.is_up && is_safe_local_interface(i))
            && udp_broadcast_receiving;
        let firewall_rule_installed = check_os_firewall_rule_installed(discovery_port, transfer_port);
        let probe = DiagnosticProbeInput {
            platform: DesktopShellState::host_platform(),
            interfaces,
            multicast_receiving,
            udp_broadcast_receiving,
            tcp_listener_reachable,
            android_multicast_lock_held: true,
            firewall_rule_installed,
        };
        let report = analyze_diagnostics(&probe);
        (probe, report)
    })
    .await
    .map_err(|e| e.to_string())?;

    if let Ok(events) = core.dispatch(CoreCommand::RunDiagnostics { probe }, now_ms()) {
        for ev in events {
            let _ = app.emit("nexsend-event", &ev);
        }
    }
    Ok(report)
}

fn check_os_firewall_rule_installed(discovery_port: u16, transfer_port: u16) -> bool {
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let _ = (discovery_port, transfer_port);
        if let Ok(out) = std::process::Command::new("netsh")
            .args([
                "advfirewall",
                "firewall",
                "show",
                "rule",
                "name=NexSend Local Sharing",
            ])
            .creation_flags(CREATE_NO_WINDOW)
            .output()
        {
            if out.status.success() {
                return true;
            }
        }
        false
    }
    #[cfg(target_os = "macos")]
    {
        let _ = (discovery_port, transfer_port);
        if let Ok(exe) = std::env::current_exe() {
            if let Ok(out) = std::process::Command::new("/usr/libexec/ApplicationFirewall/socketfilterfw")
                .args(["--getglobalstate"])
                .output()
            {
                let txt = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
                if txt.contains("disabled") {
                    return true;
                }
            }
            if let Ok(out) = std::process::Command::new("/usr/libexec/ApplicationFirewall/socketfilterfw")
                .args(["--listapps"])
                .output()
            {
                let txt = String::from_utf8_lossy(&out.stdout);
                return txt.contains(&exe.to_string_lossy().to_string());
            }
        }
        return true;
    }
    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    {
        if let Ok(out) = std::process::Command::new("ufw").arg("status").output() {
            if out.status.success() {
                let txt = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
                if txt.contains("inactive") {
                    return true;
                }
                return txt.contains(&discovery_port.to_string())
                    && txt.contains(&transfer_port.to_string());
            }
        }
        true
    }
}

#[tauri::command]
fn cmd_consume_launch_route(state: tauri::State<'_, Arc<DesktopShellState>>) -> Option<String> {
    state
        .launch_route
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .take()
}

#[tauri::command]
fn cmd_hide_to_tray(window: tauri::Window) -> Result<(), String> {
    window.hide().map_err(|e| e.to_string())
}

#[tauri::command]
fn cmd_quit_app(app: tauri::AppHandle, state: tauri::State<'_, Arc<DesktopShellState>>) {
    state.allow_close_once.store(true, Ordering::SeqCst);
    app.exit(0);
}

fn resolve_peer_socket_addr(
    core: &NexSendCore,
    device_id: &str,
) -> Result<(DiscoveredDevice, SocketAddr), String> {
    let snap = core.state_snapshot(now_ms());
    let peer = snap
        .nearby_devices
        .into_iter()
        .find(|d| d.profile.device_id == device_id)
        .ok_or_else(|| format!("Device '{device_id}' is not currently reachable."))?;
    let ep = peer
        .endpoints
        .first()
        .ok_or_else(|| "No network endpoint advertised for selected peer.".to_string())?;
    let addr = ep
        .address
        .parse::<SocketAddr>()
        .map_err(|e| format!("Invalid peer endpoint '{}': {e}", ep.address))?;
    Ok((peer, addr))
}

fn extract_launch_send_paths<I>(args: I) -> Vec<PathBuf>
where
    I: IntoIterator<Item = String>,
{
    let mut collect_all = false;
    let mut paths = Vec::new();
    for arg in args {
        if arg == "--send" {
            collect_all = true;
            continue;
        }
        if arg.starts_with("--") {
            continue;
        }
        let pb = PathBuf::from(&arg);
        if collect_all || pb.exists() {
            paths.push(pb);
        }
    }
    paths
}

/// Launches the Tauri v2 desktop window with live background daemon and IPC handlers.
fn ipc_lock_path(data_dir: &Path) -> PathBuf {
    data_dir.join("nexsend-ipc.lock")
}

fn try_forward_to_running_instance(data_dir: &Path, paths: &[PathBuf]) -> bool {
    let lock_file = ipc_lock_path(data_dir);
    let Ok(contents) = std::fs::read_to_string(&lock_file) else {
        return false;
    };
    let mut parts = contents.trim().splitn(2, ':');
    let Ok(port) = parts.next().unwrap_or("").parse::<u16>() else {
        return false;
    };
    let token = parts.next().unwrap_or("").trim();
    if token.is_empty() {
        return false;
    }

    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_millis(300)) else {
        return false;
    };
    let _ = stream.set_read_timeout(Some(Duration::from_millis(1200)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(1200)));

    let mut payload = format!("{token}\n");
    if paths.is_empty() {
        payload.push_str("FOCUS\n");
    } else {
        payload.push_str("SEND\n");
        for p in paths {
            let line = p.to_string_lossy().replace(['\r', '\n'], "");
            payload.push_str(&line);
            payload.push('\n');
        }
    }
    if stream.write_all(payload.as_bytes()).is_err() || stream.flush().is_err() {
        return false;
    }
    let _ = stream.shutdown(std::net::Shutdown::Write);
    let mut reader = BufReader::new(stream);
    let mut reply = String::new();
    reader.read_line(&mut reply).is_ok() && reply.trim() == "OK"
}

fn spawn_single_instance_listener(
    app: tauri::AppHandle,
    shell: Arc<DesktopShellState>,
    data_dir: PathBuf,
) -> Option<PathBuf> {
    let _ = std::fs::create_dir_all(&data_dir);
    let listener = TcpListener::bind("127.0.0.1:0").ok()?;
    let port = listener.local_addr().ok()?.port();
    let token = format!("{:016x}{:016x}", rand::random::<u64>(), rand::random::<u64>());
    let lock_file = ipc_lock_path(&data_dir);
    if std::fs::write(&lock_file, format!("{port}:{token}")).is_err() {
        return None;
    }

    std::thread::spawn(move || {
        for incoming in listener.incoming() {
            let Ok(mut stream) = incoming else {
                break;
            };
            let _ = stream.set_read_timeout(Some(Duration::from_millis(1000)));
            let mut reader = BufReader::new(stream.try_clone().unwrap_or_else(|_| stream.try_clone().expect("clone")));
            let mut header_tok = String::new();
            if reader.read_line(&mut header_tok).is_err() || header_tok.trim() != token {
                continue;
            }
            let mut cmd_line = String::new();
            if reader.read_line(&mut cmd_line).is_err() {
                continue;
            }
            let cmd = cmd_line.trim();
            let mut paths = Vec::new();
            if cmd == "SEND" {
                let mut line = String::new();
                while reader.read_line(&mut line).unwrap_or(0) > 0 {
                    let trimmed = line.trim();
                    if !trimmed.is_empty() {
                        paths.push(PathBuf::from(trimmed));
                    }
                    line.clear();
                }
            }
            let _ = stream.write_all(b"OK\n");

            if let Some(win) = app.get_webview_window("main") {
                let _ = win.show();
                let _ = win.unminimize();
                let _ = win.set_focus();
            }

            if !paths.is_empty() {
                let app_clone = app.clone();
                let shell_clone = shell.clone();
                tauri::async_runtime::spawn(async move {
                    if let Ok(scanned) = scan_paths_for_transfer(&paths, 256 * 1024).await {
                        let now = now_ms();
                        let mut staged_events = Vec::new();
                        {
                            let mut map = shell_clone
                                .staged_paths
                                .lock()
                                .unwrap_or_else(|e| e.into_inner());
                            for (spec, manifest) in scanned {
                                map.insert(manifest.file_id.clone(), spec.local_disk_path.clone());
                                if let Ok(evs) = shell_clone
                                    .core
                                    .dispatch(CoreCommand::StageSendItem { item: manifest }, now)
                                {
                                    staged_events.extend(evs);
                                }
                            }
                        }
                        for ev in staged_events {
                            let _ = app_clone.emit("nexsend-event", &ev);
                        }
                    }
                    let path_strings: Vec<String> =
                        paths.iter().map(|p| p.to_string_lossy().to_string()).collect();
                    let _ = app_clone.emit("nexsend-launch-send", &path_strings);
                });
            }
        }
    });

    Some(lock_file)
}

pub fn run() {
    let _ = tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("info")),
        )
        .with_target(false)
        .try_init();

    let launch_send_paths = extract_launch_send_paths(std::env::args().skip(1));
    let data_dir = default_data_dir();

    if try_forward_to_running_instance(&data_dir, &launch_send_paths) {
        return;
    }

    let local_ip = detect_local_ipv4();
    let fallback_name = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "NexSend Desktop".to_string());
    let shell = Arc::new(DesktopShellState::load_or_init(&data_dir, &fallback_name, &local_ip));
    if !launch_send_paths.is_empty() {
        *shell.launch_route.lock().unwrap_or_else(|e| e.into_inner()) = Some("transfer".to_string());
    }

    let shell_setup = shell.clone();
    let shell_exit = shell.clone();
    let ipc_data_dir = data_dir.clone();
    let lock_path_holder: Arc<Mutex<Option<PathBuf>>> = Arc::new(Mutex::new(None));
    let lock_holder_setup = lock_path_holder.clone();

    let app = tauri::Builder::default()
        .manage(shell.clone())
        .setup(move |app| {
            let handle = app.handle().clone();
            let shell_bg = shell_setup.clone();
            let dl_dir = shell_bg.current_download_dir();
            let initial_paths = launch_send_paths.clone();

            if let Some(lock_file) =
                spawn_single_instance_listener(handle.clone(), shell_setup.clone(), ipc_data_dir)
            {
                *lock_holder_setup.lock().unwrap_or_else(|e| e.into_inner()) = Some(lock_file);
            }

            if let (Ok(show_item), Ok(quit_item)) = (
                MenuItemBuilder::with_id("tray-show", "Show NexSend").build(app),
                MenuItemBuilder::with_id("tray-quit", "Quit NexSend").build(app),
            ) {
                if let Ok(tray_menu) = MenuBuilder::new(app)
                    .item(&show_item)
                    .separator()
                    .item(&quit_item)
                    .build()
                {
                    let mut tray_builder = TrayIconBuilder::with_id("nexsend-tray")
                        .tooltip("NexSend — Encrypted Local Sharing")
                        .menu(&tray_menu)
                        .show_menu_on_left_click(false)
                        .on_menu_event(|app_handle, event| {
                            if event.id() == "tray-show" {
                                if let Some(win) = app_handle.get_webview_window("main") {
                                    let _ = win.show();
                                    let _ = win.unminimize();
                                    let _ = win.set_focus();
                                }
                            } else if event.id() == "tray-quit" {
                                let st = app_handle.state::<Arc<DesktopShellState>>();
                                st.allow_close_once.store(true, Ordering::SeqCst);
                                app_handle.exit(0);
                            }
                        })
                        .on_tray_icon_event(|tray, event| {
                            if let TrayIconEvent::Click {
                                button: MouseButton::Left,
                                button_state: MouseButtonState::Up,
                                ..
                            } = event
                            {
                                if let Some(win) = tray.app_handle().get_webview_window("main") {
                                    let _ = win.show();
                                    let _ = win.unminimize();
                                    let _ = win.set_focus();
                                }
                            }
                        });
                    if let Some(icon) = app.default_window_icon().cloned() {
                        tray_builder = tray_builder.icon(icon);
                    }
                    let _ = tray_builder.build(app);
                }
            }

            tauri::async_runtime::spawn(async move {
                if !initial_paths.is_empty() {
                    if let Ok(scanned) = scan_paths_for_transfer(&initial_paths, 256 * 1024).await {
                        let now = now_ms();
                        let mut staged_events = Vec::new();
                        {
                            let mut map = shell_bg
                                .staged_paths
                                .lock()
                                .unwrap_or_else(|e| e.into_inner());
                            for (spec, manifest) in scanned {
                                map.insert(manifest.file_id.clone(), spec.local_disk_path.clone());
                                if let Ok(evs) = shell_bg
                                    .core
                                    .dispatch(CoreCommand::StageSendItem { item: manifest }, now)
                                {
                                    staged_events.extend(evs);
                                }
                            }
                        }
                        for ev in staged_events {
                            let _ = handle.emit("nexsend-event", &ev);
                        }
                    }
                }
                let snap = shell_bg.core.state_snapshot(now_ms());
                let cfg = RuntimeConfig {
                    discovery_bind_addr: SocketAddr::from((
                        [0, 0, 0, 0],
                        snap.settings.discovery_port,
                    )),
                    transfer_bind_addr: SocketAddr::from((
                        [0, 0, 0, 0],
                        snap.settings.transfer_port,
                    )),
                    browser_share_bind_addr: SocketAddr::from((
                        [0, 0, 0, 0],
                        snap.settings.browser_share_port,
                    )),
                    download_dir: dl_dir,
                    heartbeat_interval: std::time::Duration::from_secs(2),
                };
                if shell_bg.start_runtime(cfg).await.is_err() {
                    let fallback = RuntimeConfig {
                        discovery_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        transfer_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        browser_share_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        download_dir: shell_bg.current_download_dir(),
                        heartbeat_interval: std::time::Duration::from_secs(2),
                    };
                    if let Err(err) = shell_bg.start_runtime(fallback).await {
                        let _ = handle.emit(
                            "nexsend-event",
                            &CoreEvent::ErrorBanner {
                                user_message: format!(
                                    "Network listeners failed to start: {}",
                                    err.user_message()
                                ),
                            },
                        );
                    }
                }

                let mut rx = shell_bg.core.subscribe_events();
                loop {
                    match rx.recv().await {
                        Ok(ev) => {
                            if matches!(
                                ev,
                                CoreEvent::IncomingTransferRequest { .. }
                                    | CoreEvent::SasPairingVerificationRequired { .. }
                                    | CoreEvent::BrowserUploadApprovalRequested { .. }
                                    | CoreEvent::IncomingTextReceived { .. }
                            ) {
                                if let Some(win) = handle.get_webview_window("main") {
                                    let _ = win.show();
                                    let _ = win.unminimize();
                                    let _ = win.set_focus();
                                    let _ = win.request_user_attention(Some(
                                        tauri::UserAttentionType::Informational,
                                    ));
                                }
                            }
                            let _ = handle.emit("nexsend-event", &ev);
                        }
                        Err(RecvError::Lagged(_)) => continue,
                        Err(RecvError::Closed) => break,
                    }
                }
            });
            Ok(())
        })
        .on_window_event(move |window, event| {
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                let s = window.state::<Arc<DesktopShellState>>().inner().clone();
                if !s.allow_close_once.swap(false, Ordering::SeqCst) && s.is_busy_for_close() {
                    api.prevent_close();
                    let _ = window.emit("nexsend-close-requested", ());
                    return;
                }
                tauri::async_runtime::block_on(s.shutdown_runtime());
            }
        })
        .invoke_handler(tauri::generate_handler![
            cmd_get_snapshot,
            cmd_dispatch,
            cmd_scan_network,
            cmd_pick_paths,
            cmd_stage_paths,
            cmd_share_staged_to_web,
            cmd_send_files,
            cmd_send_text,
            cmd_list_downloads,
            cmd_storage_report,
            cmd_vault_status,
            cmd_vault_list,
            cmd_vault_unlock,
            cmd_vault_lock_vault,
            cmd_vault_lock,
            cmd_vault_restore,
            cmd_trash_list,
            cmd_trash_move,
            cmd_trash_restore,
            cmd_trash_empty,
            cmd_firewall_command,
            cmd_open_downloads,
            cmd_open_file,
            cmd_reveal_in_folder,
            cmd_pick_download_folder,
            cmd_update_save_rules,
            cmd_run_diagnostics,
            cmd_consume_launch_route,
            cmd_hide_to_tray,
            cmd_quit_app,
        ])
        .build(tauri::generate_context!())
        .expect("error building NexSend Tauri application");

    app.run(move |_app_handle, event| {
        if let tauri::RunEvent::Exit = event {
            if let Some(lock_file) = lock_path_holder
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .take()
            {
                let _ = std::fs::remove_file(lock_file);
            }
            tauri::async_runtime::block_on(shell_exit.shutdown_runtime());
        }
    });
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

    #[test]
    fn test_desktop_vault_trash_and_staged_path_resolution() {
        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_tools_test_{}", rand::random::<u32>()));
        let dl_dir = temp_dir.join("Downloads");
        std::fs::create_dir_all(&dl_dir).unwrap();

        let sample = dl_dir.join("secret.txt");
        std::fs::write(&sample, b"Confidential Desktop Payload").unwrap();

        // Staged path map resolution (CRIT-01)
        let shell = DesktopShellState::load_or_init(&temp_dir, "Desk", "192.168.1.41");
        shell
            .staged_paths
            .lock()
            .unwrap()
            .insert("item-42".to_string(), sample.clone());
        let resolved = shell
            .resolve_staged_or_disk_paths(&["item-42".to_string()])
            .unwrap();
        assert_eq!(resolved, vec![sample.clone()]);
        assert!(shell
            .resolve_staged_or_disk_paths(&["missing-id".to_string()])
            .is_err());

        // Hardware adapter real disk query
        let hw = DesktopHardwareAdapter;
        assert!(hw
            .query_available_storage_bytes(&dl_dir.to_string_lossy())
            .unwrap()
            > 0);
        assert!(hw.start_local_hotspot().is_err());

        // Vault roundtrip with user PIN (wrong PIN rejected, re-lock clears items)
        let mut vault = DesktopVault::new(&temp_dir);
        assert!(!vault.status().initialized);
        vault.setup_or_unlock("9876").unwrap();
        let locked = vault.lock_file(&sample).unwrap();
        assert_eq!(locked.len(), 1);
        assert!(!sample.exists());

        vault.lock_vault();
        assert!(vault.list_items().is_empty());

        let mut vault_reopened = DesktopVault::new(&temp_dir);
        assert!(vault_reopened.setup_or_unlock("1234").is_err());
        vault_reopened.setup_or_unlock("9876").unwrap();
        vault_reopened.restore_item(&locked[0].id, &dl_dir).unwrap();
        assert_eq!(std::fs::read(&sample).unwrap(), b"Confidential Desktop Payload");

        // Trash & Restore
        let trash = DesktopTrash::new(&temp_dir);
        let trashed = trash.move_to_trash(&sample).unwrap();
        assert!(!sample.exists());
        trash.restore(&trashed[0].id, &dl_dir).unwrap();
        assert!(sample.exists());

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[test]
    fn test_extract_launch_send_paths() {
        let temp_file = std::env::temp_dir().join(format!("nx_send_arg_{}.txt", rand::random::<u32>()));
        std::fs::write(&temp_file, b"hello").unwrap();

        let args = vec![
            "--flag".to_string(),
            "--send".to_string(),
            temp_file.to_string_lossy().to_string(),
            "/nonexistent/but/after/send.bin".to_string(),
        ];
        let parsed = extract_launch_send_paths(args);
        assert_eq!(parsed.len(), 2);
        assert_eq!(parsed[0], temp_file);

        let _ = std::fs::remove_file(&temp_file);
    }

    #[test]
    fn test_host_platform_and_firewall_guidance() {
        let platform = DesktopShellState::host_platform();
        if cfg!(target_os = "windows") {
            assert_eq!(platform, DevicePlatform::Windows);
            assert!(DesktopShellState::firewall_remediation_command("C:\\NexSend.exe").contains("netsh"));
        } else if cfg!(target_os = "macos") {
            assert_eq!(platform, DevicePlatform::MacOs);
            assert!(DesktopShellState::firewall_remediation_command("/Applications/NexSend.app").contains("socketfilterfw"));
        } else {
            assert_eq!(platform, DevicePlatform::Linux);
            assert!(DesktopShellState::firewall_remediation_command("nexsend-desktop").contains("ufw"));
        }
    }

    #[test]
    fn test_is_busy_for_close_and_single_instance_forwarder() {
        let dir = std::env::temp_dir().join(format!("nx_ipc_test_{}", rand::random::<u32>()));
        std::fs::create_dir_all(&dir).unwrap();

        let shell = DesktopShellState::load_or_init(&dir, "DesktopTest", "192.168.1.55");
        assert!(!shell.is_busy_for_close());

        let item = nexsend_core::transfer::TransferItemManifest {
            file_id: "item-1".to_string(),
            relative_path: "demo.txt".to_string(),
            size_bytes: 12,
            mime_type: "text/plain".to_string(),
            content_kind: nexsend_core::transfer::TransferContentKind::File,
            total_chunks: 1,
            full_file_blake3_hex: "00".repeat(32),
            thumbnail_base64: None,
            is_executable_warning: false,
        };
        let peer = nexsend_core::identity::DeviceProfile {
            device_id: "peer-1".to_string(),
            display_name: "Peer".to_string(),
            avatar_icon: "phone".to_string(),
            form_factor: DeviceFormFactor::Phone,
            platform: DevicePlatform::Android,
            public_key_hex: "11".repeat(32),
        };
        shell
            .core
            .register_outgoing_transfer("tx-busy", &peer, nexsend_core::transport::TransportKind::Lan, vec![item], 1);
        assert!(shell.is_busy_for_close());

        // Verify IPC lock forwarder rejects missing lockfile cleanly
        assert!(!try_forward_to_running_instance(&dir, &[]));

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn test_resolve_staged_or_scan_specs_preserves_folder_hierarchy() {
        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_folder_spec_{}", rand::random::<u32>()));
        let nested_dir = temp_dir.join("Album").join("Raw");
        std::fs::create_dir_all(&nested_dir).unwrap();
        let nested_file = nested_dir.join("shot.txt");
        std::fs::write(&nested_file, b"nested folder payload").unwrap();

        let shell = DesktopShellState::load_or_init(&temp_dir, "DeskFolder", "192.168.1.60");
        let album_dir = temp_dir.join("Album");
        let scanned = scan_paths_for_transfer(&[album_dir], 256 * 1024)
            .await
            .unwrap();
        assert_eq!(scanned.len(), 1);
        let (spec, manifest) = scanned.into_iter().next().unwrap();
        assert_eq!(manifest.relative_path, "Album/Raw/shot.txt");

        shell
            .staged_paths
            .lock()
            .unwrap()
            .insert(manifest.file_id.clone(), spec.local_disk_path.clone());
        shell
            .core
            .dispatch(
                CoreCommand::StageSendItem {
                    item: manifest.clone(),
                },
                now_ms(),
            )
            .unwrap();

        let (resolved_specs, total_bytes) = shell
            .resolve_staged_or_scan_specs(std::slice::from_ref(&manifest.file_id))
            .await
            .unwrap();
        assert_eq!(resolved_specs.len(), 1);
        assert_eq!(resolved_specs[0].relative_path, "Album/Raw/shot.txt");
        assert_eq!(
            resolved_specs[0].content_kind,
            nexsend_core::transfer::TransferContentKind::FolderItem
        );
        assert_eq!(total_bytes, 21);

        let _ = std::fs::remove_dir_all(&temp_dir);
    }
}
