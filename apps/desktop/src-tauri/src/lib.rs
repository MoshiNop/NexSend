//! Tauri v2 Desktop Rust Shell (Windows & Linux)
//!
//! Links `nexsend-core` directly in-process and exposes real IPC command handlers,
//! live event forwarding, Safe Vault AEAD storage, Trash & Restore,
//! Storage Summary, native dialogs, and firewall diagnostics.

pub mod tools;

use nexsend_core::boundary::{CoreEvent, HotspotCredentials, PlatformHardwareAdapter};
use nexsend_core::discovery::{is_safe_local_interface, DiscoveredDevice, NetworkInterfaceInfo};
use nexsend_core::error::{CoreError, CoreResult};
use nexsend_core::folder_scanner::scan_paths_for_transfer;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::BeaconKind;
use nexsend_core::net_transport::{
    send_files_over_lan, send_text_over_lan, CompletedLanTransfer, OutgoingFileSpec,
};
use nexsend_core::net_web_share::generate_qr_svg;
use nexsend_core::runtime::{NexSendRuntime, RuntimeConfig};
use nexsend_core::settings::AppSettings;
use nexsend_core::{CoreCommand, CoreStateSnapshot, NexSendCore};
use serde::Serialize;
use std::collections::{BTreeSet, HashMap};
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};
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
}

impl DesktopShellState {
    pub fn new(device_name: impl Into<String>, local_ip: impl Into<String>) -> Self {
        let mut settings = AppSettings::default();
        settings.device_name = device_name.into();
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
        let mut fallback = AppSettings::default();
        fallback.device_name = fallback_name.into();
        let default_dl = dir.join("Downloads");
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
        }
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

/// Enumerates non-loopback local LAN IPv4 addresses without requiring internet connectivity.
pub fn detect_local_ips() -> Vec<String> {
    let mut found = Vec::new();
    let mut seen = BTreeSet::new();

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
                        let info = NetworkInterfaceInfo {
                            name: adapter_name.clone(),
                            ip_address: ip_str.to_string(),
                            is_loopback: ip.is_loopback(),
                            is_up: true,
                            is_vpn_or_tunnel: false,
                        };
                        if !ip.is_link_local()
                            && is_safe_local_interface(&info)
                            && seen.insert(ip_str.to_string())
                        {
                            found.push(ip_str.to_string());
                        }
                    }
                }
            }
        }
    }

    #[cfg(not(target_os = "windows"))]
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
                        let info = NetworkInterfaceInfo {
                            name: if_name.to_string(),
                            ip_address: ip_str.to_string(),
                            is_loopback: ip.is_loopback(),
                            is_up: true,
                            is_vpn_or_tunnel: false,
                        };
                        if !ip.is_link_local()
                            && is_safe_local_interface(&info)
                            && seen.insert(ip_str.to_string())
                        {
                            found.push(ip_str.to_string());
                        }
                    }
                }
            }
        }
    }

    // UDP outbound socket fallback (works cross-platform when routing table points out of a LAN interface)
    for target in ["192.168.1.1:80", "10.0.0.1:80", "8.8.8.8:80"] {
        if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
            if sock.connect(target).is_ok() {
                if let Ok(local) = sock.local_addr() {
                    let ip = local.ip().to_string();
                    if !ip.starts_with("127.")
                        && !ip.contains(':')
                        && seen.insert(ip.clone())
                    {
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
        return std::env::var("LOCALAPPDATA")
            .map(PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir())
            .join("NexSend");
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
fn cmd_dispatch(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    command: CoreCommand,
) -> Result<SnapshotWithQr, String> {
    state.dispatch(command)?;
    Ok(state.snapshot_with_qr())
}

#[tauri::command]
async fn cmd_scan_network(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    subnet_prefix: Option<String>,
) -> Result<bool, String> {
    let snap = state.core.state_snapshot(now_ms());
    let disc_port = snap.settings.discovery_port;
    let mcast_ip: [u8; 4] = snap
        .settings
        .multicast_address
        .parse::<Ipv4Addr>()
        .map(|ip| ip.octets())
        .unwrap_or([224, 0, 0, 167]);

    let rt_guard = state.runtime.lock().await;
    let Some(rt) = rt_guard.as_ref() else {
        return Ok(false);
    };
    let _ = rt
        .send_beacon(BeaconKind::Probe, SocketAddr::from(([255, 255, 255, 255], disc_port)))
        .await;
    let _ = rt
        .send_beacon(BeaconKind::Probe, SocketAddr::from((mcast_ip, disc_port)))
        .await;

    let effective_prefix = subnet_prefix.unwrap_or_else(|| {
        let local_ip = detect_local_ipv4();
        let parts: Vec<&str> = local_ip.split('.').collect();
        if parts.len() == 4 {
            format!("{}.{}.{}", parts[0], parts[1], parts[2])
        } else {
            String::new()
        }
    });
    let octets: Vec<u8> = effective_prefix
        .trim_end_matches('.')
        .split('.')
        .filter_map(|p| p.parse::<u8>().ok())
        .collect();
    if octets.len() == 3 {
        rt.scan_subnet([octets[0], octets[1], octets[2]], disc_port)
            .await;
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
    let path_bufs = state.resolve_staged_or_disk_paths(&paths)?;
    let transfer_id = state.core.next_transfer_id("tx", now_ms());

    let scanned = scan_paths_for_transfer(&path_bufs, 256 * 1024)
        .await
        .map_err(|e| e.user_message())?;
    let total_bytes: u64 = scanned.iter().map(|(_, m)| m.size_bytes).sum();
    let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();

    let shell = state.inner().clone();
    let tid = transfer_id.clone();
    let peer_name = peer.profile.display_name.clone();
    tokio::spawn(async move {
        if let Err(err) = send_files_over_lan(&shell.core, addr, tid.clone(), &specs, 0).await {
            let _ = app.emit(
                "nexsend-event",
                &CoreEvent::TransferFailed {
                    transfer_id: tid,
                    user_message: err.user_message(),
                },
            );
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
    #[cfg(target_os = "windows")]
    {
        std::process::Command::new("explorer")
            .arg(&dl)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(not(target_os = "windows"))]
    {
        std::process::Command::new("xdg-open")
            .arg(&dl)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    Ok(())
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
    let local_ip = detect_local_ipv4();
    let fallback_name = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "NexSend Desktop".to_string());
    let shell = Arc::new(DesktopShellState::load_or_init(&data_dir, &fallback_name, &local_ip));

    let shell_setup = shell.clone();
    let shell_exit = shell.clone();
    let app = tauri::Builder::default()
        .manage(shell.clone())
        .setup(move |app| {
            let handle = app.handle().clone();
            let shell_bg = shell_setup.clone();
            let dl_dir = shell_bg.current_download_dir();
            let initial_paths = launch_send_paths.clone();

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
            if let tauri::WindowEvent::CloseRequested { .. } = event {
                let s = window.state::<Arc<DesktopShellState>>().inner().clone();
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
        ])
        .build(tauri::generate_context!())
        .expect("error building NexSend Tauri application");

    app.run(move |_app_handle, event| {
        if let tauri::RunEvent::Exit = event {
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
    fn test_desktop_vault_trash_zip_and_staged_path_resolution() {
        use crate::tools::{create_zip_archive, extract_zip_archive};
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

        // Zip & Unzip
        let zip_path = create_zip_archive(&[sample.clone()], &dl_dir, "bundle.zip").unwrap();
        let extracted = extract_zip_archive(&zip_path, &dl_dir).unwrap();
        assert_eq!(extracted.len(), 1);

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
}
