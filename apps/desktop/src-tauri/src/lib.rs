//! Tauri v2 Desktop Rust Shell (Windows, Linux & macOS)
//!
//! Links `nexsend-core` directly in-process and exposes real IPC command handlers,
//! throttled live event forwarding with lag resync, OS-protected state persistence,
//! encrypted Safe Vault (Argon2id key file), OS Recycle Bin / FreeDesktop Trash, Storage Summary,
//! native clipboard paste, polite OS notifications, autostart, system tray, and single-instance handoff.

pub mod firewall;
pub mod tools;

use nexsend_core::boundary::{CoreEvent, HotspotCredentials, PlatformHardwareAdapter};
use nexsend_core::diagnostics::{analyze_diagnostics, DiagnosticProbeInput, DiagnosticReport};
use nexsend_core::discovery::{is_safe_local_interface, DiscoveredDevice, NetworkInterfaceInfo};
use nexsend_core::error::{CoreError, CoreResult};
use nexsend_core::folder_scanner::scan_paths_for_transfer;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::{probe_resolved_events, BeaconKind, UdpDiscoveryNode};
use nexsend_core::net_transport::{
    send_files_over_lan, CompletedLanTransfer, OutgoingFileSpec,
};
use nexsend_core::net_web_share::generate_qr_svg;
use nexsend_core::protocol_adapter::{PeerTransferTarget, ProtocolRegistry};
use nexsend_core::runtime::{NexSendRuntime, RuntimeConfig};
use nexsend_core::settings::{AppSettings, SaveLocationRules};
use nexsend_core::transfer::{is_executable_or_risky, TransferContentKind, TransferStatus};
use nexsend_core::web_share::{BrowserShareStatus, BrowserSharedItem};
use nexsend_core::{CoreCommand, CoreStateSnapshot, NexSendCore};
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::io::{BufRead, BufReader, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tauri::menu::{MenuBuilder, MenuItemBuilder};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{Emitter, Manager};
use tokio::sync::broadcast::error::RecvError;
use tools::{
    analyze_desktop_storage_with_data_dir, clean_desktop_temp_files, compute_folder_size_bytes,
    get_os_autostart, list_download_entries, load_or_init_protected_core_state, pick_paths_native,
    query_disk_space, read_image_preview_data_url, read_os_clipboard, read_os_clipboard_text_only,
    save_protected_core_state, send_polite_os_notification, set_os_autostart,
    write_os_clipboard_text, write_owner_only_file, AutostartStatus, ClipboardPastePayload,
    DesktopFileEntry, DesktopStorageReport, DesktopTrash, DesktopVault, TempCleanupResult,
    TrashItem, VaultItem, VaultStatus,
};

const PROGRESS_IPC_THROTTLE: Duration = Duration::from_millis(65); // ~15 Hz max per transfer_id
const STATE_SAVE_DEBOUNCE: Duration = Duration::from_millis(400);
const NETWORK_REFRESH_INTERVAL: Duration = Duration::from_secs(5);
const CLIPBOARD_SYNC_POLL_INTERVAL: Duration = Duration::from_millis(1500);
const NOTIFICATION_COOLDOWN: Duration = Duration::from_secs(2);
const AUTO_RECONNECT_RETRY_DELAY: Duration = Duration::from_millis(1500);
const MAX_RETRY_REGISTRY_ENTRIES: usize = 256;

type OutgoingSpecTuple = (SocketAddr, Vec<PathBuf>, HashMap<String, String>);

#[derive(Debug, Clone)]
struct OutgoingRetryMeta {
    target_device_id: String,
    peer_name: String,
    specs: Vec<OutgoingFileSpec>,
    total_bytes: u64,
}

#[derive(Debug, Clone)]
pub struct ResolvedRetryPlan {
    pub target_device_id: Option<String>,
    pub peer_name: String,
    pub target_addr: SocketAddr,
    pub specs: Vec<OutgoingFileSpec>,
    pub total_bytes: u64,
}

#[derive(Debug, Clone, Serialize)]
pub struct SnapshotWithQr {
    pub snapshot: CoreStateSnapshot,
    pub qr_svg: String,
    pub pairing_qr_svg: String,
    pub pairing_uri: String,
    #[serde(default)]
    pub retryable_transfer_ids: Vec<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct TransferStartReceipt {
    pub transfer_id: String,
    pub total_bytes: u64,
    pub peer_name: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct PasteClipboardResponse {
    pub kind: String,
    pub paths: Vec<String>,
    pub text: Option<String>,
    pub snapshot: Option<SnapshotWithQr>,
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

/// Resolves the real user OS Downloads directory (`C:\Users\<User>\Downloads` or `~/Downloads`).
pub fn default_os_download_dir(fallback_data_dir: &Path) -> PathBuf {
    dirs::download_dir()
        .or_else(|| dirs::home_dir().map(|h| h.join("Downloads")))
        .unwrap_or_else(|| fallback_data_dir.join("Downloads"))
}

/// Shown when the web view names a file or folder the user never handed to the app.
pub const UNAUTHORIZED_PATH_MESSAGE: &str =
    "That file or folder was not chosen in NexSend. Add it with the file picker or by dropping it on the window.";

pub struct DesktopShellState {
    pub core: NexSendCore,
    pub data_dir: Option<PathBuf>,
    download_dir: std::sync::RwLock<PathBuf>,
    runtime: tokio::sync::Mutex<Option<NexSendRuntime>>,
    vault: Arc<Mutex<DesktopVault>>,
    trash: Arc<DesktopTrash>,
    staged_paths: Mutex<HashMap<String, PathBuf>>,
    /// Queued files that are being sent, by file id, with the transfers sending them.
    sending_claims: Mutex<HashMap<String, BTreeSet<String>>>,
    staged_folder_roots: Mutex<HashMap<String, PathBuf>>,
    outgoing_retry_specs: Mutex<HashMap<String, OutgoingSpecTuple>>,
    outgoing_retry_meta: Mutex<HashMap<String, OutgoingRetryMeta>>,
    approved_user_paths: Mutex<BTreeSet<PathBuf>>,
    last_clipboard_blake3: Mutex<Option<String>>,
    launch_route: Mutex<Option<String>>,
    allow_close_once: AtomicBool,
    save_debounce_pending: AtomicBool,
    shutting_down: AtomicBool,
}

impl DesktopShellState {
    pub fn new(device_name: impl Into<String>, local_ip: impl Into<String>) -> Self {
        let fallback_dir = std::env::temp_dir().join("NexSend");
        let default_dl = default_os_download_dir(&fallback_dir);
        let mut settings = AppSettings {
            device_name: device_name.into(),
            ..Default::default()
        };
        settings.save_rules.default_download_dir = default_dl.to_string_lossy().to_string();
        let platform = Self::host_platform();
        let hw: Arc<dyn PlatformHardwareAdapter> = Arc::new(DesktopHardwareAdapter);
        let core = NexSendCore::new(
            settings,
            DeviceFormFactor::Desktop,
            platform,
            local_ip,
            Some(hw),
        );
        Self {
            core,
            data_dir: None,
            download_dir: std::sync::RwLock::new(default_dl),
            runtime: tokio::sync::Mutex::new(None),
            vault: Arc::new(Mutex::new(DesktopVault::new(&fallback_dir))),
            trash: Arc::new(DesktopTrash::new(&fallback_dir)),
            staged_paths: Mutex::new(HashMap::new()),
            sending_claims: Mutex::new(HashMap::new()),
            staged_folder_roots: Mutex::new(HashMap::new()),
            outgoing_retry_specs: Mutex::new(HashMap::new()),
            outgoing_retry_meta: Mutex::new(HashMap::new()),
            approved_user_paths: Mutex::new(BTreeSet::new()),
            last_clipboard_blake3: Mutex::new(None),
            launch_route: Mutex::new(None),
            allow_close_once: AtomicBool::new(false),
            save_debounce_pending: AtomicBool::new(false),
            shutting_down: AtomicBool::new(false),
        }
    }

    /// Production persistent profile constructor using the real OS `Downloads` directory (`dirs::download_dir()`)
    /// and native OS Recycle Bin / FreeDesktop Trash.
    pub fn new_persistent(
        data_dir: impl AsRef<Path>,
        fallback_name: impl Into<String>,
        local_ip: impl Into<String>,
    ) -> Self {
        let dir = data_dir.as_ref();
        let os_dl = default_os_download_dir(dir);
        Self::load_or_init_with_download_dir(dir, os_dl, true, fallback_name, local_ip)
    }

    /// Isolated persistent profile constructor defaulting `download_dir` to `data_dir/Downloads`
    /// and local isolated trash (keeps unit tests isolated inside temp directories).
    pub fn load_or_init(
        data_dir: impl AsRef<Path>,
        fallback_name: impl Into<String>,
        local_ip: impl Into<String>,
    ) -> Self {
        let dir = data_dir.as_ref().to_path_buf();
        let isolated_dl = dir.join("Downloads");
        Self::load_or_init_with_download_dir(&dir, isolated_dl, false, fallback_name, local_ip)
    }

    pub fn load_or_init_with_download_dir(
        data_dir: impl AsRef<Path>,
        default_dl: PathBuf,
        use_native_os_trash: bool,
        fallback_name: impl Into<String>,
        local_ip: impl Into<String>,
    ) -> Self {
        let dir = data_dir.as_ref().to_path_buf();
        let ip_str = local_ip.into();
        let mut fallback = AppSettings {
            device_name: fallback_name.into(),
            ..Default::default()
        };
        fallback.save_rules.default_download_dir = default_dl.to_string_lossy().to_string();
        let hw: Arc<dyn PlatformHardwareAdapter> = Arc::new(DesktopHardwareAdapter);

        let core = load_or_init_protected_core_state(
            &dir,
            fallback.clone(),
            DeviceFormFactor::Desktop,
            Self::host_platform(),
            &ip_str,
            Some(hw.clone()),
        )
        .unwrap_or_else(|load_error| {
            // Starting fresh means the next save replaces the stored identity, so keep a copy of
            // whatever could not be read before that happens.
            let preserved = tools::preserve_unreadable_state_files(&dir, now_ms());
            tracing::error!(
                error = %load_error,
                preserved_copies = preserved.len(),
                "saved NexSend state could not be loaded; starting with a fresh identity"
            );
            NexSendCore::new(
                fallback,
                DeviceFormFactor::Desktop,
                Self::host_platform(),
                &ip_str,
                Some(hw),
            )
        });

        let snap = core.state_snapshot(now_ms());
        let raw_configured = snap.settings.save_rules.default_download_dir.trim();
        let configured_pb = PathBuf::from(raw_configured);
        let download_dir = if raw_configured.is_empty()
            || raw_configured == "Downloads/NexSend"
            || configured_pb.is_relative()
        {
            let mut updated_settings = snap.settings;
            updated_settings.save_rules.default_download_dir =
                default_dl.to_string_lossy().to_string();
            let _ = core.dispatch(
                CoreCommand::UpdateSettings {
                    settings: updated_settings,
                },
                now_ms(),
            );
            let _ = save_protected_core_state(&core, &dir);
            default_dl
        } else {
            configured_pb
        };

        let trash = if use_native_os_trash {
            Arc::new(DesktopTrash::new_os_native(&dir))
        } else {
            Arc::new(DesktopTrash::new(&dir))
        };

        Self {
            core,
            data_dir: Some(dir.clone()),
            download_dir: std::sync::RwLock::new(download_dir),
            runtime: tokio::sync::Mutex::new(None),
            vault: Arc::new(Mutex::new(DesktopVault::new(&dir))),
            trash,
            staged_paths: Mutex::new(HashMap::new()),
            sending_claims: Mutex::new(HashMap::new()),
            staged_folder_roots: Mutex::new(HashMap::new()),
            outgoing_retry_specs: Mutex::new(HashMap::new()),
            outgoing_retry_meta: Mutex::new(HashMap::new()),
            approved_user_paths: Mutex::new(BTreeSet::new()),
            last_clipboard_blake3: Mutex::new(None),
            launch_route: Mutex::new(None),
            allow_close_once: AtomicBool::new(false),
            save_debounce_pending: AtomicBool::new(false),
            shutting_down: AtomicBool::new(false),
        }
    }

    pub fn has_active_transfers(&self) -> bool {
        let snap = self.core.state_snapshot(now_ms());
        snap.active_transfers.iter().any(|t| {
            matches!(
                t.status,
                TransferStatus::InProgress
                    | TransferStatus::AwaitingReceiverApproval
                    | TransferStatus::VerifyingIntegrity
                    | TransferStatus::Queued
                    | TransferStatus::Paused
            )
        })
    }

    /// Returns `true` when clicking the window `X` button should hide to the system tray
    /// instead of terminating the background server (active transfer, `BrowserShareStatus::Running`, or `close_to_tray`).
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
        let has_running_web_share = snap.browser_share.status == BrowserShareStatus::Running;
        has_active_transfer || has_running_web_share || snap.settings.close_to_tray
    }

    pub fn current_download_dir(&self) -> PathBuf {
        self.download_dir
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    /// Persists state synchronously using OS-protected storage (DPAPI on Windows, `0600` on Unix).
    pub fn save_state(&self) {
        if let Some(ref dir) = self.data_dir {
            let _ = save_protected_core_state(&self.core, dir);
        }
    }

    /// Schedules a debounced (`400 ms`) non-blocking background `save_state()` flush.
    pub fn schedule_debounced_save(self: &Arc<Self>) {
        if self.data_dir.is_none() {
            return;
        }
        if self
            .save_debounce_pending
            .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
            .is_ok()
        {
            let shell = self.clone();
            if let Ok(handle) = tokio::runtime::Handle::try_current() {
                handle.spawn(async move {
                    tokio::time::sleep(STATE_SAVE_DEBOUNCE).await;
                    shell.save_debounce_pending.store(false, Ordering::Release);
                    let _ = tokio::task::spawn_blocking(move || {
                        shell.save_state();
                    })
                    .await;
                });
            } else {
                self.save_debounce_pending.store(false, Ordering::Release);
                self.save_state();
            }
        }
    }

    pub fn record_user_approved_paths<I>(&self, paths: I)
    where
        I: IntoIterator<Item = PathBuf>,
    {
        let mut set = self
            .approved_user_paths
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        for p in paths {
            if let Ok(canon) = std::fs::canonicalize(&p) {
                set.insert(canon);
            }
            set.insert(p);
        }
    }

    /// True when the user has handed `path` to the app through the operating system: a file
    /// dialog, a drop on the window, a clipboard paste, a launch argument, something already
    /// staged or recorded in transfer history, or anything inside the download folder.
    ///
    /// The web view only ever names paths it got back from one of those. Requiring it here
    /// means that script running in the web view cannot point the app at a file of its choosing.
    pub fn is_user_authorized_path(&self, path: &Path) -> bool {
        if path.as_os_str().is_empty() {
            return false;
        }
        // Containment is only ever judged on the resolved path, so `..` cannot step out of an
        // approved folder.
        let canon = std::fs::canonicalize(path).ok();
        let covers = |approved: &Path| {
            approved == path
                || canon
                    .as_deref()
                    .is_some_and(|c| c == approved || c.starts_with(approved))
        };

        {
            let approved = self
                .approved_user_paths
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if approved.iter().any(|p| covers(p)) {
                return true;
            }
        }
        {
            let staged = self.staged_paths.lock().unwrap_or_else(|e| e.into_inner());
            if staged.values().any(|p| {
                covers(p)
                    || std::fs::canonicalize(p)
                        .map(|staged_canon| covers(&staged_canon))
                        .unwrap_or(false)
            }) {
                return true;
            }
        }
        if let (Some(c), Ok(downloads)) = (
            canon.as_deref(),
            std::fs::canonicalize(self.current_download_dir()),
        ) {
            if c.starts_with(&downloads) {
                return true;
            }
        }
        self.core
            .state_snapshot(now_ms())
            .history
            .iter()
            .flat_map(|entry| entry.saved_paths.iter())
            .any(|saved| {
                let saved_path = Path::new(saved);
                saved_path == path
                    || canon.as_deref().is_some_and(|c| {
                        std::fs::canonicalize(saved_path)
                            .map(|saved_canon| saved_canon == c)
                            .unwrap_or(false)
                    })
            })
    }

    /// Checks inputs the web view passed to a command. Each one is either the id of a staged
    /// item or a path the user has authorized.
    pub fn require_user_authorized_inputs(&self, inputs: &[String]) -> Result<(), String> {
        for raw in inputs {
            let is_staged_id = self
                .staged_paths
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .contains_key(raw);
            if !is_staged_id && !self.is_user_authorized_path(Path::new(raw.trim())) {
                return Err(UNAUTHORIZED_PATH_MESSAGE.to_string());
            }
        }
        Ok(())
    }

    /// Applies [`Self::require_user_authorized_inputs`] to every path carried by a JSON
    /// command that came from the web view.
    pub fn require_user_authorized_command_paths(
        &self,
        command: &serde_json::Value,
    ) -> Result<(), String> {
        let text_field = |name: &str| -> Option<String> {
            command
                .get(name)
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string)
        };
        match command.get("command").and_then(|v| v.as_str()).unwrap_or("") {
            "respond_to_incoming_transfer_with_options" => {
                if let Some(dir) = text_field("override_save_dir") {
                    self.require_user_authorized_inputs(&[dir])?;
                }
            }
            "sync_folder_delta" => {
                if let Some(dir) = text_field("folder_path") {
                    self.require_user_authorized_inputs(&[dir])?;
                }
            }
            "queue_for_offline_peer" => {
                let paths: Vec<String> = command
                    .get("paths")
                    .and_then(|v| v.as_array())
                    .map(|items| {
                        items
                            .iter()
                            .filter_map(|item| item.as_str().map(str::to_string))
                            .collect()
                    })
                    .unwrap_or_default();
                self.require_user_authorized_inputs(&paths)?;
            }
            "update_settings" => {
                if let Some(dir) = command
                    .pointer("/settings/save_rules/default_download_dir")
                    .and_then(|v| v.as_str())
                {
                    self.require_authorized_download_dir(dir)?;
                }
            }
            _ => {}
        }
        Ok(())
    }

    /// The download folder is changed through the folder dialog. A command from the web view
    /// may repeat the current folder or name one the user picked, nothing else.
    pub fn require_authorized_download_dir(&self, requested: &str) -> Result<(), String> {
        let requested = requested.trim();
        if requested.is_empty() {
            return Ok(());
        }
        let current = self
            .core
            .state_snapshot(now_ms())
            .settings
            .save_rules
            .default_download_dir;
        if requested == current.trim() || self.is_user_authorized_path(Path::new(requested)) {
            return Ok(());
        }
        Err(UNAUTHORIZED_PATH_MESSAGE.to_string())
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

    /// Returns `(snapshot, web_share_qr_svg)` where `qr_svg` is `""` if Browser Share is `Stopped`
    /// or `local_ips` only contains `127.0.0.1`.
    pub fn get_snapshot_and_qr(&self) -> (CoreStateSnapshot, String) {
        let snap = self.visible_state();
        let loopback_only = snap.local_ips.is_empty()
            || snap
                .local_ips
                .iter()
                .all(|ip| ip.trim() == "127.0.0.1" || ip.trim().is_empty());
        let qr_svg = if snap.browser_share.status == BrowserShareStatus::Stopped || loopback_only {
            String::new()
        } else {
            generate_qr_svg(
                &snap.browser_share.qr_payload,
                &snap.browser_share.short_access_code,
            )
        };
        (snap, qr_svg)
    }

    pub fn snapshot_with_qr(&self) -> SnapshotWithQr {
        let (snapshot, qr_svg) = self.get_snapshot_and_qr();
        let pairing_uri = if snapshot.local_pairing_uri.trim().is_empty() {
            self.core.local_pairing_uri()
        } else {
            snapshot.local_pairing_uri.clone()
        };
        let pairing_qr_svg =
            generate_qr_svg(&pairing_uri, &snapshot.browser_share.short_access_code);
        let mut retryable_transfer_ids: Vec<String> = self
            .outgoing_retry_specs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .keys()
            .cloned()
            .collect();
        retryable_transfer_ids.sort();
        SnapshotWithQr {
            snapshot,
            qr_svg,
            pairing_qr_svg,
            pairing_uri,
            retryable_transfer_ids,
        }
    }

    pub fn record_outgoing_transfer_specs(
        &self,
        transfer_id: &str,
        target_device_id: &str,
        peer_name: &str,
        target_addr: SocketAddr,
        specs: &[OutgoingFileSpec],
        total_bytes: u64,
    ) {
        let paths: Vec<PathBuf> = specs.iter().map(|s| s.local_disk_path.clone()).collect();
        let rel_map: HashMap<String, String> = specs
            .iter()
            .map(|s| {
                (
                    s.local_disk_path.to_string_lossy().to_string(),
                    s.relative_path.clone(),
                )
            })
            .collect();
        {
            let mut spec_guard = self
                .outgoing_retry_specs
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if spec_guard.len() >= MAX_RETRY_REGISTRY_ENTRIES
                && !spec_guard.contains_key(transfer_id)
            {
                if let Some(evict_key) = spec_guard.keys().next().cloned() {
                    spec_guard.remove(&evict_key);
                }
            }
            spec_guard.insert(transfer_id.to_string(), (target_addr, paths, rel_map));
        }
        {
            let mut meta_guard = self
                .outgoing_retry_meta
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if meta_guard.len() >= MAX_RETRY_REGISTRY_ENTRIES
                && !meta_guard.contains_key(transfer_id)
            {
                if let Some(evict_key) = meta_guard.keys().next().cloned() {
                    meta_guard.remove(&evict_key);
                }
            }
            meta_guard.insert(
                transfer_id.to_string(),
                OutgoingRetryMeta {
                    target_device_id: target_device_id.to_string(),
                    peer_name: peer_name.to_string(),
                    specs: specs.to_vec(),
                    total_bytes,
                },
            );
        }
    }

    pub fn resolve_retry_plan(&self, transfer_id: &str) -> Result<ResolvedRetryPlan, String> {
        let recorded_tuple = self
            .outgoing_retry_specs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(transfer_id)
            .cloned();
        let recorded_meta = self
            .outgoing_retry_meta
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(transfer_id)
            .cloned();

        let Some((recorded_addr, recorded_paths, rel_map)) = recorded_tuple else {
            return Err(
                "Original source files for this transfer are no longer recorded in this session."
                    .to_string(),
            );
        };

        let (target_device_id, mut peer_name, specs, mut total_bytes) =
            if let Some(meta) = recorded_meta {
                (
                    Some(meta.target_device_id),
                    meta.peer_name,
                    meta.specs,
                    meta.total_bytes,
                )
            } else {
                let mut rebuilt = Vec::with_capacity(recorded_paths.len());
                let mut sum_bytes = 0u64;
                for (idx, pb) in recorded_paths.iter().enumerate() {
                    let key = pb.to_string_lossy().to_string();
                    let rel = rel_map.get(&key).cloned().unwrap_or_else(|| {
                        pb.file_name()
                            .and_then(|n| n.to_str())
                            .unwrap_or("file.bin")
                            .to_string()
                    });
                    let len = std::fs::metadata(pb).map(|m| m.len()).unwrap_or(0);
                    sum_bytes = sum_bytes.saturating_add(len);
                    rebuilt.push(OutgoingFileSpec {
                        file_id: format!("retry-{idx}"),
                        relative_path: rel,
                        local_disk_path: pb.clone(),
                        mime_type: "application/octet-stream".to_string(),
                        content_kind: TransferContentKind::File,
                    });
                }
                (None, recorded_addr.to_string(), rebuilt, sum_bytes)
            };

        for spec in &specs {
            if !spec.local_disk_path.exists() {
                return Err(format!(
                    "Source file is missing from disk: {}",
                    spec.local_disk_path.display()
                ));
            }
        }
        if total_bytes == 0 {
            total_bytes = specs
                .iter()
                .map(|s| std::fs::metadata(&s.local_disk_path).map(|m| m.len()).unwrap_or(0))
                .sum();
        }

        // Resolve updated peer IP/port from `nearby_devices` when the peer refreshed its endpoint
        let effective_addr = if let Some(ref dev_id) = target_device_id {
            if let Ok((refreshed_peer, refreshed_addr)) = resolve_peer_socket_addr(&self.core, dev_id)
            {
                peer_name = refreshed_peer.profile.display_name;
                refreshed_addr
            } else {
                recorded_addr
            }
        } else {
            recorded_addr
        };

        Ok(ResolvedRetryPlan {
            target_device_id,
            peer_name,
            target_addr: effective_addr,
            specs,
            total_bytes,
        })
    }

    pub async fn send_with_bounded_reconnect_retry(
        &self,
        transfer_id: String,
        target_device_id: Option<String>,
        initial_addr: SocketAddr,
        specs: Vec<OutgoingFileSpec>,
    ) -> CoreResult<CompletedLanTransfer> {
        if self.core.is_transfer_stopped(&transfer_id) {
            let _ = self.core.dispatch(
                CoreCommand::DismissTransfer {
                    transfer_id: transfer_id.clone(),
                },
                now_ms(),
            );
        }

        if let Some((_, target)) = target_device_id
            .as_deref()
            .and_then(|id| resolve_peer_target(&self.core, id).ok())
            .filter(|(_, tgt)| tgt.socket_addr().is_err())
        {
            return ProtocolRegistry::with_default_adapters()
                .send_files_to_target(&self.core, &target, &transfer_id, &specs, 0)
                .await;
        }

        match send_files_over_lan(&self.core, initial_addr, transfer_id.clone(), &specs, 0).await {
            Ok(done) => Ok(done),
            Err(first_err) => {
                let is_transient_connect = matches!(
                    first_err,
                    CoreError::ConnectionFailed { .. } | CoreError::ConnectionTimedOut
                );
                let snap = self.core.state_snapshot(now_ms());
                let bytes_so_far = snap
                    .active_transfers
                    .iter()
                    .find(|t| t.transfer_id == transfer_id)
                    .map(|t| t.bytes_transferred)
                    .unwrap_or(0);
                let manually_cancelled = snap
                    .active_transfers
                    .iter()
                    .find(|t| t.transfer_id == transfer_id)
                    .map(|t| matches!(t.status, TransferStatus::Cancelled | TransferStatus::Declined))
                    .unwrap_or(false);

                if !is_transient_connect || bytes_so_far > 0 || manually_cancelled {
                    return Err(first_err);
                }

                tokio::time::sleep(AUTO_RECONNECT_RETRY_DELAY).await;
                if self.shutting_down.load(Ordering::Relaxed) {
                    return Err(first_err);
                }
                if self.core.is_transfer_stopped(&transfer_id) {
                    let cur_cancelled = self
                        .core
                        .state_snapshot(now_ms())
                        .active_transfers
                        .iter()
                        .find(|t| t.transfer_id == transfer_id)
                        .map(|t| {
                            matches!(t.status, TransferStatus::Cancelled | TransferStatus::Declined)
                        })
                        .unwrap_or(false);
                    if cur_cancelled {
                        return Err(first_err);
                    }
                    let _ = self.core.dispatch(
                        CoreCommand::DismissTransfer {
                            transfer_id: transfer_id.clone(),
                        },
                        now_ms(),
                    );
                }

                let retry_addr = target_device_id
                    .as_deref()
                    .and_then(|id| resolve_peer_socket_addr(&self.core, id).ok().map(|(_, a)| a))
                    .unwrap_or(initial_addr);

                send_files_over_lan(&self.core, retry_addr, transfer_id, &specs, 0).await
            }
        }
    }

    pub async fn retry_transfer_blocking(
        &self,
        transfer_id: &str,
    ) -> Result<CompletedLanTransfer, String> {
        let plan = self.resolve_retry_plan(transfer_id)?;
        let done = self
            .send_with_bounded_reconnect_retry(
                transfer_id.to_string(),
                plan.target_device_id,
                plan.target_addr,
                plan.specs,
            )
            .await
            .map_err(|e| e.user_message())?;
        self.save_state();
        Ok(done)
    }

    /// Notes which queued files a transfer is sending. They leave the queue the window shows at
    /// once, and for good when the transfer is delivered (see [`Self::settle_sent_files`]).
    pub fn claim_staged_files(&self, transfer_id: &str, specs: &[OutgoingFileSpec]) {
        let staged = self.staged_paths.lock().unwrap_or_else(|e| e.into_inner());
        let mut claims = self.sending_claims.lock().unwrap_or_else(|e| e.into_inner());
        for spec in specs {
            if staged.contains_key(&spec.file_id) {
                claims
                    .entry(spec.file_id.clone())
                    .or_default()
                    .insert(transfer_id.to_string());
            }
        }
    }

    /// Ends the claims of a transfer. Delivered files are taken out of the queue; the others come
    /// back to it. A file that was added again meanwhile is no longer claimed and stays queued.
    /// Files on the web link stay there either way.
    pub fn settle_sent_files(&self, transfer_id: &str, delivered: bool) {
        let settled: Vec<String> = {
            let mut claims = self.sending_claims.lock().unwrap_or_else(|e| e.into_inner());
            let ids: Vec<String> = claims
                .iter()
                .filter(|(_, transfers)| transfers.contains(transfer_id))
                .map(|(id, _)| id.clone())
                .collect();
            for id in &ids {
                if delivered {
                    claims.remove(id);
                } else if let Some(transfers) = claims.get_mut(id) {
                    transfers.remove(transfer_id);
                    if transfers.is_empty() {
                        claims.remove(id);
                    }
                }
            }
            ids
        };
        if delivered {
            self.unstage_files(&settled);
        }
    }

    fn unstage_files(&self, file_ids: &[String]) {
        if file_ids.is_empty() {
            return;
        }
        {
            let mut staged = self.staged_paths.lock().unwrap_or_else(|e| e.into_inner());
            for id in file_ids {
                staged.remove(id);
            }
        }
        self.core.unstage_sent_items(file_ids);
    }

    /// Takes the queued files with these paths out of the queue, except those being sent now.
    pub fn unstage_disk_paths(&self, paths: &[String]) {
        let ids: Vec<String> = {
            let staged = self.staged_paths.lock().unwrap_or_else(|e| e.into_inner());
            let claims = self.sending_claims.lock().unwrap_or_else(|e| e.into_inner());
            staged
                .iter()
                .filter(|(id, path)| {
                    !claims.contains_key(*id) && paths.iter().any(|p| Path::new(p) == path.as_path())
                })
                .map(|(id, _)| id.clone())
                .collect()
        };
        self.unstage_files(&ids);
    }

    /// The core's state with the queue as the user sees it: without the files being sent now.
    fn visible_state(&self) -> CoreStateSnapshot {
        let mut snapshot = self.core.state_snapshot(now_ms());
        let claims = self.sending_claims.lock().unwrap_or_else(|e| e.into_inner());
        snapshot
            .staged_send_items
            .retain(|item| !claims.contains_key(&item.file_id));
        snapshot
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
                self.staged_folder_roots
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

        self.save_state();
        Ok(())
    }

    /// Stages files/folders for LAN transfer and (when `expose_to_web` is true) registers
    /// top-level directories as single `is_folder: true` Web Share items instead of flattening.
    pub async fn stage_paths_internal(
        self: &Arc<Self>,
        paths: Vec<PathBuf>,
        expose_to_web: bool,
    ) -> Result<SnapshotWithQr, String> {
        self.record_user_approved_paths(paths.iter().cloned());

        // Classify top-level roots off the main thread
        let paths_for_meta = paths.clone();
        let top_roots: Vec<(PathBuf, bool, String, u64)> = tokio::task::spawn_blocking(move || {
            let mut out = Vec::new();
            for p in paths_for_meta {
                let Ok(meta) = std::fs::symlink_metadata(&p) else {
                    continue;
                };
                if meta.file_type().is_symlink() {
                    continue;
                }
                let is_dir = meta.is_dir();
                let name = p
                    .file_name()
                    .and_then(|n| n.to_str())
                    .unwrap_or("SharedFolder")
                    .to_string();
                let dir_bytes = if is_dir && expose_to_web {
                    compute_folder_size_bytes(&p)
                } else {
                    0
                };
                out.push((p, is_dir, name, dir_bytes));
            }
            out
        })
        .await
        .map_err(|e| e.to_string())?;

        let scanned = scan_paths_for_transfer(&paths, 256 * 1024)
            .await
            .map_err(|e| e.user_message())?;

        let now = now_ms();
        {
            let mut folder_roots = self
                .staged_folder_roots
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            for (root_pb, is_dir, folder_name, _) in &top_roots {
                if *is_dir {
                    folder_roots.insert(folder_name.clone(), root_pb.clone());
                }
            }
        }

        let top_file_canon: BTreeSet<PathBuf> = top_roots
            .iter()
            .filter(|(_, is_dir, _, _)| !*is_dir)
            .map(|(p, _, _, _)| std::fs::canonicalize(p).unwrap_or_else(|_| p.clone()))
            .collect();

        {
            let mut map = self
                .staged_paths
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            let mut claims = self.sending_claims.lock().unwrap_or_else(|e| e.into_inner());
            for (spec, manifest) in &scanned {
                map.insert(manifest.file_id.clone(), spec.local_disk_path.clone());
                // Added again while it is being sent: the user wants it for another device too.
                claims.remove(&manifest.file_id);
                self.core
                    .dispatch(
                        CoreCommand::StageSendItem {
                            item: manifest.clone(),
                        },
                        now,
                    )
                    .map_err(|e| e.user_message())?;

                if expose_to_web {
                    let disk_canon = std::fs::canonicalize(&spec.local_disk_path)
                        .unwrap_or_else(|_| spec.local_disk_path.clone());
                    if top_file_canon.contains(&disk_canon) {
                        let _ = self.core.dispatch(
                            CoreCommand::AddBrowserSharedItem {
                                item: BrowserSharedItem {
                                    item_id: manifest.file_id.clone(),
                                    display_name: manifest.relative_path.clone(),
                                    local_path: spec.local_disk_path.to_string_lossy().to_string(),
                                    size_bytes: manifest.size_bytes,
                                    mime_type: spec.mime_type.clone(),
                                    is_folder: false,
                                },
                            },
                            now,
                        );
                    }
                }
            }

            if expose_to_web {
                for (root_pb, is_dir, folder_name, precomputed_bytes) in &top_roots {
                    if !*is_dir {
                        continue;
                    }
                    let summed: u64 = scanned
                        .iter()
                        .filter(|(_, m)| {
                            m.relative_path
                                .strip_prefix(folder_name.as_str())
                                .map(|rest| rest.starts_with('/'))
                                .unwrap_or(false)
                        })
                        .map(|(_, m)| m.size_bytes)
                        .sum();
                    let size_bytes = summed.max(*precomputed_bytes);
                    let folder_id = format!(
                        "folder-{}",
                        &nexsend_core::crypto::compute_blake3_hex(
                            root_pb.to_string_lossy().as_bytes()
                        )[..16]
                    );
                    let _ = self.core.dispatch(
                        CoreCommand::AddBrowserSharedItem {
                            item: BrowserSharedItem {
                                item_id: folder_id,
                                display_name: folder_name.clone(),
                                local_path: root_pb.to_string_lossy().to_string(),
                                size_bytes,
                                mime_type: "application/zip".to_string(),
                                is_folder: true,
                            },
                        },
                        now,
                    );
                }
            }
        }

        self.schedule_debounced_save();
        Ok(self.snapshot_with_qr())
    }

    /// Exposes currently staged items to Web Share, collapsing staged folders into single
    /// `is_folder: true` entries with aggregated recursive byte sizes.
    pub async fn share_staged_to_web_internal(self: &Arc<Self>) -> Result<SnapshotWithQr, String> {
        let snap = self.visible_state();
        let map = self
            .staged_paths
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        let folder_roots = self
            .staged_folder_roots
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();

        let shared_items: Vec<BrowserSharedItem> = tokio::task::spawn_blocking(move || {
            let mut out = Vec::new();
            let mut grouped_folders: BTreeMap<String, (PathBuf, u64)> = BTreeMap::new();

            for item in snap.staged_send_items {
                let disk_path = map
                    .get(&item.file_id)
                    .cloned()
                    .unwrap_or_else(|| PathBuf::from(&item.file_id));
                if !disk_path.exists() {
                    continue;
                }

                let is_folder_member = item.content_kind == TransferContentKind::FolderItem
                    || item.relative_path.contains('/');
                if is_folder_member {
                    let segments: Vec<&str> = item.relative_path.split('/').collect();
                    let top_name = segments.first().copied().unwrap_or("Folder").to_string();
                    let root_dir = if let Some(recorded) = folder_roots.get(&top_name) {
                        recorded.clone()
                    } else {
                        let mut cur = disk_path.clone();
                        for _ in 0..segments.len().saturating_sub(1) {
                            if let Some(parent) = cur.parent() {
                                cur = parent.to_path_buf();
                            }
                        }
                        cur
                    };
                    let entry = grouped_folders
                        .entry(top_name)
                        .or_insert_with(|| (root_dir, 0u64));
                    entry.1 = entry.1.saturating_add(item.size_bytes);
                } else if disk_path.is_dir() {
                    let folder_name = disk_path
                        .file_name()
                        .and_then(|n| n.to_str())
                        .unwrap_or(&item.relative_path)
                        .to_string();
                    let bytes = compute_folder_size_bytes(&disk_path);
                    grouped_folders.insert(folder_name, (disk_path, bytes));
                } else {
                    out.push(BrowserSharedItem {
                        item_id: item.file_id,
                        display_name: item.relative_path,
                        local_path: disk_path.to_string_lossy().to_string(),
                        size_bytes: item.size_bytes,
                        mime_type: item.mime_type,
                        is_folder: false,
                    });
                }
            }

            for (folder_name, (root_dir, summed_bytes)) in grouped_folders {
                if !root_dir.exists() {
                    continue;
                }
                let size_bytes = if summed_bytes > 0 {
                    summed_bytes
                } else {
                    compute_folder_size_bytes(&root_dir)
                };
                let folder_id = format!(
                    "folder-{}",
                    &nexsend_core::crypto::compute_blake3_hex(
                        root_dir.to_string_lossy().as_bytes()
                    )[..16]
                );
                out.push(BrowserSharedItem {
                    item_id: folder_id,
                    display_name: folder_name,
                    local_path: root_dir.to_string_lossy().to_string(),
                    size_bytes,
                    mime_type: "application/zip".to_string(),
                    is_folder: true,
                });
            }
            out
        })
        .await
        .map_err(|e| e.to_string())?;

        let now = now_ms();
        for item in shared_items {
            let _ = self
                .core
                .dispatch(CoreCommand::AddBrowserSharedItem { item }, now);
        }
        self.schedule_debounced_save();
        Ok(self.snapshot_with_qr())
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

    /// Returns all currently staged local disk file paths in `staged_send_items` queue order.
    pub fn current_staged_disk_paths(&self) -> Vec<String> {
        let snap = self.visible_state();
        let map = self.staged_paths.lock().unwrap_or_else(|e| e.into_inner());
        let mut out = Vec::new();
        let mut seen = BTreeSet::new();

        for item in &snap.staged_send_items {
            let candidate = map
                .get(&item.file_id)
                .cloned()
                .unwrap_or_else(|| PathBuf::from(&item.file_id));
            if candidate.exists() && seen.insert(candidate.clone()) {
                out.push(candidate.to_string_lossy().to_string());
            }
        }
        out
    }

    /// Records the BLAKE3 digest of an incoming or explicitly written clipboard text so the
    /// background poller never echoes remote `clipboard_synced` writes back out.
    pub fn mark_incoming_clipboard_digest(&self, text: &str) {
        let digest = nexsend_core::crypto::compute_blake3_hex(text.as_bytes());
        *self
            .last_clipboard_blake3
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = Some(digest);
    }

    /// Returns `true` when at least one `TrustLevel::MyDevice` peer is paired or live nearby.
    pub fn has_my_device_peer(snap: &CoreStateSnapshot) -> bool {
        snap.trusted_devices
            .iter()
            .any(|r| r.trust_level == nexsend_core::crypto::TrustLevel::MyDevice)
            || snap
                .nearby_devices
                .iter()
                .any(|d| d.trust_level == nexsend_core::crypto::TrustLevel::MyDevice)
    }

    /// Evaluates polled OS clipboard text, returning a `push_clipboard_to_my_devices` JSON command
    /// ONLY when `enable_clipboard_sync` is opted in, at least one `MyDevice` peer exists, and
    /// the BLAKE3 digest differs from the last seen/received clipboard payload.
    pub fn evaluate_clipboard_poll_text(&self, text: &str) -> Option<serde_json::Value> {
        if text.trim().is_empty() {
            return None;
        }
        let snap = self.core.state_snapshot(now_ms());
        if !snap.settings.enable_clipboard_sync || !Self::has_my_device_peer(&snap) {
            return None;
        }
        let digest = nexsend_core::crypto::compute_blake3_hex(text.as_bytes());
        {
            let mut guard = self
                .last_clipboard_blake3
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if guard.as_deref() == Some(digest.as_str()) {
                return None;
            }
            *guard = Some(digest);
        }
        Some(serde_json::json!({
            "command": "push_clipboard_to_my_devices",
            "text_content": text,
        }))
    }

    /// Unified JSON command executor used by `cmd_dispatch`, Offline Queue, and Clipboard Sync.
    pub async fn execute_json_command(&self, command: serde_json::Value) -> Result<(), String> {
        let cmd_tag = command
            .get("command")
            .and_then(|v| v.as_str())
            .unwrap_or("");

        if cmd_tag == "respond_to_incoming_transfer_with_options" {
            if let Some(custom_dir) = command
                .get("override_save_dir")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(PathBuf::from)
            {
                self.record_user_approved_paths(std::iter::once(custom_dir));
            }
        } else if cmd_tag == "sync_folder_delta" {
            if let Some(folder_dir) = command
                .get("folder_path")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(PathBuf::from)
            {
                self.record_user_approved_paths(std::iter::once(folder_dir));
            }
        }

        // If `set_clipboard_sync_enabled` is dispatched before/without a dedicated enum variant,
        // synchronize `settings.enable_clipboard_sync` cleanly.
        if cmd_tag == "set_clipboard_sync_enabled"
            && serde_json::from_value::<CoreCommand>(command.clone()).is_err()
        {
            let enabled = command
                .get("enabled")
                .and_then(|v| v.as_bool())
                .ok_or_else(|| "Missing boolean 'enabled' field.".to_string())?;
            let mut settings = self.core.state_snapshot(now_ms()).settings;
            settings.enable_clipboard_sync = enabled;
            return self.dispatch(CoreCommand::UpdateSettings { settings });
        }

        let Some(parsed) = parse_or_adapt_core_command(command)? else {
            return Ok(());
        };

        if let CoreCommand::ConnectByManualCode { ref code } = parsed {
            let udp_node = {
                let rt_guard = self.runtime.lock().await;
                rt_guard.as_ref().map(|rt| rt.udp_node())
            };
            let events = UdpDiscoveryNode::connect_by_manual_code_with_probe(
                &self.core,
                udp_node.as_deref(),
                code,
                now_ms,
            )
            .await
            .map_err(|e| e.user_message())?;
            if let Some(ref node) = udp_node {
                probe_resolved_events(node, &self.core, &events).await;
            }
            self.save_state();
            return Ok(());
        }

        let is_add_manual = matches!(parsed, CoreCommand::AddManualPeer { .. });
        self.dispatch(parsed)?;
        if is_add_manual {
            let udp_node = {
                let rt_guard = self.runtime.lock().await;
                rt_guard.as_ref().map(|rt| rt.udp_node())
            };
            if let Some(node) = udp_node {
                node.probe_local_subnets_for_core(&self.core).await;
            }
        }
        Ok(())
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
        self.save_state();
        Ok(done)
    }

    pub fn firewall_remediation_command(executable_path: &str) -> String {
        if cfg!(target_os = "windows") {
            firewall::allow_commands("netsh", executable_path, false)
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

// ============================================================================
// Native GetAdaptersAddresses (Windows) & Network Interface Detection
// ============================================================================

#[cfg(target_os = "windows")]
unsafe fn pwstr_to_string(ptr: *const u16) -> String {
    if ptr.is_null() {
        return String::new();
    }
    let mut len = 0usize;
    while len < 512 && *ptr.add(len) != 0 {
        len += 1;
    }
    String::from_utf16_lossy(std::slice::from_raw_parts(ptr, len))
}

#[cfg(target_os = "windows")]
fn is_windows_vpn_description(friendly: &str, description: &str) -> bool {
    let combined = format!(
        "{} {}",
        friendly.to_ascii_lowercase(),
        description.to_ascii_lowercase()
    );
    const VPN_TOKENS: &[&str] = &[
        "wireguard",
        "wintun",
        "tailscale",
        "zerotier",
        "tap-windows",
        "tap-win32",
        "openvpn",
        "protonvpn",
        "nordlynx",
        "cisco anyconnect",
        "fortinet",
        "pangp",
        "hyper-v",
        "vethernet",
        "vmware",
        "virtualbox",
        "wsl",
    ];
    VPN_TOKENS.iter().any(|tok| combined.contains(tok))
}

/// Enumerates detected local IPv4 network interfaces with VPN/tunnel metadata
/// (using native `GetAdaptersAddresses` on Windows — locale-independent, zero child processes).
pub fn detect_network_interfaces() -> Vec<NetworkInterfaceInfo> {
    let mut interfaces = Vec::new();
    let mut seen_ips = BTreeSet::new();

    #[cfg(target_os = "windows")]
    {
        use windows_sys::Win32::Foundation::ERROR_BUFFER_OVERFLOW;
        use windows_sys::Win32::NetworkManagement::IpHelper::{
            GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER, GAA_FLAG_SKIP_MULTICAST, IF_TYPE_PPP,
            IF_TYPE_SOFTWARE_LOOPBACK, IF_TYPE_TUNNEL, IF_TYPE_WWANPP, IF_TYPE_WWANPP2,
            IP_ADAPTER_UNICAST_ADDRESS_LH,
        };
        use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};

        const IF_OPER_STATUS_UP: i32 = 1;

        #[repr(C)]
        struct IpAdapterAddressesHead {
            alignment: u64,
            next: *mut IpAdapterAddressesHead,
            adapter_name: *mut u8,
            first_unicast_address: *mut IP_ADAPTER_UNICAST_ADDRESS_LH,
            first_anycast_address: *mut core::ffi::c_void,
            first_multicast_address: *mut core::ffi::c_void,
            first_dns_server_address: *mut core::ffi::c_void,
            dns_suffix: *mut u16,
            description: *mut u16,
            friendly_name: *mut u16,
            physical_address: [u8; 8],
            physical_address_length: u32,
            flags: u32,
            mtu: u32,
            if_type: u32,
            oper_status: i32,
        }

        #[link(name = "iphlpapi")]
        extern "system" {
            fn GetAdaptersAddresses(
                family: u32,
                flags: u32,
                reserved: *const core::ffi::c_void,
                adapter_addresses: *mut IpAdapterAddressesHead,
                size_pointer: *mut u32,
            ) -> u32;
        }

        let flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
        let mut buf_len: u32 = 32 * 1024;
        // u64-aligned backing buffer for IP_ADAPTER_ADDRESSES_LH linked list
        let mut buf: Vec<u64> = vec![0u64; (buf_len as usize).div_ceil(8)];

        let mut ret = unsafe {
            GetAdaptersAddresses(
                AF_INET as u32,
                flags,
                std::ptr::null(),
                buf.as_mut_ptr() as *mut IpAdapterAddressesHead,
                &mut buf_len,
            )
        };
        if ret == ERROR_BUFFER_OVERFLOW && buf_len <= 512 * 1024 {
            buf.resize((buf_len as usize).div_ceil(8), 0);
            ret = unsafe {
                GetAdaptersAddresses(
                    AF_INET as u32,
                    flags,
                    std::ptr::null(),
                    buf.as_mut_ptr() as *mut IpAdapterAddressesHead,
                    &mut buf_len,
                )
            };
        }

        if ret == 0 {
            let mut cur = buf.as_ptr() as *const IpAdapterAddressesHead;
            while !cur.is_null() {
                let adapter = unsafe { &*cur };
                let friendly = unsafe { pwstr_to_string(adapter.friendly_name) };
                let description = unsafe { pwstr_to_string(adapter.description) };
                let is_up = adapter.oper_status == IF_OPER_STATUS_UP;
                let if_loopback = adapter.if_type == IF_TYPE_SOFTWARE_LOOPBACK;
                let if_tunnel =
                    adapter.if_type == IF_TYPE_TUNNEL || adapter.if_type == IF_TYPE_PPP;

                let mut ua_ptr = adapter.first_unicast_address;
                while !ua_ptr.is_null() {
                    let ua = unsafe { &*ua_ptr };
                    let sa_ptr = ua.Address.lpSockaddr;
                    if !sa_ptr.is_null() && unsafe { (*sa_ptr).sa_family } == AF_INET {
                        let sin = unsafe { &*(sa_ptr as *const SOCKADDR_IN) };
                        let octets = unsafe { sin.sin_addr.S_un.S_un_b };
                        let ip = Ipv4Addr::new(octets.s_b1, octets.s_b2, octets.s_b3, octets.s_b4);
                        let ip_str = ip.to_string();
                        if !ip.is_link_local() && seen_ips.insert(ip_str.clone()) {
                            let is_loopback = if_loopback || ip.is_loopback();
                            let base_info = NetworkInterfaceInfo {
                                name: {
                                    let name = if friendly.is_empty() { &description } else { &friendly };
                                    if matches!(adapter.if_type, IF_TYPE_WWANPP | IF_TYPE_WWANPP2) {
                                        nexsend_core::net_discovery::mobile_adapter_name(name)
                                    } else {
                                        name.clone()
                                    }
                                },
                                ip_address: ip_str,
                                is_loopback,
                                is_up,
                                is_vpn_or_tunnel: false,
                            };
                            let is_vpn = !is_loopback
                                && (if_tunnel
                                    || is_windows_vpn_description(&friendly, &description)
                                    || !is_safe_local_interface(&base_info));
                            interfaces.push(NetworkInterfaceInfo {
                                is_vpn_or_tunnel: is_vpn,
                                ..base_info
                            });
                        }
                    }
                    ua_ptr = ua.Next;
                }
                cur = adapter.next;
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
                                is_vpn_or_tunnel: !ip.is_loopback()
                                    && !is_safe_local_interface(&info),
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
                                is_vpn_or_tunnel: !ip.is_loopback()
                                    && !is_safe_local_interface(&info),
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

// ============================================================================
// Security Validators
// ============================================================================

/// Strictly validates external HTTP/HTTPS URLs before opening in the OS default browser.
pub fn validate_external_http_url(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.len() < 8 || trimmed.len() > 2048 {
        return Err("Invalid URL length.".to_string());
    }
    if !(trimmed.starts_with("http://") || trimmed.starts_with("https://")) {
        return Err("Only http:// and https:// URLs can be opened externally.".to_string());
    }
    if trimmed.chars().any(|c| {
        c.is_control()
            || c.is_whitespace()
            || matches!(c, '"' | '\'' | '`' | '<' | '>' | '\\')
    }) {
        return Err("URL contains unsafe control or quote characters.".to_string());
    }
    let after_scheme = trimmed
        .strip_prefix("https://")
        .or_else(|| trimmed.strip_prefix("http://"))
        .unwrap_or("");
    if after_scheme.is_empty() || after_scheme.starts_with('/') {
        return Err("URL is missing a hostname.".to_string());
    }
    Ok(trimmed.to_string())
}

fn is_protected_system_or_appdata_path(state: &DesktopShellState, canon: &Path) -> bool {
    if let Some(ref data_dir) = state.data_dir {
        if let Ok(data_canon) = std::fs::canonicalize(data_dir) {
            for internal in [
                "nexsend-state.json",
                "nexsend-identity.dpapi",
                "nexsend-ipc.lock",
                "vault",
                "trash",
                ".nexsend-trash",
            ] {
                let p = data_canon.join(internal);
                if canon == p || canon.starts_with(&p) {
                    return true;
                }
            }
        }
    }

    #[cfg(windows)]
    {
        let raw = canon.to_string_lossy();
        let clean = raw.strip_prefix(r"\\?\").unwrap_or(&raw).to_ascii_lowercase();
        for sys_prefix in [
            "c:\\windows",
            "c:\\program files",
            "c:\\program files (x86)",
            "c:\\programdata\\microsoft",
        ] {
            if clean == sys_prefix || clean.starts_with(&format!("{sys_prefix}\\")) {
                return true;
            }
        }
    }

    #[cfg(not(windows))]
    {
        for sys_prefix in ["/etc", "/bin", "/sbin", "/usr", "/boot", "/proc", "/sys", "/dev"] {
            if canon == Path::new(sys_prefix) || canon.starts_with(sys_prefix) {
                return true;
            }
        }
    }

    false
}

/// Enforces strict target allowlisting for `cmd_open_file`, `cmd_reveal_in_folder`,
/// `cmd_vault_lock`, and `cmd_trash_move`.
pub fn verify_allowed_desktop_file_target(
    state: &DesktopShellState,
    path: &str,
    allow_directory: bool,
) -> Result<PathBuf, String> {
    let trimmed = path.trim();
    if trimmed.is_empty() {
        return Err("Target path cannot be empty.".to_string());
    }
    let target = PathBuf::from(trimmed);
    let meta = std::fs::symlink_metadata(&target)
        .map_err(|_| "File could not be found on disk.".to_string())?;
    if meta.file_type().is_symlink() {
        return Err("Symbolic links are rejected for security.".to_string());
    }
    if meta.is_dir() && !allow_directory {
        return Err("Only regular files are allowed for this action.".to_string());
    }

    let target_canon = std::fs::canonicalize(&target)
        .map_err(|_| "File could not be accessed on disk.".to_string())?;

    if is_protected_system_or_appdata_path(state, &target_canon) {
        return Err("Access denied: protected system or NexSend internal state path.".to_string());
    }

    let dl = state.current_download_dir();
    let dl_canon = std::fs::canonicalize(&dl).ok();
    let in_downloads = dl_canon
        .as_ref()
        .map(|base| target_canon.starts_with(base) && &target_canon != base)
        .unwrap_or(false);

    let in_staged = {
        let map = state.staged_paths.lock().unwrap_or_else(|e| e.into_inner());
        map.values().any(|p| {
            p == &target
                || std::fs::canonicalize(p)
                    .map(|c| c == target_canon)
                    .unwrap_or(false)
        })
    };

    let in_user_picked = {
        let picked = state
            .approved_user_paths
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        picked.contains(&target_canon) || picked.contains(&target)
    };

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

    if !in_downloads && !in_staged && !in_user_picked && !in_history {
        return Err(
            "Only files inside the NexSend Downloads folder, user-staged items, or transfer history are allowed."
                .to_string(),
        );
    }
    Ok(target_canon)
}

// ============================================================================
// Tauri IPC Commands
// ============================================================================

#[tauri::command]
fn cmd_get_snapshot(state: tauri::State<'_, Arc<DesktopShellState>>) -> SnapshotWithQr {
    state.snapshot_with_qr()
}

fn parse_or_adapt_core_command(raw: serde_json::Value) -> Result<Option<CoreCommand>, String> {
    if let Ok(cmd) = serde_json::from_value::<CoreCommand>(raw.clone()) {
        return Ok(Some(cmd));
    }
    let cmd_tag = raw
        .get("command")
        .and_then(|v| v.as_str())
        .unwrap_or("");

    if cmd_tag == "respond_to_incoming_transfer_with_options" {
        let mut alt = raw.clone();
        if let Some(obj) = alt.as_object_mut() {
            if let Some(dec) = obj.get("decision").and_then(|d| d.as_str()) {
                let swapped = match dec {
                    "AlwaysAcceptFromPeer" => "AlwaysAcceptFromDevice",
                    "AlwaysAcceptFromDevice" => "AlwaysAcceptFromPeer",
                    other => other,
                };
                obj.insert(
                    "decision".to_string(),
                    serde_json::Value::String(swapped.to_string()),
                );
            }
        }
        if let Ok(cmd) = serde_json::from_value::<CoreCommand>(alt) {
            return Ok(Some(cmd));
        }

        let transfer_id = raw
            .get("transfer_id")
            .and_then(|v| v.as_str())
            .ok_or_else(|| "Missing transfer_id".to_string())?
            .to_string();
        let decision_str = raw
            .get("decision")
            .and_then(|v| v.as_str())
            .unwrap_or("Decline");
        let decision = match decision_str {
            "Accept" => nexsend_core::protocol::ReceiverDecisionChoice::Accept,
            "AlwaysAcceptFromPeer" | "AlwaysAcceptFromDevice" => {
                nexsend_core::protocol::ReceiverDecisionChoice::AlwaysAcceptFromDevice
            }
            _ => nexsend_core::protocol::ReceiverDecisionChoice::Decline,
        };
        return Ok(Some(CoreCommand::RespondToIncomingTransfer {
            transfer_id,
            decision,
        }));
    }

    if cmd_tag == "reorder_queued_transfer" {
        return Ok(None);
    }

    match cmd_tag {
        "set_clipboard_sync_enabled" => {
            let _enabled = raw
                .get("enabled")
                .and_then(|v| v.as_bool())
                .ok_or_else(|| "Missing boolean 'enabled' field.".to_string())?;
            return Ok(None);
        }
        "push_clipboard_to_my_devices" => {
            let _text = raw
                .get("text_content")
                .and_then(|v| v.as_str())
                .ok_or_else(|| "Missing 'text_content' field.".to_string())?;
            return Ok(None);
        }
        "sync_folder_delta" => {
            let target = raw
                .get("target_device_id")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .ok_or_else(|| "Missing 'target_device_id' field.".to_string())?;
            let folder = raw
                .get("folder_path")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .ok_or_else(|| "Missing 'folder_path' field.".to_string())?;
            let _ = (target, folder);
            return Ok(None);
        }
        "queue_for_offline_peer" => {
            let _target = raw
                .get("target_device_id")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .ok_or_else(|| "Missing 'target_device_id' field.".to_string())?;
            let _paths = raw
                .get("paths")
                .and_then(|v| v.as_array())
                .ok_or_else(|| "Missing 'paths' array.".to_string())?;
            return Ok(None);
        }
        _ => {}
    }

    serde_json::from_value::<CoreCommand>(raw)
        .map(Some)
        .map_err(|e| format!("Invalid command payload: {e}"))
}

#[tauri::command]
async fn cmd_dispatch(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    command: serde_json::Value,
) -> Result<SnapshotWithQr, String> {
    state.require_user_authorized_command_paths(&command)?;
    state.execute_json_command(command).await?;
    Ok(state.snapshot_with_qr())
}

#[tauri::command]
fn cmd_get_staged_paths(state: tauri::State<'_, Arc<DesktopShellState>>) -> Vec<String> {
    state.current_staged_disk_paths()
}

#[tauri::command]
async fn cmd_queue_for_offline_peer(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    target_device_id: String,
    paths: Option<Vec<String>>,
) -> Result<SnapshotWithQr, String> {
    let target = target_device_id.trim();
    if target.is_empty() {
        return Err("Target device ID cannot be empty.".to_string());
    }
    if let Some(ref provided) = paths {
        state.require_user_authorized_inputs(provided)?;
    }
    let resolved_paths: Vec<String> = match paths {
        Some(ref provided) if !provided.is_empty() => state
            .resolve_staged_or_disk_paths(provided)?
            .into_iter()
            .map(|p| p.to_string_lossy().to_string())
            .collect(),
        _ => state.current_staged_disk_paths(),
    };
    if resolved_paths.is_empty() {
        return Err(
            "Stage at least one file or folder before queuing for an offline device.".to_string(),
        );
    }
    state
        .execute_json_command(serde_json::json!({
            "command": "queue_for_offline_peer",
            "target_device_id": target,
            "paths": resolved_paths,
        }))
        .await?;
    // The delivery keeps the paths itself, so the files are no longer waiting in the queue.
    state.unstage_disk_paths(&resolved_paths);
    Ok(state.snapshot_with_qr())
}

#[tauri::command]
async fn cmd_write_clipboard_text(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    text: String,
) -> Result<(), String> {
    state.mark_incoming_clipboard_digest(&text);
    tokio::task::spawn_blocking(move || write_os_clipboard_text(&text))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn cmd_push_clipboard_now(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<SnapshotWithQr, String> {
    let maybe_text = tokio::task::spawn_blocking(read_os_clipboard_text_only)
        .await
        .map_err(|e| e.to_string())??;
    let Some(text) = maybe_text.filter(|t| !t.trim().is_empty()) else {
        return Err("Clipboard does not currently contain text to push.".to_string());
    };
    state.mark_incoming_clipboard_digest(&text);
    state
        .execute_json_command(serde_json::json!({
            "command": "push_clipboard_to_my_devices",
            "text_content": text,
        }))
        .await?;
    Ok(state.snapshot_with_qr())
}

#[tauri::command]
fn cmd_update_relay_config(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    enable_internet_relay_opt_in: bool,
    relay_server_url: String,
) -> Result<SnapshotWithQr, String> {
    let mut settings = state.core.state_snapshot(now_ms()).settings;
    settings.enable_internet_relay_opt_in = enable_internet_relay_opt_in;
    settings.relay_server_url = relay_server_url.trim().to_string();
    state.dispatch(CoreCommand::UpdateSettings { settings })?;
    Ok(state.snapshot_with_qr())
}

#[tauri::command]
fn cmd_set_localsend_compat(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    enabled: bool,
) -> Result<SnapshotWithQr, String> {
    let current_pin = state.core.state_snapshot(now_ms()).settings.localsend_pin;
    state.dispatch(CoreCommand::SetLocalSendCompat {
        enabled,
        pin: current_pin,
    })?;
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
    let _ = state.dispatch(CoreCommand::ScanCompatPeers);
    Ok(true)
}

#[tauri::command]
async fn cmd_pick_paths(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    pick_folder: bool,
) -> Result<Vec<String>, String> {
    let picked = tokio::task::spawn_blocking(move || pick_paths_native(pick_folder))
        .await
        .map_err(|e| e.to_string())?;
    state.record_user_approved_paths(picked.iter().map(PathBuf::from));
    Ok(picked)
}

#[tauri::command]
async fn cmd_stage_paths(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    paths: Vec<String>,
    share_to_web: Option<bool>,
) -> Result<SnapshotWithQr, String> {
    state.require_user_authorized_inputs(&paths)?;
    let pb: Vec<PathBuf> = paths.into_iter().map(PathBuf::from).collect();
    state
        .inner()
        .stage_paths_internal(pb, share_to_web.unwrap_or(false))
        .await
}

#[tauri::command]
async fn cmd_share_staged_to_web(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<SnapshotWithQr, String> {
    state.inner().share_staged_to_web_internal().await
}

#[tauri::command]
async fn cmd_paste_clipboard(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<PasteClipboardResponse, String> {
    let payload = tokio::task::spawn_blocking(read_os_clipboard)
        .await
        .map_err(|e| e.to_string())??;

    match payload {
        ClipboardPastePayload::Files { paths } => {
            let pb: Vec<PathBuf> = paths.iter().map(PathBuf::from).collect();
            let snap = state.inner().stage_paths_internal(pb, false).await?;
            Ok(PasteClipboardResponse {
                kind: "files".to_string(),
                paths,
                text: None,
                snapshot: Some(snap),
            })
        }
        ClipboardPastePayload::Image { path } => {
            let pb = vec![PathBuf::from(&path)];
            let snap = state.inner().stage_paths_internal(pb, false).await?;
            Ok(PasteClipboardResponse {
                kind: "image".to_string(),
                paths: vec![path],
                text: None,
                snapshot: Some(snap),
            })
        }
        ClipboardPastePayload::Text { text } => Ok(PasteClipboardResponse {
            kind: "text".to_string(),
            paths: Vec::new(),
            text: Some(text),
            snapshot: None,
        }),
        ClipboardPastePayload::Empty => Ok(PasteClipboardResponse {
            kind: "empty".to_string(),
            paths: Vec::new(),
            text: None,
            snapshot: None,
        }),
    }
}

#[tauri::command]
async fn cmd_send_files(
    app: tauri::AppHandle,
    state: tauri::State<'_, Arc<DesktopShellState>>,
    target_device_id: String,
    paths: Vec<String>,
) -> Result<TransferStartReceipt, String> {
    state.require_user_authorized_inputs(&paths)?;
    let (peer, target) = resolve_peer_target(&state.core, &target_device_id)?;
    let (specs, total_bytes) = state.resolve_staged_or_scan_specs(&paths).await?;
    let transfer_id = state.core.next_transfer_id("tx", now_ms());
    let peer_name = peer.profile.display_name.clone();
    let addr = target
        .socket_addr()
        .unwrap_or_else(|_| SocketAddr::from(([0, 0, 0, 0], 0)));

    state.record_outgoing_transfer_specs(
        &transfer_id,
        &target_device_id,
        &peer_name,
        addr,
        &specs,
        total_bytes,
    );
    state.claim_staged_files(&transfer_id, &specs);

    let shell = state.inner().clone();
    let tid = transfer_id.clone();
    let dev_id_opt = Some(target_device_id);
    tokio::spawn(async move {
        let result = shell
            .send_with_bounded_reconnect_retry(tid.clone(), dev_id_opt, addr, specs)
            .await;
        shell.settle_sent_files(&tid, result.is_ok());
        let _ = app.emit("nexsend-resync", 0u64);
        if let Err(err) = result {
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
        } else {
            shell.schedule_debounced_save();
        }
    });

    Ok(TransferStartReceipt {
        transfer_id,
        total_bytes,
        peer_name,
    })
}

#[tauri::command]
async fn cmd_retry_transfer(
    app: tauri::AppHandle,
    state: tauri::State<'_, Arc<DesktopShellState>>,
    transfer_id: String,
) -> Result<TransferStartReceipt, String> {
    let plan = state.resolve_retry_plan(&transfer_id)?;
    let total_bytes = plan.total_bytes;
    let peer_name = plan.peer_name.clone();

    state.claim_staged_files(&transfer_id, &plan.specs);

    let shell = state.inner().clone();
    let tid = transfer_id.clone();
    tokio::spawn(async move {
        let result = shell
            .send_with_bounded_reconnect_retry(
                tid.clone(),
                plan.target_device_id,
                plan.target_addr,
                plan.specs,
            )
            .await;
        shell.settle_sent_files(&tid, result.is_ok());
        let _ = app.emit("nexsend-resync", 0u64);
        if let Err(err) = result {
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
        } else {
            shell.schedule_debounced_save();
        }
    });

    Ok(TransferStartReceipt {
        transfer_id,
        total_bytes,
        peer_name,
    })
}

#[tauri::command]
async fn cmd_clean_temp_files(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<TempCleanupResult, String> {
    let dl = state.current_download_dir();
    let data_dir = state.data_dir.clone();
    let snap = state.core.state_snapshot(now_ms());
    let active_ids: BTreeSet<String> = snap
        .active_transfers
        .into_iter()
        .filter(|t| {
            matches!(
                t.status,
                TransferStatus::InProgress
                    | TransferStatus::Paused
                    | TransferStatus::Queued
                    | TransferStatus::AwaitingReceiverApproval
                    | TransferStatus::VerifyingIntegrity
            )
        })
        .map(|t| t.transfer_id)
        .collect();
    let protected_paths: BTreeSet<PathBuf> = state
        .staged_paths
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .values()
        .cloned()
        .collect();

    tokio::task::spawn_blocking(move || {
        clean_desktop_temp_files(
            &dl,
            data_dir.as_deref(),
            None,
            &active_ids,
            &protected_paths,
        )
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_read_image_preview(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    path: String,
) -> Result<Option<String>, String> {
    let target_canon = verify_allowed_desktop_file_target(&state, &path, false)?;
    tokio::task::spawn_blocking(move || read_image_preview_data_url(&target_canon))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_send_text(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    target_device_id: String,
    text: String,
) -> Result<TransferStartReceipt, String> {
    let (_peer, target) = resolve_peer_target(&state.core, &target_device_id)?;
    let tx_id = state.core.next_transfer_id("tx-txt", now_ms());
    let done = ProtocolRegistry::with_default_adapters()
        .send_text_to_target(&state.core, &target, &tx_id, &text)
        .await
        .map_err(|e| e.user_message())?;
    let receipt = TransferStartReceipt {
        transfer_id: done.transfer_id,
        total_bytes: done.total_bytes,
        peer_name: done.peer_profile.display_name,
    };
    state.inner().schedule_debounced_save();
    Ok(receipt)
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
    let data_dir = state.data_dir.clone();
    tokio::task::spawn_blocking(move || {
        analyze_desktop_storage_with_data_dir(&dl, data_dir.as_deref())
    })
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
    // Argon2id takes a noticeable fraction of a second by design, so the unlock stays on the
    // blocking pool. The passcode copy owned by this command is wiped once it has been used.
    tokio::task::spawn_blocking(move || {
        let mut pin = pin;
        let unlocked = vault
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .setup_or_unlock(&pin);
        zeroize::Zeroize::zeroize(&mut pin);
        unlocked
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
    let target_canon = verify_allowed_desktop_file_target(&state, &path, false)?;
    let vault = state.vault.clone();
    tokio::task::spawn_blocking(move || {
        vault
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .lock_file(&target_canon)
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
    let target_canon = verify_allowed_desktop_file_target(&state, &path, true)?;
    let trash = state.trash.clone();
    tokio::task::spawn_blocking(move || trash.move_to_trash(&target_canon))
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

/// Whether the system firewall keeps other devices from reaching this computer right now.
#[tauri::command]
async fn cmd_firewall_blocked(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<bool, String> {
    let settings = state.core.state_snapshot(now_ms()).settings;
    tokio::task::spawn_blocking(move || {
        firewall::blocks_other_devices(settings.discovery_port, settings.transfer_port)
    })
    .await
    .map_err(|e| e.to_string())
}

/// Opens the Windows permission window and, if the user agrees, adds the firewall rule.
#[tauri::command]
async fn cmd_firewall_allow(
    state: tauri::State<'_, Arc<DesktopShellState>>,
) -> Result<(), String> {
    let settings = state.core.state_snapshot(now_ms()).settings;
    tokio::task::spawn_blocking(move || {
        firewall::allow_other_devices(settings.discovery_port, settings.transfer_port)
    })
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

#[tauri::command]
fn cmd_open_external_url(url: String) -> Result<(), String> {
    let safe_url = validate_external_http_url(&url)?;

    #[cfg(target_os = "windows")]
    {
        use std::os::windows::ffi::OsStrExt;
        use windows_sys::Win32::UI::Shell::ShellExecuteW;

        let verb: Vec<u16> = std::ffi::OsStr::new("open")
            .encode_wide()
            .chain(std::iter::once(0))
            .collect();
        let target_w: Vec<u16> = std::ffi::OsStr::new(&safe_url)
            .encode_wide()
            .chain(std::iter::once(0))
            .collect();
        let res = unsafe {
            ShellExecuteW(
                std::ptr::null_mut(),
                verb.as_ptr(),
                target_w.as_ptr(),
                std::ptr::null(),
                std::ptr::null(),
                1, // SW_SHOWNORMAL
            )
        };
        if (res as isize) <= 32 {
            return Err("Failed to launch default browser for URL.".to_string());
        }
        Ok(())
    }

    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open")
            .arg(&safe_url)
            .spawn()
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    {
        std::process::Command::new("xdg-open")
            .arg(&safe_url)
            .spawn()
            .map_err(|e| e.to_string())?;
        Ok(())
    }
}

#[tauri::command]
fn cmd_open_file(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    path: String,
) -> Result<(), String> {
    let target_canon = verify_allowed_desktop_file_target(&state, &path, false)?;
    let canon_str = target_canon.to_string_lossy();
    if is_executable_or_risky(&path) || is_executable_or_risky(&canon_str) {
        let _ = reveal_path_in_os_shell(&target_canon);
        return Err(
            "Direct execution of executable or installer files is blocked for your safety. The file was revealed in your file manager so you can inspect it first."
                .to_string(),
        );
    }
    open_path_in_os_shell(&target_canon)
}

#[tauri::command]
fn cmd_reveal_in_folder(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    path: String,
) -> Result<(), String> {
    let target_canon = verify_allowed_desktop_file_target(&state, &path, true)?;
    reveal_path_in_os_shell(&target_canon)
}

#[tauri::command]
async fn cmd_get_autostart() -> Result<AutostartStatus, String> {
    tokio::task::spawn_blocking(get_os_autostart)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn cmd_set_autostart(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    enabled: bool,
    minimized: bool,
) -> Result<AutostartStatus, String> {
    let exe = std::env::current_exe().map_err(|e| format!("Could not resolve app binary: {e}"))?;
    let status = tokio::task::spawn_blocking(move || set_os_autostart(enabled, minimized, &exe))
        .await
        .map_err(|e| e.to_string())??;

    let mut settings = state.core.state_snapshot(now_ms()).settings;
    if settings.launch_minimized != minimized {
        settings.launch_minimized = minimized;
        let _ = state.dispatch(CoreCommand::UpdateSettings { settings });
    }
    Ok(status)
}

fn reveal_path_in_os_shell(path: &Path) -> Result<(), String> {
    #[cfg(target_os = "windows")]
    {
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
    state.require_authorized_download_dir(&save_rules.default_download_dir)?;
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

/// Changes the options that belong to the desktop window and to unattended receiving. A field that
/// is left out keeps its value.
#[tauri::command]
fn cmd_update_desktop_options(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    enable_notifications: Option<bool>,
    close_to_tray: Option<bool>,
    auto_accept_max_size_mb: Option<u64>,
) -> Result<SnapshotWithQr, String> {
    let mut settings = state.core.state_snapshot(now_ms()).settings;
    if let Some(enabled) = enable_notifications {
        settings.enable_notifications = enabled;
    }
    if let Some(enabled) = close_to_tray {
        settings.close_to_tray = enabled;
    }
    if let Some(limit) = auto_accept_max_size_mb {
        settings.auto_accept_max_size_mb = limit;
    }
    state.dispatch(CoreCommand::UpdateSettings { settings })?;
    Ok(state.snapshot_with_qr())
}

#[tauri::command]
fn cmd_update_bandwidth_limits(
    state: tauri::State<'_, Arc<DesktopShellState>>,
    max_upload_bytes_per_sec: u64,
    max_download_bytes_per_sec: u64,
) -> Result<SnapshotWithQr, String> {
    let mut settings = state.core.state_snapshot(now_ms()).settings;
    settings.max_upload_bytes_per_sec = max_upload_bytes_per_sec;
    settings.max_download_bytes_per_sec = max_download_bytes_per_sec;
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
            .and_then(|sock| {
                sock.send_to(
                    b"NEXSEND_DIAG",
                    SocketAddr::from(([127, 0, 0, 1], discovery_port)),
                )
            })
            .is_ok();
        let multicast_receiving = interfaces.iter().any(|i| i.is_up && is_safe_local_interface(i))
            && udp_broadcast_receiving;
        let firewall_rule_installed =
            check_os_firewall_rule_installed(discovery_port, transfer_port);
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
        !firewall::blocks_other_devices(discovery_port, transfer_port)
    }
    #[cfg(target_os = "macos")]
    {
        let _ = (discovery_port, transfer_port);
        if let Ok(exe) = std::env::current_exe() {
            if let Ok(out) =
                std::process::Command::new("/usr/libexec/ApplicationFirewall/socketfilterfw")
                    .args(["--getglobalstate"])
                    .output()
            {
                let txt = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
                if txt.contains("disabled") {
                    return true;
                }
            }
            if let Ok(out) =
                std::process::Command::new("/usr/libexec/ApplicationFirewall/socketfilterfw")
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

/// Flushes `save_state()`, broadcasts UDP `Goodbye` via `shutdown_runtime().await` off the UI thread,
/// and exits the Tauri application cleanly without blocking the main message pump.
fn spawn_graceful_quit(app: tauri::AppHandle, shell: Arc<DesktopShellState>) {
    if shell
        .shutting_down
        .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
        .is_err()
    {
        return;
    }
    shell.allow_close_once.store(true, Ordering::SeqCst);
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.hide();
    }
    tauri::async_runtime::spawn(async move {
        let shell_for_save = shell.clone();
        let _ = tokio::task::spawn_blocking(move || {
            shell_for_save.save_state();
        })
        .await;
        let _ = tokio::time::timeout(Duration::from_millis(1500), shell.shutdown_runtime()).await;
        app.exit(0);
    });
}

#[tauri::command]
fn cmd_quit_app(app: tauri::AppHandle, state: tauri::State<'_, Arc<DesktopShellState>>) {
    spawn_graceful_quit(app, state.inner().clone());
}

fn resolve_peer_target(
    core: &NexSendCore,
    device_id: &str,
) -> Result<(DiscoveredDevice, PeerTransferTarget), String> {
    let peer = core
        .discovered_peer(device_id)
        .ok_or_else(|| format!("Device '{device_id}' is not currently reachable."))?;
    let target = ProtocolRegistry::with_default_adapters()
        .resolve_target_for_device(core, device_id)
        .map_err(|e| e.user_message())?;
    Ok((peer, target))
}

fn resolve_peer_socket_addr(
    core: &NexSendCore,
    device_id: &str,
) -> Result<(DiscoveredDevice, SocketAddr), String> {
    let (peer, target) = resolve_peer_target(core, device_id)?;
    let addr = target.socket_addr().map_err(|e| e.user_message())?;
    Ok((peer, addr))
}

fn parse_launch_cli_args<I>(args: I) -> (Vec<PathBuf>, bool)
where
    I: IntoIterator<Item = String>,
{
    let mut collect_all = false;
    let mut minimized = false;
    let mut paths = Vec::new();
    for arg in args {
        if arg == "--minimized" || arg == "--hidden" {
            minimized = true;
            continue;
        }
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
    (paths, minimized)
}

fn ipc_lock_path(data_dir: &Path) -> PathBuf {
    data_dir.join("nexsend-ipc.lock")
}

fn try_forward_to_running_instance(
    data_dir: &Path,
    paths: &[PathBuf],
    minimized: bool,
) -> bool {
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
        if minimized {
            payload.push_str("PING\n");
        } else {
            payload.push_str("FOCUS\n");
        }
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

/// Upper bound on one single-instance IPC message (token, command and forwarded paths).
const SINGLE_INSTANCE_IPC_MAX_BYTES: u64 = 8 * 1024 * 1024;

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
    if write_owner_only_file(&lock_file, format!("{port}:{token}").as_bytes()).is_err() {
        return None;
    }

    std::thread::spawn(move || {
        for incoming in listener.incoming() {
            let Ok(mut stream) = incoming else {
                break;
            };
            let _ = stream.set_read_timeout(Some(Duration::from_millis(1000)));
            let Ok(cloned) = stream.try_clone() else {
                continue;
            };
            // Any local process can connect to this loopback port. Cap what one connection may
            // send so an unauthenticated peer cannot make the app buffer without limit.
            let mut reader = BufReader::new(std::io::Read::take(cloned, SINGLE_INSTANCE_IPC_MAX_BYTES));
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

            if cmd != "PING" {
                if let Some(win) = app.get_webview_window("main") {
                    let _ = win.show();
                    let _ = win.unminimize();
                    let _ = win.set_focus();
                }
            }

            if !paths.is_empty() {
                let app_clone = app.clone();
                let shell_clone = shell.clone();
                tauri::async_runtime::spawn(async move {
                    if shell_clone
                        .stage_paths_internal(paths.clone(), false)
                        .await
                        .is_ok()
                    {
                        let path_strings: Vec<String> =
                            paths.iter().map(|p| p.to_string_lossy().to_string()).collect();
                        let _ = app_clone.emit("nexsend-launch-send", &path_strings);
                    }
                });
            }
        }
    });

    Some(lock_file)
}

/// Gives the window its own large icon, taken from this program file.
///
/// Tauri only sets the small one. Without the large one the taskbar falls back to the icon Windows
/// cached for this path, which may still be the icon of an earlier version.
#[cfg(windows)]
fn set_taskbar_icon(window: &tauri::WebviewWindow) {
    use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
    use windows_sys::Win32::UI::HiDpi::{GetDpiForWindow, GetSystemMetricsForDpi};
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        LoadImageW, SendMessageW, ICON_BIG, IMAGE_ICON, LR_DEFAULTCOLOR, SM_CXICON, WM_SETICON,
    };

    /// Resource id under which `tauri-build` stores `icons/icon.ico`.
    const PROGRAM_ICON_ID: usize = 32512;

    let Ok(hwnd) = window.hwnd() else {
        return;
    };
    let hwnd = hwnd.0 as windows_sys::Win32::Foundation::HWND;
    // SAFETY: `hwnd` is the live main window, and the icon is loaded once and kept for the whole
    // life of the process, as the window keeps using the handle.
    unsafe {
        let size = GetSystemMetricsForDpi(SM_CXICON, GetDpiForWindow(hwnd).max(96));
        let icon = LoadImageW(
            GetModuleHandleW(std::ptr::null()),
            PROGRAM_ICON_ID as *const u16,
            IMAGE_ICON,
            size,
            size,
            LR_DEFAULTCOLOR,
        );
        if !icon.is_null() {
            SendMessageW(hwnd, WM_SETICON, ICON_BIG as usize, icon as isize);
        }
    }
}

fn compute_tray_tooltip(snap: &CoreStateSnapshot) -> String {
    let pending_uploads = snap
        .browser_share
        .pending_uploads
        .iter()
        .filter(|u| u.approved.is_none())
        .count();
    let pending_visitors = snap
        .browser_share
        .pending_visitors
        .iter()
        .filter(|v| v.approved.is_none())
        .count();
    let pending_rx = snap
        .active_transfers
        .iter()
        .filter(|t| t.status == TransferStatus::AwaitingReceiverApproval)
        .count();
    let approvals = pending_uploads + pending_visitors + pending_rx;

    let active_xfers = snap
        .active_transfers
        .iter()
        .filter(|t| {
            matches!(
                t.status,
                TransferStatus::InProgress | TransferStatus::VerifyingIntegrity
            )
        })
        .count();

    if approvals > 0 {
        format!("NexSend — {approvals} approval(s) waiting")
    } else if active_xfers > 0 {
        format!("NexSend — {active_xfers} active transfer(s)")
    } else if snap.browser_share.status == BrowserShareStatus::Running {
        "NexSend — Web Share Live".to_string()
    } else {
        "NexSend — Encrypted Local Sharing".to_string()
    }
}

fn update_tray_tooltip(app: &tauri::AppHandle, shell: &DesktopShellState) {
    if let Some(tray) = app.tray_by_id("nexsend-tray") {
        let snap = shell.core.state_snapshot(now_ms());
        let tooltip = compute_tray_tooltip(&snap);
        let _ = tray.set_tooltip(Some(&tooltip));
    }
}

fn is_window_backgrounded(app: &tauri::AppHandle) -> bool {
    let Some(win) = app.get_webview_window("main") else {
        return true;
    };
    let visible = win.is_visible().unwrap_or(true);
    let minimized = win.is_minimized().unwrap_or(false);
    let focused = win.is_focused().unwrap_or(true);
    !visible || minimized || !focused
}

fn notification_summary_for_event(ev: &CoreEvent) -> Option<(String, String)> {
    match ev {
        CoreEvent::IncomingTransferRequest { sender, items, .. } => Some((
            "Incoming Transfer Request".to_string(),
            format!(
                "{} wants to send {} item(s)",
                sender.display_name,
                items.len()
            ),
        )),
        CoreEvent::SasPairingVerificationRequired { peer_profile, sas } => Some((
            "Verify Security Code".to_string(),
            format!(
                "Confirm pairing code {} for {}",
                sas.digits, peer_profile.display_name
            ),
        )),
        CoreEvent::LocalSendPinRequired {
            peer_display_name, ..
        } => Some((
            "LocalSend PIN Required".to_string(),
            format!(
                "Enter the PIN shown on {} to continue sending",
                peer_display_name
            ),
        )),
        CoreEvent::BrowserVisitorApprovalRequested { request } => Some((
            "Web Share Access Request".to_string(),
            format!("{} wants to open your Web Share portal", request.visitor_label),
        )),
        CoreEvent::BrowserUploadApprovalRequested { request } => Some((
            "Web Share Upload Request".to_string(),
            format!(
                "{} wants to upload {} file(s)",
                request.visitor_label,
                request.file_names.len()
            ),
        )),
        CoreEvent::TransferCompleted { history_entry, .. } => Some((
            "Transfer Complete".to_string(),
            format!(
                "{} item(s) completed with {}",
                history_entry.file_names.len().max(1),
                history_entry.peer_display_name
            ),
        )),
        _ => None,
    }
}

pub fn run() {
    let _ = tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("info")),
        )
        .with_target(false)
        .try_init();

    let (launch_send_paths, cli_minimized) = parse_launch_cli_args(std::env::args().skip(1));
    let data_dir = default_data_dir();

    if try_forward_to_running_instance(&data_dir, &launch_send_paths, cli_minimized) {
        return;
    }

    let local_ip = detect_local_ipv4();
    let fallback_name = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "NexSend Desktop".to_string());
    let shell = Arc::new(DesktopShellState::new_persistent(
        &data_dir,
        &fallback_name,
        &local_ip,
    ));
    if !launch_send_paths.is_empty() {
        *shell.launch_route.lock().unwrap_or_else(|e| e.into_inner()) = Some("transfer".to_string());
    }

    let start_minimized = launch_send_paths.is_empty()
        && (cli_minimized || shell.core.state_snapshot(now_ms()).settings.launch_minimized);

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

            #[cfg(windows)]
            if let Some(win) = app.get_webview_window("main") {
                set_taskbar_icon(&win);
            }

            if start_minimized {
                if let Some(win) = app.get_webview_window("main") {
                    let _ = win.hide();
                }
            }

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
                                let st = app_handle.state::<Arc<DesktopShellState>>().inner().clone();
                                spawn_graceful_quit(app_handle.clone(), st);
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

            update_tray_tooltip(&handle, &shell_bg);

            // Periodic background LAN interface refresh
            {
                let net_handle = handle.clone();
                let net_shell = shell_bg.clone();
                tauri::async_runtime::spawn(async move {
                    let mut last_ifaces: Vec<NetworkInterfaceInfo> = Vec::new();
                    let mut ticker = tokio::time::interval(NETWORK_REFRESH_INTERVAL);
                    loop {
                        ticker.tick().await;
                        if net_shell.shutting_down.load(Ordering::Relaxed) {
                            break;
                        }
                        let Ok(detected) =
                            tokio::task::spawn_blocking(detect_network_interfaces).await
                        else {
                            continue;
                        };
                        // An empty list counts too: the old address must not stay in the web link.
                        if detected != last_ifaces {
                            last_ifaces = detected.clone();
                            if let Ok(evs) = net_shell.core.dispatch(
                                CoreCommand::NotifyNetworkChanged {
                                    interfaces: detected,
                                },
                                now_ms(),
                            ) {
                                for ev in evs {
                                    let _ = net_handle.emit("nexsend-event", &ev);
                                }
                                update_tray_tooltip(&net_handle, &net_shell);
                            }
                        }
                    }
                });
            }

            // Lightweight 1.5s opt-in E2EE clipboard poller (active ONLY when
            // `enable_clipboard_sync == true` AND at least one `MyDevice` peer exists).
            {
                let clip_shell = shell_bg.clone();
                tauri::async_runtime::spawn(async move {
                    let mut ticker = tokio::time::interval(CLIPBOARD_SYNC_POLL_INTERVAL);
                    let mut was_active = false;
                    loop {
                        ticker.tick().await;
                        if clip_shell.shutting_down.load(Ordering::Relaxed) {
                            break;
                        }
                        let snap = clip_shell.core.state_snapshot(now_ms());
                        let is_active = snap.settings.enable_clipboard_sync
                            && DesktopShellState::has_my_device_peer(&snap);
                        if !is_active {
                            was_active = false;
                            continue;
                        }
                        let Ok(Ok(Some(text))) =
                            tokio::task::spawn_blocking(read_os_clipboard_text_only).await
                        else {
                            was_active = true;
                            continue;
                        };
                        if !was_active {
                            // Seed current clipboard digest on activation so pre-existing clipboard
                            // contents are not broadcast unexpectedly; user can click "Push Clipboard Now".
                            clip_shell.mark_incoming_clipboard_digest(&text);
                            was_active = true;
                            continue;
                        }
                        if let Some(push_cmd) = clip_shell.evaluate_clipboard_poll_text(&text) {
                            let _ = clip_shell.execute_json_command(push_cmd).await;
                        }
                    }
                });
            }

            tauri::async_runtime::spawn(async move {
                if !initial_paths.is_empty() {
                    let _ = shell_bg.stage_paths_internal(initial_paths, false).await;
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
                    heartbeat_interval: Duration::from_secs(2),
                };
                if shell_bg.start_runtime(cfg).await.is_err() {
                    let fallback = RuntimeConfig {
                        discovery_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        transfer_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        browser_share_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        download_dir: shell_bg.current_download_dir(),
                        heartbeat_interval: Duration::from_secs(2),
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
                let mut last_progress_emit: HashMap<String, Instant> = HashMap::new();
                let mut last_os_notify_at: Option<Instant> = None;

                loop {
                    match rx.recv().await {
                        Ok(ev) => {
                            // Throttle non-terminal progress IPC emissions to ~15 Hz (65 ms)
                            if let CoreEvent::TransferProgressUpdated { ref progress } = ev {
                                let non_terminal = matches!(
                                    progress.status,
                                    TransferStatus::InProgress | TransferStatus::Queued
                                ) && (progress.total_bytes == 0
                                    || progress.bytes_transferred < progress.total_bytes);
                                if non_terminal {
                                    let now_inst = Instant::now();
                                    if let Some(prev) = last_progress_emit.get(&progress.transfer_id)
                                    {
                                        if now_inst.duration_since(*prev) < PROGRESS_IPC_THROTTLE {
                                            continue;
                                        }
                                    }
                                    if last_progress_emit.len() > 256 {
                                        last_progress_emit.clear();
                                    }
                                    last_progress_emit
                                        .insert(progress.transfer_id.clone(), now_inst);
                                } else {
                                    last_progress_emit.remove(&progress.transfer_id);
                                }
                            } else if let CoreEvent::TransferCompleted {
                                ref transfer_id, ..
                            }
                            | CoreEvent::TransferFailed {
                                ref transfer_id, ..
                            } = ev
                            {
                                last_progress_emit.remove(transfer_id);
                            }

                            // Debounced state persistence on incoming / completion / settings events
                            if matches!(
                                ev,
                                CoreEvent::TransferCompleted { .. }
                                    | CoreEvent::IncomingTextReceived { .. }
                                    | CoreEvent::SettingsUpdated { .. }
                            ) {
                                shell_bg.schedule_debounced_save();
                            }

                            // Polite native OS notifications + tray tooltip (NEVER steal focus!)
                            if !matches!(
                                ev,
                                CoreEvent::TransferProgressUpdated { .. }
                                    | CoreEvent::BrowserTransferProgress { .. }
                            ) {
                                update_tray_tooltip(&handle, &shell_bg);
                            }

                            if let Some((title, body)) = notification_summary_for_event(&ev) {
                                if is_window_backgrounded(&handle) {
                                    if let Some(win) = handle.get_webview_window("main") {
                                        if win.is_visible().unwrap_or(false) {
                                            let _ = win.request_user_attention(Some(
                                                tauri::UserAttentionType::Informational,
                                            ));
                                        }
                                    }
                                    let notifications_enabled = shell_bg
                                        .core
                                        .state_snapshot(now_ms())
                                        .settings
                                        .enable_notifications;
                                    let now_inst = Instant::now();
                                    let cooldown_ok = last_os_notify_at
                                        .map(|t| now_inst.duration_since(t) >= NOTIFICATION_COOLDOWN)
                                        .unwrap_or(true);
                                    if notifications_enabled && cooldown_ok {
                                        last_os_notify_at = Some(now_inst);
                                        tokio::task::spawn_blocking(move || {
                                            send_polite_os_notification(&title, &body);
                                        });
                                    }
                                }
                            }

                            // Pre-mark incoming `clipboard_synced` digest so the 1.5s poller
                            // never echoes remote clipboard updates back out, and write directly to OS
                            // clipboard when backgrounded/minimized to tray.
                            if let Ok(ev_val) = serde_json::to_value(&ev) {
                                if ev_val.get("event").and_then(|v| v.as_str())
                                    == Some("clipboard_synced")
                                {
                                    if let Some(text) = ev_val
                                        .get("text_content")
                                        .and_then(|v| v.as_str())
                                        .map(str::to_string)
                                    {
                                        shell_bg.mark_incoming_clipboard_digest(&text);
                                        let win_hidden = handle
                                            .get_webview_window("main")
                                            .and_then(|w| w.is_visible().ok())
                                            .map(|vis| !vis)
                                            .unwrap_or(false);
                                        if win_hidden {
                                            tokio::task::spawn_blocking(move || {
                                                let _ = write_os_clipboard_text(&text);
                                            });
                                        }
                                    }
                                }
                            }

                            let _ = handle.emit("nexsend-event", &ev);
                        }
                        Err(RecvError::Lagged(skipped)) => {
                            let _ = handle.emit("nexsend-resync", skipped);
                            update_tray_tooltip(&handle, &shell_bg);
                            continue;
                        }
                        Err(RecvError::Closed) => break,
                    }
                }
            });
            Ok(())
        })
        .on_window_event(move |window, event| {
            // Files dropped on the window are authorized here, from the operating system's own
            // event, before the web view asks to stage them.
            if let tauri::WindowEvent::DragDrop(tauri::DragDropEvent::Drop { paths, .. }) = event {
                window
                    .state::<Arc<DesktopShellState>>()
                    .record_user_approved_paths(paths.iter().cloned());
            }
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                let s = window.state::<Arc<DesktopShellState>>().inner().clone();
                if s.allow_close_once.swap(false, Ordering::SeqCst) {
                    return;
                }
                api.prevent_close();
                if s.is_busy_for_close() {
                    let snap = s.core.state_snapshot(now_ms());
                    if s.has_active_transfers() && !snap.settings.close_to_tray {
                        let _ = window.emit("nexsend-close-requested", ());
                    } else {
                        let _ = window.hide();
                    }
                    return;
                }
                spawn_graceful_quit(window.app_handle().clone(), s);
            }
        })
        .invoke_handler(tauri::generate_handler![
            cmd_get_snapshot,
            cmd_dispatch,
            cmd_get_staged_paths,
            cmd_queue_for_offline_peer,
            cmd_write_clipboard_text,
            cmd_push_clipboard_now,
            cmd_update_relay_config,
            cmd_set_localsend_compat,
            cmd_scan_network,
            cmd_pick_paths,
            cmd_stage_paths,
            cmd_share_staged_to_web,
            cmd_paste_clipboard,
            cmd_send_files,
            cmd_retry_transfer,
            cmd_send_text,
            cmd_list_downloads,
            cmd_read_image_preview,
            cmd_storage_report,
            cmd_clean_temp_files,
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
            cmd_firewall_blocked,
            cmd_firewall_allow,
            cmd_open_downloads,
            cmd_open_external_url,
            cmd_open_file,
            cmd_reveal_in_folder,
            cmd_get_autostart,
            cmd_set_autostart,
            cmd_pick_download_folder,
            cmd_update_save_rules,
            cmd_update_bandwidth_limits,
            cmd_update_desktop_options,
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
            if !shell_exit.shutting_down.load(Ordering::SeqCst) {
                shell_exit.save_state();
                tauri::async_runtime::block_on(shell_exit.shutdown_runtime());
            }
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
    fn test_desktop_shell_snapshot_qr_separation_and_protected_persistence() {
        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_desktop_test_{}", rand::random::<u32>()));
        let _ = std::fs::remove_dir_all(&temp_dir);

        let shell = DesktopShellState::load_or_init(&temp_dir, "Workstation PC", "192.168.1.40");
        shell
            .dispatch(CoreCommand::EnableEveryoneForTenMinutes)
            .unwrap();

        // pairing_qr_svg is distinct from Web Share qr_svg
        let snap_qr = shell.snapshot_with_qr();
        assert_eq!(snap_qr.snapshot.local_profile.display_name, "Workstation PC");
        assert!(snap_qr.qr_svg.contains("<svg"));
        assert!(snap_qr.pairing_qr_svg.contains("<svg"));
        assert_ne!(snap_qr.qr_svg, snap_qr.pairing_qr_svg);

        // Stopping Browser Share makes qr_svg empty while pairing_qr_svg stays available
        shell
            .dispatch(CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Stopped,
            })
            .unwrap();
        let stopped_qr = shell.snapshot_with_qr();
        assert!(stopped_qr.qr_svg.is_empty());
        assert!(stopped_qr.pairing_qr_svg.contains("<svg"));

        // Loopback-only host also suppresses Web Share qr_svg
        let loopback_shell = DesktopShellState::new("LoopbackHost", "127.0.0.1");
        assert!(loopback_shell.snapshot_with_qr().qr_svg.is_empty());
        assert!(loopback_shell.snapshot_with_qr().pairing_qr_svg.contains("<svg"));

        // On Windows when DPAPI is available, nexsend-state.json seals identity_secret_hex
        #[cfg(windows)]
        if temp_dir.join(tools::IDENTITY_DPAPI_FILENAME).exists() {
            let state_txt = std::fs::read_to_string(temp_dir.join("nexsend-state.json")).unwrap();
            assert!(state_txt.contains(tools::DPAPI_SENTINEL));
        }

        let reloaded = DesktopShellState::load_or_init(&temp_dir, "Ignored", "192.168.1.40");
        let (reloaded_snap, _) = reloaded.get_snapshot_and_qr();
        assert_eq!(
            reloaded_snap.local_profile.device_id,
            snap_qr.snapshot.local_profile.device_id
        );

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[test]
    fn test_desktop_vault_trash_and_path_authorization() {
        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_tools_test_{}", rand::random::<u32>()));
        let dl_dir = temp_dir.join("Downloads");
        std::fs::create_dir_all(&dl_dir).unwrap();

        let sample = dl_dir.join("secret.txt");
        std::fs::write(&sample, b"Confidential Desktop Payload").unwrap();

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

        // Unauthorized path outside Downloads/staged AND internal state file MUST be blocked
        let outside_dir =
            std::env::temp_dir().join(format!("nx_outside_{}", rand::random::<u32>()));
        std::fs::create_dir_all(&outside_dir).unwrap();
        let unauthorized = outside_dir.join("unapproved.txt");
        std::fs::write(&unauthorized, b"do not touch").unwrap();

        assert!(verify_allowed_desktop_file_target(
            &shell,
            &unauthorized.to_string_lossy(),
            false
        )
        .is_err());
        assert!(verify_allowed_desktop_file_target(
            &shell,
            &temp_dir.join("nexsend-state.json").to_string_lossy(),
            false
        )
        .is_err());
        // Allowed file inside Downloads passes validation
        assert!(verify_allowed_desktop_file_target(
            &shell,
            &sample.to_string_lossy(),
            false
        )
        .is_ok());

        // External URL validation
        assert!(validate_external_http_url("http://192.168.1.40:53320").is_ok());
        assert!(validate_external_http_url("https://nexsend.local/share?a=1&b=2").is_ok());
        assert!(validate_external_http_url("file:///C:/Windows/System32/calc.exe").is_err());
        assert!(validate_external_http_url("javascript:alert(1)").is_err());
        assert!(validate_external_http_url("http://192.168.1.40/\"&&calc").is_err());

        let hw = DesktopHardwareAdapter;
        assert!(
            hw.query_available_storage_bytes(&dl_dir.to_string_lossy())
                .unwrap()
                > 0
        );
        assert!(hw.start_local_hotspot().is_err());

        // Vault roundtrip with 6-character passcode
        let mut vault = DesktopVault::new(&temp_dir);
        assert!(!vault.status().initialized);
        vault.setup_or_unlock("987654").unwrap();
        let locked = vault.lock_file(&sample).unwrap();
        assert_eq!(locked.len(), 1);
        assert!(!sample.exists());

        vault.lock_vault();
        assert!(vault.list_items().is_empty());

        let mut vault_reopened = DesktopVault::new(&temp_dir);
        assert!(vault_reopened.setup_or_unlock("123456").is_err());
        vault_reopened.setup_or_unlock("987654").unwrap();
        vault_reopened.restore_item(&locked[0].id, &dl_dir).unwrap();
        assert_eq!(
            std::fs::read(&sample).unwrap(),
            b"Confidential Desktop Payload"
        );

        let trash = DesktopTrash::new(&temp_dir);
        let trashed = trash.move_to_trash(&sample).unwrap();
        assert!(!sample.exists());
        trash.restore(&trashed[0].id, &dl_dir).unwrap();
        assert!(sample.exists());

        let _ = std::fs::remove_dir_all(&outside_dir);
        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[test]
    fn test_extract_launch_send_paths_and_minimized_flag() {
        let temp_file =
            std::env::temp_dir().join(format!("nx_send_arg_{}.txt", rand::random::<u32>()));
        std::fs::write(&temp_file, b"hello").unwrap();

        let args = vec![
            "--minimized".to_string(),
            "--send".to_string(),
            temp_file.to_string_lossy().to_string(),
            "/nonexistent/but/after/send.bin".to_string(),
        ];
        let (parsed, minimized) = parse_launch_cli_args(args);
        assert!(minimized);
        assert_eq!(parsed.len(), 2);
        assert_eq!(parsed[0], temp_file);

        let _ = std::fs::remove_file(&temp_file);
    }

    #[test]
    fn test_host_platform_and_firewall_guidance() {
        let platform = DesktopShellState::host_platform();
        if cfg!(target_os = "windows") {
            assert_eq!(platform, DevicePlatform::Windows);
            assert!(
                DesktopShellState::firewall_remediation_command("C:\\NexSend.exe")
                    .contains("netsh")
            );
        } else if cfg!(target_os = "macos") {
            assert_eq!(platform, DevicePlatform::MacOs);
            assert!(
                DesktopShellState::firewall_remediation_command("/Applications/NexSend.app")
                    .contains("socketfilterfw")
            );
        } else {
            assert_eq!(platform, DevicePlatform::Linux);
            assert!(
                DesktopShellState::firewall_remediation_command("nexsend-desktop").contains("ufw")
            );
        }
    }

    #[test]
    fn test_is_busy_for_close_honors_web_share_close_to_tray_and_transfers() {
        let dir = std::env::temp_dir().join(format!("nx_ipc_test_{}", rand::random::<u32>()));
        std::fs::create_dir_all(&dir).unwrap();

        let shell = DesktopShellState::load_or_init(&dir, "DesktopTest", "192.168.1.55");
        // Default: browser_share is Running AND close_to_tray is true -> busy for close!
        assert!(shell.is_busy_for_close());

        // Turn off close_to_tray while BrowserShareStatus::Running is still active -> STILL busy!
        let mut settings = shell.core.state_snapshot(now_ms()).settings;
        settings.close_to_tray = false;
        shell
            .dispatch(CoreCommand::UpdateSettings {
                settings: settings.clone(),
            })
            .unwrap();
        assert!(shell.is_busy_for_close());

        // Stop Browser Share while close_to_tray == false and 0 transfers -> NOT busy!
        shell
            .dispatch(CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Stopped,
            })
            .unwrap();
        assert!(!shell.is_busy_for_close());

        // Re-enable close_to_tray while Browser Share is Stopped -> busy (hides to tray)!
        settings = shell.core.state_snapshot(now_ms()).settings;
        settings.close_to_tray = true;
        shell
            .dispatch(CoreCommand::UpdateSettings {
                settings: settings.clone(),
            })
            .unwrap();
        assert!(shell.is_busy_for_close());

        // Turn close_to_tray off again, then register an active transfer -> busy!
        settings.close_to_tray = false;
        shell
            .dispatch(CoreCommand::UpdateSettings { settings })
            .unwrap();
        assert!(!shell.is_busy_for_close());

        let item = nexsend_core::transfer::TransferItemManifest {
            file_id: "item-1".to_string(),
            relative_path: "demo.txt".to_string(),
            size_bytes: 12,
            mime_type: "text/plain".to_string(),
            content_kind: TransferContentKind::File,
            total_chunks: 1,
            full_file_blake3_hex: "00".repeat(32),
            thumbnail_base64: None,
            is_executable_warning: false,
            modified_unix_ms: None,
        };
        let peer = nexsend_core::identity::DeviceProfile {
            device_id: "peer-1".to_string(),
            display_name: "Peer".to_string(),
            avatar_icon: "phone".to_string(),
            form_factor: DeviceFormFactor::Phone,
            platform: DevicePlatform::Android,
            public_key_hex: "11".repeat(32),
        };
        shell.core.register_outgoing_transfer(
            "tx-busy",
            &peer,
            nexsend_core::transport::TransportKind::Lan,
            vec![item],
            1,
        );
        assert!(shell.is_busy_for_close());

        assert!(!try_forward_to_running_instance(&dir, &[], false));

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn test_folder_web_sharing_preserves_top_level_folder_and_specs() {
        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_folder_spec_{}", rand::random::<u32>()));
        let nested_dir = temp_dir.join("Album").join("Raw");
        std::fs::create_dir_all(&nested_dir).unwrap();
        let nested_file1 = nested_dir.join("shot1.txt");
        let nested_file2 = nested_dir.join("shot2.txt");
        std::fs::write(&nested_file1, b"nested folder payload").unwrap(); // 21 bytes
        std::fs::write(&nested_file2, b"second shot").unwrap(); // 11 bytes

        let shell = Arc::new(DesktopShellState::load_or_init(
            &temp_dir,
            "DeskFolder",
            "192.168.1.60",
        ));
        let album_dir = temp_dir.join("Album");

        // Stage folder privately first, then expose to Web Share -> must produce ONE folder item (32 bytes)
        let staged_res = shell
            .stage_paths_internal(vec![album_dir.clone()], false)
            .await
            .unwrap();
        assert_eq!(staged_res.snapshot.staged_send_items.len(), 2);
        assert!(staged_res.snapshot.browser_share.shared_items.is_empty());

        let web_res = shell.share_staged_to_web_internal().await.unwrap();
        assert_eq!(web_res.snapshot.browser_share.shared_items.len(), 1);
        let shared_folder = &web_res.snapshot.browser_share.shared_items[0];
        assert!(shared_folder.is_folder);
        assert_eq!(shared_folder.display_name, "Album");
        assert_eq!(shared_folder.size_bytes, 32);

        // Peer LAN transfer specs still preserve nested relative hierarchy
        let ids: Vec<String> = staged_res
            .snapshot
            .staged_send_items
            .iter()
            .map(|m| m.file_id.clone())
            .collect();
        let (resolved_specs, total_bytes) =
            shell.resolve_staged_or_scan_specs(&ids).await.unwrap();
        assert_eq!(resolved_specs.len(), 2);
        assert_eq!(resolved_specs[0].relative_path, "Album/Raw/shot1.txt");
        assert_eq!(resolved_specs[0].content_kind, TransferContentKind::FolderItem);
        assert_eq!(total_bytes, 32);

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[tokio::test]
    async fn test_sent_files_leave_the_queue_and_failed_ones_come_back() {
        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_queue_{}", rand::random::<u32>()));
        std::fs::create_dir_all(&temp_dir).unwrap();
        let photo = temp_dir.join("photo.txt");
        let notes = temp_dir.join("notes.txt");
        std::fs::write(&photo, b"photo").unwrap();
        std::fs::write(&notes, b"notes").unwrap();
        let shell = Arc::new(DesktopShellState::load_or_init(
            temp_dir.join("data"),
            "QueueDesk",
            "192.168.1.91",
        ));
        let queue = |shell: &DesktopShellState| -> Vec<String> {
            shell
                .snapshot_with_qr()
                .snapshot
                .staged_send_items
                .into_iter()
                .map(|item| item.relative_path)
                .collect()
        };

        let staged = shell
            .stage_paths_internal(vec![photo.clone()], true)
            .await
            .unwrap();
        let ids: Vec<String> = staged
            .snapshot
            .staged_send_items
            .iter()
            .map(|item| item.file_id.clone())
            .collect();
        let (specs, _) = shell.resolve_staged_or_scan_specs(&ids).await.unwrap();

        // Out of the queue while it is sent, back after a failure.
        shell.claim_staged_files("tx-1", &specs);
        assert!(queue(&shell).is_empty());
        assert!(shell.current_staged_disk_paths().is_empty());
        shell.settle_sent_files("tx-1", false);
        assert_eq!(queue(&shell), ["photo.txt"]);

        // Sent to two devices: one delivery is enough, and a file added meanwhile stays.
        shell.claim_staged_files("tx-2", &specs);
        shell.claim_staged_files("tx-3", &specs);
        shell
            .stage_paths_internal(vec![notes.clone()], false)
            .await
            .unwrap();
        shell.settle_sent_files("tx-2", false);
        assert_eq!(queue(&shell), ["notes.txt"]);
        shell.settle_sent_files("tx-3", true);
        assert_eq!(queue(&shell), ["notes.txt"]);
        assert_eq!(shell.core.state_snapshot(now_ms()).staged_send_items.len(), 1);
        // The web link is a list of its own.
        assert_eq!(
            shell.snapshot_with_qr().snapshot.browser_share.shared_items.len(),
            1
        );

        // The same file added again during a send is wanted once more.
        shell
            .stage_paths_internal(vec![photo.clone()], false)
            .await
            .unwrap();
        shell.claim_staged_files("tx-4", &specs);
        shell
            .stage_paths_internal(vec![photo.clone()], false)
            .await
            .unwrap();
        shell.settle_sent_files("tx-4", true);
        assert_eq!(queue(&shell).len(), 2);

        shell.unstage_disk_paths(&[notes.to_string_lossy().to_string()]);
        assert_eq!(queue(&shell), ["photo.txt"]);

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[test]
    fn test_native_interface_detection_and_os_downloads_default() {
        let ifaces = detect_network_interfaces();
        assert!(
            !ifaces.is_empty(),
            "native OS adapter enumeration should detect at least loopback/LAN"
        );
        let fallback_dir = std::env::temp_dir().join("nx_dl_fallback");
        let os_dl = default_os_download_dir(&fallback_dir);
        assert!(!os_dl.as_os_str().is_empty());
    }

    #[tokio::test]
    async fn test_true_retry_preserves_original_specs_updates_peer_ip_and_auto_reconnects() {
        let temp_dir =
            std::env::temp_dir().join(format!("nx_retry_test_{}", rand::random::<u32>()));
        let rx_dir = temp_dir.join("rx_dl");
        std::fs::create_dir_all(&rx_dir).unwrap();

        let orig_file = temp_dir.join("original_report.pdf");
        let decoy_file = temp_dir.join("later_staged_decoy.txt");
        std::fs::write(&orig_file, b"exact original retry payload").unwrap();
        std::fs::write(&decoy_file, b"WRONG DECOY FILE").unwrap();

        let sender = Arc::new(DesktopShellState::load_or_init(
            temp_dir.join("sender_data"),
            "SenderDesk",
            "127.0.0.1",
        ));

        // Start a real receiver runtime with QuickSaveMode::On so incoming offers auto-accept
        let receiver = Arc::new(DesktopShellState::load_or_init(
            temp_dir.join("rx_data"),
            "ReceiverDesk",
            "127.0.0.1",
        ));
        receiver
            .dispatch(CoreCommand::EnableEveryoneForTenMinutes)
            .unwrap();
        receiver
            .dispatch(CoreCommand::SetQuickSaveMode {
                mode: nexsend_core::settings::QuickSaveMode::On,
            })
            .unwrap();
        let mut rx_settings = receiver.core.state_snapshot(now_ms()).settings;
        rx_settings.require_sas_verification_on_first_connect = false;
        receiver
            .dispatch(CoreCommand::UpdateSettings {
                settings: rx_settings,
            })
            .unwrap();

        // Disable first-connect SAS prompt on sender too for non-interactive loopback verification
        let mut tx_settings = sender.core.state_snapshot(now_ms()).settings;
        tx_settings.require_sas_verification_on_first_connect = false;
        tx_settings.max_upload_bytes_per_sec = 25 * 1024 * 1024;
        tx_settings.max_download_bytes_per_sec = 50 * 1024 * 1024;
        sender
            .dispatch(CoreCommand::UpdateSettings {
                settings: tx_settings,
            })
            .unwrap();
        let saved_snap = sender.core.state_snapshot(now_ms());
        assert_eq!(
            saved_snap.settings.max_upload_bytes_per_sec,
            25 * 1024 * 1024
        );
        assert_eq!(
            saved_snap.settings.max_download_bytes_per_sec,
            50 * 1024 * 1024
        );

        receiver
            .start_runtime(RuntimeConfig {
                discovery_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
                transfer_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
                browser_share_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
                download_dir: rx_dir.clone(),
                heartbeat_interval: Duration::from_secs(10),
            })
            .await
            .unwrap();
        let rx_port = receiver
            .runtime
            .lock()
            .await
            .as_ref()
            .unwrap()
            .transfer_addr
            .port();
        let rx_profile = receiver.core.local_identity().profile;

        // Stage original file, record outgoing specs against an initially stale/closed port (port 9)
        sender
            .stage_paths_internal(vec![orig_file.clone()], false)
            .await
            .unwrap();
        let orig_ids: Vec<String> = sender
            .core
            .state_snapshot(now_ms())
            .staged_send_items
            .iter()
            .map(|m| m.file_id.clone())
            .collect();
        let (orig_specs, total_bytes) = sender
            .resolve_staged_or_scan_specs(&orig_ids)
            .await
            .unwrap();
        let stale_addr = SocketAddr::from(([127, 0, 0, 1], 9));
        sender.record_outgoing_transfer_specs(
            "tx-msf03-1",
            &rx_profile.device_id,
            &rx_profile.display_name,
            stale_addr,
            &orig_specs,
            total_bytes,
        );
        assert!(sender
            .snapshot_with_qr()
            .retryable_transfer_ids
            .contains(&"tx-msf03-1".to_string()));

        // Now clear staging and stage a completely DIFFERENT decoy file!
        sender.dispatch(CoreCommand::ClearStagedItems).unwrap();
        sender
            .stage_paths_internal(vec![decoy_file.clone()], false)
            .await
            .unwrap();

        // Register receiver's refreshed port in sender's nearby_devices so retry resolves updated endpoint
        sender
            .dispatch(CoreCommand::AddManualPeer {
                ip_address: "127.0.0.1".to_string(),
                port: rx_port,
                alias: Some(rx_profile.display_name.clone()),
                is_favorite: true,
            })
            .unwrap();
        // Also test when the exact peer device_id updates its endpoint in discovery via pairing ticket
        let rx_ticket = receiver.core.local_pairing_uri();
        sender
            .dispatch(CoreCommand::ConnectByManualCode { code: rx_ticket })
            .unwrap();

        let done = sender.retry_transfer_blocking("tx-msf03-1").await.unwrap();
        assert_eq!(done.total_bytes, b"exact original retry payload".len() as u64);
        assert!(rx_dir.join("original_report.pdf").exists());
        assert!(!rx_dir.join("later_staged_decoy.txt").exists());

        // Verify JSON command adapter handles both new shared contracts cleanly
        let opt_cmd = parse_or_adapt_core_command(serde_json::json!({
            "command": "respond_to_incoming_transfer_with_options",
            "transfer_id": "tx-opt-1",
            "decision": "AlwaysAcceptFromPeer",
            "override_save_dir": rx_dir.to_string_lossy(),
            "accepted_file_ids": ["f1"]
        }))
        .unwrap();
        assert!(opt_cmd.is_some());

        let reorder_res = parse_or_adapt_core_command(serde_json::json!({
            "command": "reorder_queued_transfer",
            "transfer_id": "tx-q-1",
            "move_to_front": true
        }));
        assert!(reorder_res.is_ok());

        receiver.shutdown_runtime().await;
        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[tokio::test]
    async fn test_clipboard_sync_dedup_staging_and_relay_compat_settings() {
        let temp_dir =
            std::env::temp_dir().join(format!("nx_clip_staging_{}", rand::random::<u32>()));
        std::fs::create_dir_all(&temp_dir).unwrap();
        let staged_doc = temp_dir.join("contract.pdf");
        std::fs::write(&staged_doc, b"offline queue payload").unwrap();

        let shell = Arc::new(DesktopShellState::load_or_init(
            temp_dir.join("data"),
            "PrimaryDesk",
            "192.168.1.90",
        ));

        // 1. Staged paths helper resolves disk paths in queue order
        shell
            .stage_paths_internal(vec![staged_doc.clone()], false)
            .await
            .unwrap();
        let staged_paths = shell.current_staged_disk_paths();
        assert_eq!(staged_paths, vec![staged_doc.to_string_lossy().to_string()]);

        // 2. Clipboard sync poller requires BOTH `enable_clipboard_sync == true` AND a `MyDevice` peer
        assert!(shell.evaluate_clipboard_poll_text("copied otp 482910").is_none());

        shell
            .execute_json_command(serde_json::json!({
                "command": "set_clipboard_sync_enabled",
                "enabled": true,
            }))
            .await
            .unwrap();
        assert!(shell.core.state_snapshot(now_ms()).settings.enable_clipboard_sync);
        // Still None because no `MyDevice` peer exists yet
        assert!(shell.evaluate_clipboard_poll_text("copied otp 482910").is_none());

        // Add a peer, verify its identity via resolve_probed_manual_peer, and promote to `MyDevice`
        shell
            .dispatch(CoreCommand::AddManualPeer {
                ip_address: "192.168.1.91".to_string(),
                port: 53319,
                alias: Some("My Phone".to_string()),
                is_favorite: true,
            })
            .unwrap();
        let pending_id = shell
            .core
            .state_snapshot(now_ms())
            .nearby_devices
            .first()
            .unwrap()
            .profile
            .device_id
            .clone();
        let phone_id = nexsend_core::identity::LocalDeviceIdentity::generate(
            "My Phone",
            "phone",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        let resolved_peer = shell
            .core
            .resolve_probed_manual_peer(
                &pending_id,
                phone_id.profile.clone(),
                "192.168.1.91:53319".parse().unwrap(),
                Some("My Phone".to_string()),
                true,
                now_ms(),
            )
            .unwrap();
        let peer_id = resolved_peer.profile.device_id.clone();
        shell
            .execute_json_command(serde_json::json!({
                "command": "set_peer_trust",
                "device_id": peer_id,
                "trust_level": "MyDevice",
            }))
            .await
            .unwrap();
        assert!(DesktopShellState::has_my_device_peer(
            &shell.core.state_snapshot(now_ms())
        ));

        // First copy emits push command; identical second copy is deduplicated via BLAKE3
        let first_push = shell
            .evaluate_clipboard_poll_text("copied otp 482910")
            .expect("first copy with MyDevice peer should emit push command");
        assert_eq!(
            first_push.get("command").and_then(|v| v.as_str()),
            Some("push_clipboard_to_my_devices")
        );
        assert!(shell.evaluate_clipboard_poll_text("copied otp 482910").is_none());

        // Incoming `clipboard_synced` marks BLAKE3 digest BEFORE writing so poller NEVER echoes back
        shell.mark_incoming_clipboard_digest("remote text from phone");
        assert!(shell
            .evaluate_clipboard_poll_text("remote text from phone")
            .is_none());

        // 3. Relay config & LocalSend v2 compatibility persist cleanly in AppSettings
        let mut settings = shell.core.state_snapshot(now_ms()).settings;
        settings.enable_internet_relay_opt_in = true;
        settings.relay_server_url = "127.0.0.1:53325".to_string();
        settings.enable_localsend_compat = true;
        shell
            .dispatch(CoreCommand::UpdateSettings { settings })
            .unwrap();

        let updated = shell.core.state_snapshot(now_ms()).settings;
        assert!(updated.enable_internet_relay_opt_in);
        assert_eq!(updated.relay_server_url, "127.0.0.1:53325");
        assert!(updated.enable_localsend_compat);

        // 4. Offline queue, folder delta & compatibility JSON contracts validate cleanly
        for cmd in [
            serde_json::json!({
                "command": "sync_folder_delta",
                "target_device_id": peer_id,
                "folder_path": temp_dir.to_string_lossy(),
            }),
            serde_json::json!({
                "command": "queue_for_offline_peer",
                "target_device_id": peer_id,
                "paths": staged_paths,
            }),
            serde_json::json!({
                "command": "set_localsend_compat",
                "enabled": true,
                "pin": "4242",
            }),
            serde_json::json!({
                "command": "set_pairdrop_compat",
                "enabled": true,
                "server_url": "https://pairdrop.net",
            }),
            serde_json::json!({
                "command": "pairdrop_initiate_pair",
            }),
            serde_json::json!({
                "command": "pairdrop_join_pair_key",
                "pair_key": "123456",
            }),
            serde_json::json!({
                "command": "pairdrop_cancel_pair",
            }),
            serde_json::json!({
                "command": "pairdrop_join_public_room",
                "room_id": "abcde",
            }),
            serde_json::json!({
                "command": "pairdrop_leave_public_room",
            }),
            serde_json::json!({
                "command": "pairdrop_unpair_secret",
                "room_secret": "secret-123",
            }),
            serde_json::json!({
                "command": "scan_compat_peers",
            }),
        ] {
            assert!(
                parse_or_adapt_core_command(cmd.clone()).is_ok(),
                "failed parsing command: {cmd}"
            );
        }

        shell
            .execute_json_command(serde_json::json!({
                "command": "set_localsend_compat",
                "enabled": true,
                "pin": "4242",
            }))
            .await
            .unwrap();
        shell
            .execute_json_command(serde_json::json!({
                "command": "set_pairdrop_compat",
                "enabled": true,
                "server_url": "http://127.0.0.1:8080",
            }))
            .await
            .unwrap();
        let compat_snap = shell.core.state_snapshot(now_ms());
        assert!(compat_snap.settings.enable_localsend_compat);
        assert_eq!(compat_snap.settings.localsend_pin.as_deref(), Some("4242"));
        assert!(compat_snap.settings.enable_pairdrop_compat);
        assert_eq!(
            compat_snap.settings.pairdrop_server_url,
            "http://127.0.0.1:8080"
        );

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    /// Regression: any path the web view named used to be accepted and added to the set of
    /// approved paths, so script in the web view could stage, send, open or trash a file of its
    /// choosing. Only paths the user handed over are accepted now.
    #[test]
    fn web_view_commands_only_accept_paths_the_user_authorized() {
        let root = std::env::temp_dir().join(format!("nx_authz_{}", rand::random::<u32>()));
        let data_dir = root.join("state");
        let picked_dir = root.join("picked");
        let private_dir = root.join("private");
        for dir in [&data_dir, &picked_dir, &private_dir] {
            std::fs::create_dir_all(dir).unwrap();
        }
        let picked_file = picked_dir.join("report.pdf");
        let secret = private_dir.join("secret.txt");
        std::fs::write(&picked_file, b"picked").unwrap();
        std::fs::write(&secret, b"secret").unwrap();
        let as_input = |p: &Path| vec![p.to_string_lossy().to_string()];

        let shell = DesktopShellState::load_or_init(&data_dir, "Authz", "192.168.1.60");

        // Nothing has been handed over yet.
        assert_eq!(
            shell.require_user_authorized_inputs(&as_input(&secret)),
            Err(UNAUTHORIZED_PATH_MESSAGE.to_string())
        );
        assert!(shell
            .require_user_authorized_inputs(&as_input(&picked_file))
            .is_err());

        // The user picks a folder: it and its contents are accepted.
        shell.record_user_approved_paths(std::iter::once(picked_dir.clone()));
        assert!(shell
            .require_user_authorized_inputs(&as_input(&picked_dir))
            .is_ok());
        assert!(shell
            .require_user_authorized_inputs(&as_input(&picked_file))
            .is_ok());
        // Stepping out of the picked folder with `..` is not.
        let escape = picked_dir.join("..").join("private").join("secret.txt");
        assert!(escape.exists());
        assert!(shell
            .require_user_authorized_inputs(&as_input(&escape))
            .is_err());
        assert!(shell
            .require_user_authorized_inputs(&as_input(&secret))
            .is_err());

        // JSON commands from the web view are held to the same rule.
        let secret_text = secret.to_string_lossy().to_string();
        let private_text = private_dir.to_string_lossy().to_string();
        let picked_text = picked_dir.to_string_lossy().to_string();
        for blocked in [
            serde_json::json!({"command": "sync_folder_delta", "target_device_id": "X", "folder_path": private_text}),
            serde_json::json!({"command": "queue_for_offline_peer", "target_device_id": "X", "paths": [secret_text]}),
            serde_json::json!({"command": "respond_to_incoming_transfer_with_options", "override_save_dir": private_text}),
            serde_json::json!({"command": "update_settings", "settings": {"save_rules": {"default_download_dir": private_text}}}),
        ] {
            assert!(
                shell.require_user_authorized_command_paths(&blocked).is_err(),
                "{blocked}"
            );
        }
        for allowed in [
            serde_json::json!({"command": "sync_folder_delta", "target_device_id": "X", "folder_path": picked_text}),
            serde_json::json!({"command": "respond_to_incoming_transfer_with_options", "override_save_dir": picked_text}),
            serde_json::json!({"command": "respond_to_incoming_transfer_with_options", "override_save_dir": null}),
            serde_json::json!({"command": "update_settings", "settings": {"save_rules": {"default_download_dir": picked_text}}}),
            serde_json::json!({"command": "set_visibility_mode", "mode": "Hidden"}),
        ] {
            assert!(
                shell.require_user_authorized_command_paths(&allowed).is_ok(),
                "{allowed}"
            );
        }

        // The download folder may be repeated as it is, or changed to a picked folder.
        let current = shell
            .core
            .state_snapshot(now_ms())
            .settings
            .save_rules
            .default_download_dir;
        assert!(shell.require_authorized_download_dir(&current).is_ok());
        assert!(shell.require_authorized_download_dir("").is_ok());
        assert!(shell.require_authorized_download_dir(&private_text).is_err());
        assert!(shell.require_authorized_download_dir(&picked_text).is_ok());

        // Files inside the download folder are always usable.
        let downloads = shell.current_download_dir();
        std::fs::create_dir_all(&downloads).unwrap();
        let received = downloads.join(format!("nx_authz_received_{}.bin", rand::random::<u32>()));
        std::fs::write(&received, b"received").unwrap();
        assert!(shell
            .require_user_authorized_inputs(&as_input(&received))
            .is_ok());
        let _ = std::fs::remove_file(&received);

        let _ = std::fs::remove_dir_all(&root);
    }
}
