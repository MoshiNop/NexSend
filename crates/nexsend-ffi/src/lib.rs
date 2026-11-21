//! FFI / JNI bridge for Android (Kotlin + Jetpack Compose) and C-ABI shells.
//!
//! Embeds the Tokio async runtime and `NexSendRuntime` background daemon inside
//! `NexSendFfiHandle` so Android and FFI consumers get live UDP discovery, encrypted
//! TCP file/text transfers, embedded Browser Share HTTP server, persistent JNI event
//! delivery with 15 Hz progress coalescing, debounced state persistence, batch staging,
//! and native Android hardware delegation (`LocalOnlyHotspot`, MulticastLock, BLE, StatFs).

use jni::objects::{GlobalRef, JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::{JNIEnv, JavaVM};
use nexsend_core::boundary::NoopHardwareAdapter;
use nexsend_core::crypto::compute_blake3_hex;
use nexsend_core::discovery::VisibilityMode;
use nexsend_core::error::{CoreError, CoreResult};
use nexsend_core::folder_scanner::scan_paths_for_transfer_cancellable;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::{BeaconKind, UdpDiscoveryNode};
use nexsend_core::net_transport::OutgoingFileSpec;
use nexsend_core::protocol_adapter::ProtocolRegistry;
use nexsend_core::radio_coordinator::BleFastBeacon;
use nexsend_core::runtime::{NexSendRuntime, RuntimeConfig};
use nexsend_core::settings::AppSettings;
use nexsend_core::transfer::{
    sanitize_relative_path, TransferContentKind, TransferItemManifest, TransferStatus,
};
use nexsend_core::transport::TransportKind;
use nexsend_core::web_share::BrowserSharedItem;
use nexsend_core::{
    CoreCommand, CoreEvent, HotspotCredentials, NexSendCore, PlatformHardwareAdapter,
};
use serde::Deserialize;
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::net::SocketAddr;
use std::os::raw::c_char;
use std::panic::AssertUnwindSafe;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{mpsc, Arc, Mutex, OnceLock, RwLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// Monotonically incremented FFI/JNI protocol version verified immediately after
/// `System.loadLibrary("nexsend_ffi")` so stale `.so` mismatches fail fast at startup.
pub const NEXSEND_FFI_ABI_VERSION: i32 = 3;

/// Minimum interval (`~15 Hz`) between non-terminal `TransferProgressUpdated` notifications
/// per `transfer_id` across the JNI boundary.
const PROGRESS_COALESCE_INTERVAL: Duration = Duration::from_millis(65);

/// Debounce window coalescing rapid `nexsend-state.json` writes onto a background task.
const STATE_SAVE_DEBOUNCE: Duration = Duration::from_millis(500);

static NEXT_HANDLE_ID: AtomicUsize = AtomicUsize::new(1);
static HANDLE_REGISTRY: OnceLock<RwLock<HashMap<usize, Arc<NexSendFfiHandle>>>> = OnceLock::new();

fn handle_registry() -> &'static RwLock<HashMap<usize, Arc<NexSendFfiHandle>>> {
    HANDLE_REGISTRY.get_or_init(|| RwLock::new(HashMap::new()))
}

fn register_handle(handle: NexSendFfiHandle) -> usize {
    let id = NEXT_HANDLE_ID.fetch_add(1, Ordering::Relaxed);
    handle_registry()
        .write()
        .unwrap_or_else(|e| e.into_inner())
        .insert(id, Arc::new(handle));
    id
}

fn checkout_handle(id: usize) -> Option<Arc<NexSendFfiHandle>> {
    if id == 0 {
        return None;
    }
    handle_registry()
        .read()
        .unwrap_or_else(|e| e.into_inner())
        .get(&id)
        .cloned()
}

fn unregister_handle(id: usize) -> Option<Arc<NexSendFfiHandle>> {
    if id == 0 {
        return None;
    }
    handle_registry()
        .write()
        .unwrap_or_else(|e| e.into_inner())
        .remove(&id)
}

fn clear_jni_exception(env: &mut JNIEnv) -> bool {
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_clear();
        true
    } else {
        false
    }
}

fn extract_jstring_strict(env: &mut JNIEnv, jstr: &JString) -> Result<String, String> {
    if jstr.is_null() {
        return Err("Null string argument passed across JNI".to_string());
    }
    let res = env.get_string(jstr).map(Into::into);
    if clear_jni_exception(env) {
        return Err("Java exception while reading JNI string".to_string());
    }
    res.map_err(|e| format!("Invalid UTF-8/JNI string: {e}"))
}

fn error_json(msg: &str) -> String {
    serde_json::json!({ "error": msg }).to_string()
}

/// Callback interface implemented by Rust tests or FFI consumers for `CoreEvent` notifications.
pub trait FfiEventListener: Send + Sync {
    fn on_core_event(&self, event_json: String);
}

type SharedJniBridge = Arc<(JavaVM, GlobalRef)>;

/// Optional Kotlin-backed hardware bridge attached via `nativeSetHardwareBridge`.
#[derive(Clone, Default)]
struct JniHardwareSlot {
    jvm: Arc<RwLock<Option<SharedJniBridge>>>,
}

impl JniHardwareSlot {
    fn attach(&self, vm: JavaVM, bridge_ref: GlobalRef) {
        *self.jvm.write().unwrap_or_else(|e| e.into_inner()) = Some(Arc::new((vm, bridge_ref)));
    }

    fn clear(&self) {
        *self.jvm.write().unwrap_or_else(|e| e.into_inner()) = None;
    }

    fn current(&self) -> Option<SharedJniBridge> {
        self.jvm.read().unwrap_or_else(|e| e.into_inner()).clone()
    }
}

impl PlatformHardwareAdapter for JniHardwareSlot {
    fn set_multicast_lock(&self, enabled: bool) -> CoreResult<()> {
        let Some(slot) = self.current() else {
            return NoopHardwareAdapter.set_multicast_lock(enabled);
        };
        let (ref vm, ref obj) = *slot;
        if let Ok(mut env) = vm.attach_current_thread() {
            let _ = env.call_method(
                obj.as_obj(),
                "setMulticastLock",
                "(Z)V",
                &[JValue::Bool(if enabled { JNI_TRUE } else { JNI_FALSE })],
            );
            clear_jni_exception(&mut env);
        }
        Ok(())
    }

    fn set_ble_discovery(&self, enabled: bool, payload_bytes: &[u8]) -> CoreResult<()> {
        let Some(slot) = self.current() else {
            return NoopHardwareAdapter.set_ble_discovery(enabled, payload_bytes);
        };
        let (ref vm, ref obj) = *slot;
        let payload_hex = hex::encode(payload_bytes);
        if let Ok(mut env) = vm.attach_current_thread() {
            let forwarded_bytes = if let Ok(jbytes) = env.byte_array_from_slice(payload_bytes) {
                let jbytes_obj = JObject::from(jbytes);
                let res = env.call_method(
                    obj.as_obj(),
                    "setBleDiscovery",
                    "(Z[B)V",
                    &[
                        JValue::Bool(if enabled { JNI_TRUE } else { JNI_FALSE }),
                        JValue::Object(&jbytes_obj),
                    ],
                );
                !clear_jni_exception(&mut env) && res.is_ok()
            } else {
                clear_jni_exception(&mut env);
                false
            };
            if !forwarded_bytes {
                if let Ok(jhex) = env.new_string(&payload_hex) {
                    let _ = env.call_method(
                        obj.as_obj(),
                        "setBleAdvertising",
                        "(ZLjava/lang/String;)V",
                        &[
                            JValue::Bool(if enabled { JNI_TRUE } else { JNI_FALSE }),
                            JValue::Object(&jhex),
                        ],
                    );
                }
                clear_jni_exception(&mut env);
            }
        }
        Ok(())
    }

    fn start_local_hotspot(&self) -> CoreResult<HotspotCredentials> {
        let Some(slot) = self.current() else {
            return NoopHardwareAdapter.start_local_hotspot();
        };
        let (ref vm, ref obj) = *slot;
        let Ok(mut env) = vm.attach_current_thread() else {
            return Err(CoreError::IoError {
                message: "Failed to attach JVM thread for LocalOnlyHotspot".to_string(),
            });
        };
        let res = env.call_method(
            obj.as_obj(),
            "startLocalHotspotJson",
            "()Ljava/lang/String;",
            &[],
        );
        if clear_jni_exception(&mut env) {
            let _ = self.stop_local_hotspot();
            return Err(CoreError::IoError {
                message: "Android LocalOnlyHotspot threw an exception".to_string(),
            });
        }
        let Ok(val) = res else {
            let _ = self.stop_local_hotspot();
            return Err(CoreError::IoError {
                message: "Android LocalOnlyHotspot invocation failed".to_string(),
            });
        };
        let Ok(jobj) = val.l() else {
            let _ = self.stop_local_hotspot();
            return Err(CoreError::IoError {
                message: "Android LocalOnlyHotspot returned null".to_string(),
            });
        };
        if jobj.is_null() {
            let _ = self.stop_local_hotspot();
            return Err(CoreError::IoError {
                message: "LocalOnlyHotspot unavailable (check Wi-Fi & Location permission)"
                    .to_string(),
            });
        }
        let jstr = JString::from(jobj);
        let json: String = env.get_string(&jstr).map(Into::into).unwrap_or_default();
        clear_jni_exception(&mut env);
        if json.trim().is_empty() {
            let _ = self.stop_local_hotspot();
            return Err(CoreError::IoError {
                message: "LocalOnlyHotspot could not start (verify Wi-Fi & Nearby permission)"
                    .to_string(),
            });
        }
        if let Some(err) = json.strip_prefix("ERROR:") {
            let _ = self.stop_local_hotspot();
            return Err(CoreError::IoError {
                message: err.to_string(),
            });
        }
        serde_json::from_str::<HotspotCredentials>(&json).map_err(|e| {
            // Ensure active SoftAP radio is torn down immediately if JSON deserialization fails.
            let _ = self.stop_local_hotspot();
            CoreError::IoError {
                message: format!("Invalid HotspotCredentials JSON from Android: {e}"),
            }
        })
    }

    fn stop_local_hotspot(&self) -> CoreResult<()> {
        if let Some(slot) = self.current() {
            let (ref vm, ref obj) = *slot;
            if let Ok(mut env) = vm.attach_current_thread() {
                let _ = env.call_method(obj.as_obj(), "stopLocalHotspot", "()V", &[]);
                clear_jni_exception(&mut env);
            }
        }
        Ok(())
    }

    fn query_available_storage_bytes(&self, target_dir: &str) -> CoreResult<u64> {
        let Some(slot) = self.current() else {
            return NoopHardwareAdapter.query_available_storage_bytes(target_dir);
        };
        let (ref vm, ref obj) = *slot;
        let Ok(mut env) = vm.attach_current_thread() else {
            return Err(CoreError::IoError {
                message: "Could not read available storage space".to_string(),
            });
        };
        let Ok(jdir) = env.new_string(target_dir) else {
            clear_jni_exception(&mut env);
            return Err(CoreError::IoError {
                message: "Could not read available storage space".to_string(),
            });
        };
        let call = env.call_method(
            obj.as_obj(),
            "queryAvailableStorageBytes",
            "(Ljava/lang/String;)J",
            &[JValue::Object(&jdir)],
        );
        if clear_jni_exception(&mut env) {
            return Err(CoreError::IoError {
                message: "Could not read available storage space".to_string(),
            });
        }
        match call.and_then(|v| v.j()) {
            Ok(bytes) if bytes >= 0 => Ok(bytes as u64),
            _ => Err(CoreError::IoError {
                message: "Could not read available storage space".to_string(),
            }),
        }
    }
}

/// Messages processed by the dedicated persistent OS event-listener thread.
enum EventWorkerCommand {
    AttachJni { vm: JavaVM, callback_ref: GlobalRef },
    SetRustListener(Arc<dyn FfiEventListener>),
    DeliverEvent(String),
    Shutdown,
}

/// Spawns a single persistent OS thread that attaches to `JavaVM` once for the lifetime
/// of the listener loop, avoiding per-event `spawn_blocking` + `AttachCurrentThread` churn.
fn spawn_persistent_event_thread(
    rx: mpsc::Receiver<EventWorkerCommand>,
) -> std::thread::JoinHandle<()> {
    std::thread::Builder::new()
        .name("nexsend-jni-events".to_string())
        .spawn(move || {
            let mut jni_target: Option<(JavaVM, GlobalRef)> = None;
            let mut jvm_permanently_attached = false;
            let mut rust_listener: Option<Arc<dyn FfiEventListener>> = None;

            while let Ok(cmd) = rx.recv() {
                match cmd {
                    EventWorkerCommand::AttachJni { vm, callback_ref } => {
                        if !jvm_permanently_attached
                            && vm.attach_current_thread_permanently().is_ok()
                        {
                            jvm_permanently_attached = true;
                        }
                        jni_target = Some((vm, callback_ref));
                    }
                    EventWorkerCommand::SetRustListener(listener) => {
                        rust_listener = Some(listener);
                    }
                    EventWorkerCommand::DeliverEvent(event_json) => {
                        if let Some(ref listener) = rust_listener {
                            listener.on_core_event(event_json.clone());
                        }
                        if let Some((ref vm, ref callback_ref)) = jni_target {
                            let env_res = if jvm_permanently_attached {
                                vm.get_env()
                            } else {
                                vm.attach_current_thread_permanently().inspect(|_| {
                                    jvm_permanently_attached = true;
                                })
                            };
                            if let Ok(mut env) = env_res {
                                // Bound local JNI references per event so long-lived thread never overflows ART's local ref table.
                                let _ = env.with_local_frame(8, |env| -> jni::errors::Result<()> {
                                    if let Ok(jstr) = env.new_string(&event_json) {
                                        let _ = env.call_method(
                                            callback_ref.as_obj(),
                                            "onCoreEvent",
                                            "(Ljava/lang/String;)V",
                                            &[JValue::Object(&jstr)],
                                        );
                                    }
                                    clear_jni_exception(env);
                                    Ok(())
                                });
                            }
                        }
                    }
                    EventWorkerCommand::Shutdown => {
                        let maybe_vm = jni_target.take().map(|(vm, _)| vm);
                        drop(rust_listener.take());
                        if jvm_permanently_attached {
                            if let Some(vm) = maybe_vm {
                                // SAFETY: This dedicated OS thread attached itself above and is exiting immediately.
                                unsafe {
                                    vm.detach_current_thread();
                                }
                            }
                        }
                        break;
                    }
                }
            }
        })
        .expect("spawn persistent nexsend-jni-events thread")
}

#[derive(Debug, Deserialize)]
struct BatchStageItemInput {
    file_id: String,
    relative_path: String,
    #[serde(default)]
    local_path: String,
    size_bytes: u64,
    #[serde(default = "default_octet_stream")]
    mime_type: String,
    #[serde(default)]
    content_kind: Option<TransferContentKind>,
    #[serde(default)]
    is_executable_warning: bool,
    #[serde(default)]
    modified_unix_ms: Option<u64>,
    #[serde(default = "default_true")]
    share_on_web: bool,
}

fn default_octet_stream() -> String {
    "application/octet-stream".to_string()
}

fn default_true() -> bool {
    true
}

fn is_throttlable_progress_event(ev: &CoreEvent) -> Option<&str> {
    if let CoreEvent::TransferProgressUpdated { progress } = ev {
        let non_terminal_streaming = matches!(progress.status, TransferStatus::InProgress)
            && (progress.total_bytes == 0 || progress.bytes_transferred < progress.total_bytes);
        if non_terminal_streaming {
            return Some(progress.transfer_id.as_str());
        }
    }
    None
}

fn should_persist_on_event(ev: &CoreEvent) -> bool {
    matches!(
        ev,
        CoreEvent::TransferCompleted { .. }
            | CoreEvent::SettingsUpdated { .. }
            | CoreEvent::IncomingTextReceived { .. }
    )
}

fn build_ble_beacon_for_snapshot(snap: &nexsend_core::boundary::CoreStateSnapshot) -> Option<[u8; 20]> {
    let clean_id: String = snap
        .local_profile
        .device_id
        .chars()
        .filter(|c| c.is_ascii_hexdigit())
        .collect();
    let id_hex = if clean_id.len() >= 16 {
        clean_id[..16].to_ascii_uppercase()
    } else if snap.local_profile.public_key_hex.len() >= 16 {
        snap.local_profile.public_key_hex[..16].to_ascii_uppercase()
    } else {
        format!("{clean_id:0<16}")
    };
    let short_token: String = snap
        .browser_share
        .short_access_code
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .take(7)
        .collect();
    let beacon = BleFastBeacon {
        version: 1,
        platform: snap.local_profile.platform,
        form_factor: snap.local_profile.form_factor,
        device_id_hex: id_hex,
        supports_lan: snap.settings.enable_lan_wifi,
        supports_wifi_direct: snap.settings.enable_wifi_direct,
        supports_hotspot: snap.settings.enable_hotspot,
        short_token,
    };
    beacon.to_bytes().ok()
}

fn sync_multicast_for_core(core: &NexSendCore, hw: &dyn PlatformHardwareAdapter) {
    let snap = core.state_snapshot(current_unix_ms());
    let should_hold = snap.server_running && snap.effective_visibility != VisibilityMode::Hidden;
    let _ = hw.set_multicast_lock(should_hold);
    let should_ble = should_hold && snap.settings.enable_bluetooth;
    if should_ble {
        if let Some(beacon_bytes) = build_ble_beacon_for_snapshot(&snap) {
            let _ = hw.set_ble_discovery(true, &beacon_bytes);
        }
    } else {
        let _ = hw.set_ble_discovery(false, &[]);
    }
}

/// Thread-safe FFI handle wrapping `NexSendCore`, Android hardware bridge, and `NexSendRuntime`.
pub struct NexSendFfiHandle {
    core: NexSendCore,
    data_dir: Option<PathBuf>,
    owns_temp_data_dir: bool,
    tokio_rt: tokio::runtime::Runtime,
    net_runtime: Mutex<Option<NexSendRuntime>>,
    direct_listener: RwLock<Option<Arc<dyn FfiEventListener>>>,
    event_worker_tx: Mutex<Option<mpsc::Sender<EventWorkerCommand>>>,
    event_worker_join: Mutex<Option<std::thread::JoinHandle<()>>>,
    hw_slot: JniHardwareSlot,
    has_event_pump: bool,
    pump_abort: Mutex<Option<tokio::task::AbortHandle>>,
    save_abort: Mutex<Option<tokio::task::AbortHandle>>,
    save_notify: Arc<tokio::sync::Notify>,
    dirty_state: Arc<AtomicBool>,
    transfer_seq: AtomicU64,
    startup_warnings: Mutex<Vec<String>>,
    staged_local_rel_paths: Mutex<HashMap<String, String>>,
}

impl NexSendFfiHandle {
    /// Creates a new Android/FFI core instance without starting background sockets (used in unit tests).
    pub fn new(
        device_name: String,
        is_tablet: bool,
        initial_lan_ip: String,
        hardware_adapter: Option<Arc<dyn PlatformHardwareAdapter>>,
    ) -> Self {
        let settings = AppSettings {
            device_name,
            ..Default::default()
        };
        let form_factor = if is_tablet {
            DeviceFormFactor::Tablet
        } else {
            DeviceFormFactor::Phone
        };

        let hw_slot = JniHardwareSlot::default();
        let hw: Arc<dyn PlatformHardwareAdapter> =
            hardware_adapter.unwrap_or_else(|| Arc::new(hw_slot.clone()));

        let core = NexSendCore::new(
            settings,
            form_factor,
            DevicePlatform::Android,
            initial_lan_ip,
            Some(hw),
        );

        let tokio_rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .expect("build tokio runtime for FFI");

        Self {
            core,
            data_dir: None,
            owns_temp_data_dir: false,
            tokio_rt,
            net_runtime: Mutex::new(None),
            direct_listener: RwLock::new(None),
            event_worker_tx: Mutex::new(None),
            event_worker_join: Mutex::new(None),
            hw_slot,
            has_event_pump: false,
            pump_abort: Mutex::new(None),
            save_abort: Mutex::new(None),
            save_notify: Arc::new(tokio::sync::Notify::new()),
            dirty_state: Arc::new(AtomicBool::new(false)),
            transfer_seq: AtomicU64::new(0),
            startup_warnings: Mutex::new(Vec::new()),
            staged_local_rel_paths: Mutex::new(HashMap::new()),
        }
    }

    /// Loads or initializes persisted state in `data_dir` and launches the live `NexSendRuntime`
    /// background network daemon + persistent event pump + debounced state persistence worker.
    pub fn new_with_live_runtime(
        device_name: String,
        is_tablet: bool,
        initial_lan_ip: String,
        data_dir: PathBuf,
    ) -> Self {
        Self::new_with_live_runtime_inner(device_name, is_tablet, initial_lan_ip, data_dir, false)
    }

    fn new_with_live_runtime_inner(
        device_name: String,
        is_tablet: bool,
        initial_lan_ip: String,
        data_dir: PathBuf,
        owns_temp_data_dir: bool,
    ) -> Self {
        let settings = AppSettings {
            device_name,
            ..Default::default()
        };
        let form_factor = if is_tablet {
            DeviceFormFactor::Tablet
        } else {
            DeviceFormFactor::Phone
        };

        let hw_slot = JniHardwareSlot::default();
        let hw_arc: Arc<dyn PlatformHardwareAdapter> = Arc::new(hw_slot.clone());
        let mut startup_warnings = Vec::new();

        let core = match NexSendCore::load_or_init(
            &data_dir,
            settings.clone(),
            form_factor,
            DevicePlatform::Android,
            initial_lan_ip.clone(),
            Some(hw_arc.clone()),
        ) {
            Ok(loaded) => loaded,
            Err(err) => {
                eprintln!(
                    "nexsend-ffi warning: failed to load persisted state ({err}); preserving backup before reinitializing"
                );
                let state_path = data_dir.join("nexsend-state.json");
                if state_path.exists() {
                    let backup = data_dir.join("nexsend-state.json.corrupt.bak");
                    let _ = std::fs::rename(&state_path, &backup);
                    startup_warnings
                        .push(CoreError::CorruptState.user_message_localized(&settings.locale_code));
                }
                NexSendCore::new(
                    settings,
                    form_factor,
                    DevicePlatform::Android,
                    initial_lan_ip,
                    Some(hw_arc),
                )
            }
        };

        let tokio_rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(3)
            .enable_all()
            .build()
            .expect("build tokio runtime for FFI");

        let mut initial_snap = core.state_snapshot(current_unix_ms());
        let configured_dl = initial_snap.settings.save_rules.default_download_dir.trim();
        let download_dir = if !configured_dl.is_empty()
            && configured_dl != "Downloads/NexSend"
            && std::fs::create_dir_all(configured_dl).is_ok()
        {
            PathBuf::from(configured_dl)
        } else {
            let fallback_dl = data_dir.join("Downloads");
            let _ = std::fs::create_dir_all(&fallback_dl);
            let fallback_str = fallback_dl.to_string_lossy().to_string();
            if initial_snap.settings.save_rules.default_download_dir != fallback_str {
                initial_snap.settings.save_rules.default_download_dir = fallback_str;
                let _ = core.dispatch(
                    CoreCommand::UpdateSettings {
                        settings: initial_snap.settings.clone(),
                    },
                    current_unix_ms(),
                );
            }
            fallback_dl
        };

        let core_clone = core.clone();
        let net_rt = tokio_rt.block_on(async move {
            let snap = core_clone.state_snapshot(current_unix_ms());
            let disc_port = snap.settings.discovery_port;
            let tx_port = snap.settings.transfer_port;
            let web_port = snap.settings.browser_share_port;

            let cfg = RuntimeConfig {
                discovery_bind_addr: SocketAddr::from(([0, 0, 0, 0], disc_port)),
                transfer_bind_addr: SocketAddr::from(([0, 0, 0, 0], tx_port)),
                browser_share_bind_addr: SocketAddr::from(([0, 0, 0, 0], web_port)),
                download_dir: download_dir.clone(),
                heartbeat_interval: Duration::from_secs(2),
            };
            let started = match NexSendRuntime::start(core_clone.clone(), cfg).await {
                Ok(rt) => Some(rt),
                Err(_) => {
                    let fallback_cfg = RuntimeConfig {
                        discovery_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        transfer_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        browser_share_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        download_dir,
                        heartbeat_interval: Duration::from_secs(2),
                    };
                    NexSendRuntime::start(core_clone.clone(), fallback_cfg)
                        .await
                        .ok()
                }
            };

            if let Some(ref rt) = started {
                let actual_disc = rt.discovery_addr.port();
                let actual_xfer = rt.transfer_addr.port();
                let actual_web = rt.browser_share_addr.port();
                if actual_disc != disc_port || actual_xfer != tx_port || actual_web != web_port {
                    let _ = core_clone.dispatch(
                        CoreCommand::UpdateNetworkConfig {
                            multicast_address: snap.settings.multicast_address,
                            discovery_port: actual_disc,
                            transfer_port: actual_xfer,
                            browser_share_port: actual_web,
                            ignore_vpn: snap.settings.ignore_virtual_vpn_interfaces,
                            encryption_enabled: snap.settings.encryption_enabled,
                        },
                        current_unix_ms(),
                    );
                }
            }
            started
        });

        let (worker_tx, worker_rx) = mpsc::channel::<EventWorkerCommand>();
        let worker_join = spawn_persistent_event_thread(worker_rx);

        // Debounced (`500 ms`) background persistence worker.
        let save_notify = Arc::new(tokio::sync::Notify::new());
        let dirty_state = Arc::new(AtomicBool::new(false));
        let save_notify_rx = save_notify.clone();
        let dirty_rx = dirty_state.clone();
        let save_core = core.clone();
        let save_dir = data_dir.clone();
        let save_handle = tokio_rt.spawn(async move {
            loop {
                save_notify_rx.notified().await;
                tokio::time::sleep(STATE_SAVE_DEBOUNCE).await;
                if dirty_rx.swap(false, Ordering::AcqRel) {
                    let c = save_core.clone();
                    let d = save_dir.clone();
                    let _ = tokio::task::spawn_blocking(move || {
                        let _ = c.save_to_dir(&d);
                    })
                    .await;
                }
            }
        });

        // Async event pump with 15 Hz (`65 ms`) per-transfer progress coalescing
        // and automatic MulticastLock synchronization.
        let mut rx = core.subscribe_events();
        let pump_worker_tx = worker_tx.clone();
        let pump_core = core.clone();
        let pump_hw = hw_slot.clone();
        let pump_dirty = dirty_state.clone();
        let pump_save_notify = save_notify.clone();
        let pump_handle = tokio_rt.spawn(async move {
            let mut last_progress_emit: HashMap<String, tokio::time::Instant> = HashMap::new();
            let mut pending_progress: HashMap<String, CoreEvent> = HashMap::new();

            loop {
                let next_flush_deadline = if pending_progress.is_empty() {
                    None
                } else {
                    pending_progress
                        .keys()
                        .filter_map(|tid| last_progress_emit.get(tid))
                        .map(|last| *last + PROGRESS_COALESCE_INTERVAL)
                        .min()
                };

                tokio::select! {
                    biased;
                    recv_res = rx.recv() => {
                        let ev = match recv_res {
                            Ok(ev) => ev,
                            Err(tokio::sync::broadcast::error::RecvError::Lagged(skipped)) => {
                                eprintln!(
                                    "nexsend-ffi warning: broadcast listener lagged by {skipped} events; continuing pump"
                                );
                                continue;
                            }
                            Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                        };

                        if matches!(ev, CoreEvent::VisibilityChanged { .. }) {
                            sync_multicast_for_core(&pump_core, &pump_hw);
                        }

                        if should_persist_on_event(&ev) {
                            pump_dirty.store(true, Ordering::Release);
                            pump_save_notify.notify_one();
                        }

                        if let Some(tid) = is_throttlable_progress_event(&ev) {
                            let now = tokio::time::Instant::now();
                            let can_emit_now = last_progress_emit
                                .get(tid)
                                .map(|last| now.duration_since(*last) >= PROGRESS_COALESCE_INTERVAL)
                                .unwrap_or(true);
                            if can_emit_now {
                                let tid_owned = tid.to_string();
                                last_progress_emit.insert(tid_owned.clone(), now);
                                pending_progress.remove(&tid_owned);
                                if let Ok(json) = serde_json::to_string(&ev) {
                                    let _ = pump_worker_tx.send(EventWorkerCommand::DeliverEvent(json));
                                }
                            } else {
                                pending_progress.insert(tid.to_string(), ev);
                            }
                            continue;
                        }

                        // Terminal, state-transition, or prompt events clear any buffered progress for that transfer
                        // and forward immediately without throttling!
                        match &ev {
                            CoreEvent::TransferCompleted { transfer_id, .. }
                            | CoreEvent::TransferFailed { transfer_id, .. } => {
                                pending_progress.remove(transfer_id);
                                last_progress_emit.remove(transfer_id);
                            }
                            CoreEvent::TransferProgressUpdated { progress } => {
                                pending_progress.remove(&progress.transfer_id);
                                last_progress_emit.insert(
                                    progress.transfer_id.clone(),
                                    tokio::time::Instant::now(),
                                );
                            }
                            _ => {}
                        }

                        if let Ok(json) = serde_json::to_string(&ev) {
                            let _ = pump_worker_tx.send(EventWorkerCommand::DeliverEvent(json));
                        }
                    }
                    _ = async {
                        if let Some(deadline) = next_flush_deadline {
                            tokio::time::sleep_until(deadline).await;
                        } else {
                            std::future::pending::<()>().await;
                        }
                    } => {
                        let now = tokio::time::Instant::now();
                        let ready_ids: Vec<String> = pending_progress
                            .keys()
                            .filter(|tid| {
                                last_progress_emit
                                    .get(*tid)
                                    .map(|last| now.duration_since(*last) >= PROGRESS_COALESCE_INTERVAL)
                                    .unwrap_or(true)
                            })
                            .cloned()
                            .collect();
                        for tid in ready_ids {
                            if let Some(ev) = pending_progress.remove(&tid) {
                                last_progress_emit.insert(tid, now);
                                if let Ok(json) = serde_json::to_string(&ev) {
                                    let _ = pump_worker_tx.send(EventWorkerCommand::DeliverEvent(json));
                                }
                            }
                        }
                    }
                }
            }
        });

        Self {
            core,
            data_dir: Some(data_dir),
            owns_temp_data_dir,
            tokio_rt,
            net_runtime: Mutex::new(net_rt),
            direct_listener: RwLock::new(None),
            event_worker_tx: Mutex::new(Some(worker_tx)),
            event_worker_join: Mutex::new(Some(worker_join)),
            hw_slot,
            has_event_pump: true,
            pump_abort: Mutex::new(Some(pump_handle.abort_handle())),
            save_abort: Mutex::new(Some(save_handle.abort_handle())),
            save_notify,
            dirty_state,
            transfer_seq: AtomicU64::new(0),
            startup_warnings: Mutex::new(startup_warnings),
            staged_local_rel_paths: Mutex::new(HashMap::new()),
        }
    }

    /// Replaces registered listeners with a single Rust/FFI listener (avoids duplicates across recompositions).
    pub fn set_single_event_listener(&self, listener: Arc<dyn FfiEventListener>) {
        *self
            .direct_listener
            .write()
            .unwrap_or_else(|e| e.into_inner()) = Some(listener.clone());
        if let Some(ref tx) = *self
            .event_worker_tx
            .lock()
            .unwrap_or_else(|e| e.into_inner())
        {
            let _ = tx.send(EventWorkerCommand::SetRustListener(listener));
        }
        self.flush_startup_warnings_sync_or_worker(false);
    }

    fn set_jni_event_listener(&self, vm: JavaVM, callback_ref: GlobalRef) {
        if let Some(ref tx) = *self
            .event_worker_tx
            .lock()
            .unwrap_or_else(|e| e.into_inner())
        {
            let _ = tx.send(EventWorkerCommand::AttachJni { vm, callback_ref });
        }
        self.flush_startup_warnings_sync_or_worker(true);
    }

    fn flush_startup_warnings_sync_or_worker(&self, via_worker: bool) {
        let warnings: Vec<String> = {
            let mut guard = self
                .startup_warnings
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            std::mem::take(&mut *guard)
        };
        if warnings.is_empty() {
            return;
        }
        let events: Vec<CoreEvent> = warnings
            .into_iter()
            .map(|user_message| CoreEvent::ErrorBanner { user_message })
            .collect();
        if via_worker {
            if let Some(ref tx) = *self
                .event_worker_tx
                .lock()
                .unwrap_or_else(|e| e.into_inner())
            {
                for ev in &events {
                    if let Ok(json) = serde_json::to_string(ev) {
                        let _ = tx.send(EventWorkerCommand::DeliverEvent(json));
                    }
                }
            }
        } else {
            self.notify_direct_listener(&events);
        }
    }

    /// Synchronizes Android `WifiManager.MulticastLock` with `server_running && effective_visibility != Hidden`.
    pub fn sync_multicast_lock(&self) {
        sync_multicast_for_core(&self.core, &self.hw_slot);
    }

    fn request_debounced_save(&self) {
        if self.data_dir.is_some() {
            self.dirty_state.store(true, Ordering::Release);
            self.save_notify.notify_one();
        }
    }

    /// Returns the live `nexsend://pair?...` URI directly from `NexSendCore`.
    pub fn local_pairing_uri(&self) -> String {
        self.core.local_pairing_uri()
    }

    /// Returns the complete current state snapshot as JSON for hydrating Compose `StateFlow`.
    pub fn state_snapshot_json(&self) -> String {
        let snap = self.core.state_snapshot(current_unix_ms());
        serde_json::to_string(&snap).unwrap_or_else(|_| "{}".to_string())
    }

    /// Dispatches a serialized `CoreCommand` from Kotlin, schedules debounced persistence,
    /// syncs hardware locks, and notifies listeners if no async pump is running.
    pub fn dispatch_command_json(&self, command_json: &str) -> Result<String, String> {
        let locale = self
            .core
            .state_snapshot(current_unix_ms())
            .settings
            .locale_code;
        let cmd: CoreCommand = serde_json::from_str(command_json).map_err(|e| {
            eprintln!("nexsend-ffi invalid command JSON: {e}");
            CoreError::ActionUnavailable {
                message: "Could not understand that action payload.".to_string(),
            }
            .user_message_localized(&locale)
        })?;

        let is_start_hotspot = matches!(cmd, CoreCommand::StartGuidedHotspot);
        let is_clear_staged = matches!(cmd, CoreCommand::ClearStagedItems);
        let syncs_multicast = matches!(
            cmd,
            CoreCommand::SetVisibilityMode { .. }
                | CoreCommand::EnableEveryoneForTenMinutes
                | CoreCommand::SetServerRunning { .. }
                | CoreCommand::UpdateSettings { .. }
        );

        let dispatch_res = if let CoreCommand::ConnectByManualCode { ref code } = cmd {
            let udp_node = {
                let rt_guard = self.net_runtime.lock().unwrap_or_else(|e| e.into_inner());
                rt_guard.as_ref().map(|rt| rt.udp_node())
            };
            self.tokio_rt
                .block_on(UdpDiscoveryNode::connect_by_manual_code_with_probe(
                    &self.core,
                    udp_node.as_deref(),
                    code,
                    current_unix_ms,
                ))
        } else {
            self.core.dispatch(cmd, current_unix_ms())
        };

        let events = match dispatch_res {
            Ok(ev) => ev,
            Err(err) => {
                if is_start_hotspot {
                    let _ = self.hw_slot.stop_local_hotspot();
                }
                return Err(err.user_message_localized(&locale));
            }
        };

        if is_clear_staged {
            self.staged_local_rel_paths
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clear();
        }

        if syncs_multicast {
            self.sync_multicast_lock();
        }

        self.request_debounced_save();

        if !self.has_event_pump {
            self.notify_direct_listener(&events);
        }
        serde_json::to_string(&events).map_err(|e| {
            eprintln!("nexsend-ffi failed to serialize events: {e}");
            CoreError::IoError {
                message: e.to_string(),
            }
            .user_message_localized(&locale)
        })
    }

    /// Stages multiple outgoing items and optional Web Share entries in a single FFI call without
    /// `O(N²)` per-file `nexsend-state.json` serialization or `fsync` storms.
    pub fn stage_items_batch_json(&self, batch_json: &str) -> Result<String, String> {
        let now = current_unix_ms();
        let locale = self.core.state_snapshot(now).settings.locale_code;
        let items: Vec<BatchStageItemInput> = serde_json::from_str(batch_json).map_err(|e| {
            eprintln!("nexsend-ffi invalid batch stage JSON: {e}");
            CoreError::ActionUnavailable {
                message: "Invalid batch staging payload.".to_string(),
            }
            .user_message_localized(&locale)
        })?;

        let mut staged_count = 0usize;
        let mut new_rel_paths: Vec<(String, String)> = Vec::new();
        for entry in items {
            if entry.file_id.trim().is_empty() || entry.relative_path.trim().is_empty() {
                continue;
            }
            if !entry.local_path.trim().is_empty() {
                if let Ok(clean_rel) = sanitize_relative_path(&entry.relative_path) {
                    new_rel_paths.push((entry.local_path.clone(), clean_rel));
                }
            }
            let size_bytes = entry.size_bytes.max(1);
            let total_chunks = size_bytes.div_ceil(262_144).max(1) as u32;
            let manifest = TransferItemManifest {
                file_id: entry.file_id.clone(),
                relative_path: entry.relative_path.clone(),
                size_bytes,
                mime_type: entry.mime_type.clone(),
                content_kind: entry.content_kind.unwrap_or(TransferContentKind::File),
                total_chunks,
                full_file_blake3_hex: "0".repeat(64),
                thumbnail_base64: None,
                is_executable_warning: entry.is_executable_warning,
                modified_unix_ms: entry.modified_unix_ms,
            };
            let _ = self
                .core
                .dispatch(CoreCommand::StageSendItem { item: manifest }, now);
            if entry.share_on_web && !entry.local_path.is_empty() {
                let web_item = BrowserSharedItem {
                    item_id: entry.file_id,
                    display_name: entry.relative_path,
                    local_path: entry.local_path,
                    size_bytes,
                    mime_type: entry.mime_type,
                    is_folder: false,
                };
                let _ = self
                    .core
                    .dispatch(CoreCommand::AddBrowserSharedItem { item: web_item }, now);
            }
            staged_count += 1;
        }

        if !new_rel_paths.is_empty() {
            let mut guard = self
                .staged_local_rel_paths
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            for (local_path, clean_rel) in new_rel_paths {
                insert_path_mapping(&mut guard, &local_path, &clean_rel);
            }
        }

        self.request_debounced_save();
        Ok(serde_json::json!({ "staged_count": staged_count }).to_string())
    }

    /// Broadcasts UDP discovery `Probe` beacons across multicast, broadcast, and local subnet (`/24`).
    pub fn trigger_network_scan(&self, subnet_prefix: &str) -> bool {
        let snap = self.core.state_snapshot(current_unix_ms());
        let disc_port = snap.settings.discovery_port;
        let mcast_ip: [u8; 4] = snap
            .settings
            .multicast_address
            .parse::<std::net::Ipv4Addr>()
            .map(|ip| ip.octets())
            .unwrap_or([224, 0, 0, 167]);
        let prefix = subnet_prefix.trim().trim_end_matches('.').to_string();

        // Clone Arc<UdpDiscoveryNode> and release net_runtime lock immediately so shutdown_runtime never deadlocks.
        let scanner_parts = {
            let rt_guard = self.net_runtime.lock().unwrap_or_else(|e| e.into_inner());
            rt_guard
                .as_ref()
                .map(|rt| (rt.udp_node(), rt.transfer_addr.port()))
        };
        let Some((udp_node, tx_port)) = scanner_parts else {
            return false;
        };

        let identity = self.core.local_identity();
        let room = self.core.active_room_code();
        let short_code = Some(self.core.local_short_access_code());
        self.tokio_rt.block_on(async move {
            let bcast = SocketAddr::from(([255, 255, 255, 255], disc_port));
            let _ = udp_node
                .send_beacon_with_identity_and_code(
                    BeaconKind::Probe,
                    bcast,
                    &identity,
                    tx_port,
                    room.clone(),
                    short_code.clone(),
                )
                .await;
            let mcast = SocketAddr::from((mcast_ip, disc_port));
            let _ = udp_node
                .send_beacon_with_identity_and_code(
                    BeaconKind::Probe,
                    mcast,
                    &identity,
                    tx_port,
                    room.clone(),
                    short_code.clone(),
                )
                .await;

            let parts: Vec<u8> = prefix
                .split('.')
                .filter_map(|p| p.parse::<u8>().ok())
                .collect();
            if parts.len() == 3 {
                let subnet_bcast = SocketAddr::from(([parts[0], parts[1], parts[2], 255], disc_port));
                let _ = udp_node
                    .send_beacon_with_identity_and_code(
                        BeaconKind::Probe,
                        subnet_bcast,
                        &identity,
                        tx_port,
                        room.clone(),
                        short_code.clone(),
                    )
                    .await;
                udp_node
                    .scan_subnet_with_identity_and_code(
                        &identity,
                        tx_port,
                        [parts[0], parts[1], parts[2]],
                        disc_port,
                        room,
                        short_code,
                    )
                    .await;
            }
            true
        })
    }

    /// Registers a queued outgoing file transfer immediately and spawns non-blocking execution
    /// on the Tokio runtime so callers receive the authoritative `transfer_id` right away
    /// and can cancel/pause during pre-flight scanning, hashing, or TCP connect.
    pub fn start_send_files_async(
        &self,
        target_addr_str: &str,
        paths: &[PathBuf],
    ) -> Result<String, String> {
        let now = current_unix_ms();
        let snap = self.core.state_snapshot(now);
        let locale = snap.settings.locale_code.clone();
        let reg = ProtocolRegistry::with_default_adapters();
        let target = reg
            .resolve_target_for_endpoint(&self.core, target_addr_str)
            .map_err(|e| {
                eprintln!("nexsend-ffi invalid target address '{target_addr_str}': {e}");
                e.user_message_localized(&locale)
            })?;
        if paths.is_empty() {
            return Err(CoreError::ActionUnavailable {
                message: "Select at least one file or folder to send.".to_string(),
            }
            .user_message_localized(&locale));
        }

        let seq = self.transfer_seq.fetch_add(1, Ordering::Relaxed);
        let tx_id = format!("tx-{}-{seq}", current_unix_ms());
        let is_socket_target = target.socket_addr().is_ok();
        let peer_id = target
            .device_id
            .clone()
            .unwrap_or_else(|| target_addr_str.to_string());
        let peer_name = target
            .display_name
            .clone()
            .unwrap_or_else(|| target.endpoint.clone());
        let transport_kind = if is_socket_target {
            TransportKind::Lan
        } else {
            TransportKind::Relay
        };

        let mut rel_map = staged_relative_path_map(&self.core);
        {
            let local_map = self
                .staged_local_rel_paths
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clone();
            rel_map.extend(local_map);
        }
        let placeholder_manifests: Vec<TransferItemManifest> = paths
            .iter()
            .enumerate()
            .map(|(idx, p)| {
                let name = lookup_rel_path(&rel_map, p).unwrap_or_else(|| {
                    p.file_name()
                        .and_then(|n| n.to_str())
                        .unwrap_or("Item")
                        .to_string()
                });
                let size_bytes = std::fs::metadata(p).map(|m| m.len()).unwrap_or(0);
                TransferItemManifest {
                    file_id: format!("pending-{idx}"),
                    relative_path: name,
                    size_bytes,
                    mime_type: "application/octet-stream".to_string(),
                    content_kind: TransferContentKind::File,
                    total_chunks: 1,
                    full_file_blake3_hex: String::new(),
                    thumbnail_base64: None,
                    is_executable_warning: false,
                    modified_unix_ms: None,
                }
            })
            .collect();

        self.core.register_queued_outgoing_transfer(
            &tx_id,
            &peer_id,
            &peer_name,
            transport_kind,
            placeholder_manifests,
            now,
        );

        let core_clone = self.core.clone();
        let dirty_clone = self.dirty_state.clone();
        let notify_clone = self.save_notify.clone();
        let paths_vec = paths.to_vec();
        let tx_spawn = tx_id.clone();
        let err_locale = locale;
        let scan_chunk = if !is_socket_target {
            64 * 1024
        } else if snap.settings.speed_boost_enabled {
            TransportKind::Lan.recommended_chunk_bytes()
        } else {
            64 * 1024
        };

        self.tokio_rt.spawn(async move {
            let scanned = match scan_paths_for_transfer_cancellable(&paths_vec, scan_chunk, || {
                core_clone.is_transfer_stopped(&tx_spawn)
            })
            .await
            {
                Ok(items) => items,
                Err(e) => {
                    core_clone.fail_transfer(&tx_spawn, e.user_message_localized(&err_locale));
                    return;
                }
            };
            let mut specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();
            apply_staged_relative_paths(&mut specs, &rel_map);
            let send_res = reg
                .send_files_to_target(&core_clone, &target, &tx_spawn, &specs, 0)
                .await
                .map(|_| ());
            match send_res {
                Ok(()) => {
                    dirty_clone.store(true, Ordering::Release);
                    notify_clone.notify_one();
                }
                Err(e) => {
                    core_clone.fail_transfer(&tx_spawn, e.user_message_localized(&err_locale));
                }
            }
        });

        Ok(serde_json::json!({
            "transfer_id": tx_id,
        })
        .to_string())
    }

    /// Registers a queued outgoing text snippet transfer immediately and spawns non-blocking
    /// delivery on the Tokio runtime, returning the authoritative `transfer_id` right away.
    pub fn start_send_text_async(
        &self,
        target_addr_str: &str,
        text_content: &str,
    ) -> Result<String, String> {
        let now = current_unix_ms();
        let snap = self.core.state_snapshot(now);
        let locale = snap.settings.locale_code.clone();
        let reg = ProtocolRegistry::with_default_adapters();
        let target = reg
            .resolve_target_for_endpoint(&self.core, target_addr_str)
            .map_err(|e| {
                eprintln!("nexsend-ffi invalid target address '{target_addr_str}': {e}");
                e.user_message_localized(&locale)
            })?;
        if text_content.trim().is_empty() {
            return Err(CoreError::ActionUnavailable {
                message: "Provide non-empty text to send.".to_string(),
            }
            .user_message_localized(&locale));
        }

        let seq = self.transfer_seq.fetch_add(1, Ordering::Relaxed);
        let tx_id = format!("tx-txt-{}-{seq}", current_unix_ms());
        let is_socket_target = target.socket_addr().is_ok();
        let peer_id = target
            .device_id
            .clone()
            .unwrap_or_else(|| target_addr_str.to_string());
        let peer_name = target
            .display_name
            .clone()
            .unwrap_or_else(|| target.endpoint.clone());
        let transport_kind = if is_socket_target {
            TransportKind::Lan
        } else {
            TransportKind::Relay
        };

        let raw_bytes = text_content.as_bytes();
        let manifest = TransferItemManifest {
            file_id: format!("txt-{now}"),
            relative_path: format!("Received_Note_{now}.txt"),
            size_bytes: raw_bytes.len() as u64,
            mime_type: "text/plain".to_string(),
            content_kind: TransferContentKind::TextOrLink,
            total_chunks: 1,
            full_file_blake3_hex: compute_blake3_hex(raw_bytes),
            thumbnail_base64: None,
            is_executable_warning: false,
            modified_unix_ms: Some(now),
        };
        self.core.register_queued_outgoing_transfer(
            &tx_id,
            &peer_id,
            &peer_name,
            transport_kind,
            vec![manifest],
            now,
        );

        let core_clone = self.core.clone();
        let dirty_clone = self.dirty_state.clone();
        let notify_clone = self.save_notify.clone();
        let msg = text_content.to_string();
        let tx_spawn = tx_id.clone();
        let err_locale = locale;
        self.tokio_rt.spawn(async move {
            let send_res = reg
                .send_text_to_target(&core_clone, &target, &tx_spawn, &msg)
                .await
                .map(|_| ());
            match send_res {
                Ok(()) => {
                    dirty_clone.store(true, Ordering::Release);
                    notify_clone.notify_one();
                }
                Err(e) => {
                    core_clone.fail_transfer(&tx_spawn, e.user_message_localized(&err_locale));
                }
            }
        });

        Ok(serde_json::json!({
            "transfer_id": tx_id,
        })
        .to_string())
    }

    /// Gracefully shuts down the background network daemon, detaches the persistent JNI listener
    /// thread, and flushes persisted state to disk immediately.
    pub fn shutdown_runtime(&self) {
        if let Some(abort) = self
            .pump_abort
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            abort.abort();
        }
        if let Some(abort) = self
            .save_abort
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            abort.abort();
        }
        *self
            .direct_listener
            .write()
            .unwrap_or_else(|e| e.into_inner()) = None;

        if let Some(tx) = self
            .event_worker_tx
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            let _ = tx.send(EventWorkerCommand::Shutdown);
        }
        if let Some(join) = self
            .event_worker_join
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            if join.thread().id() != std::thread::current().id() {
                let _ = join.join();
            }
        }

        let _ = self.hw_slot.set_ble_discovery(false, &[]);
        let _ = self.hw_slot.set_multicast_lock(false);
        let _ = self.hw_slot.stop_local_hotspot();
        self.hw_slot.clear();

        let rt_opt = self
            .net_runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take();
        if let Some(rt) = rt_opt {
            self.tokio_rt.block_on(rt.shutdown());
        }
        self.dirty_state.store(false, Ordering::Release);
        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }
    }

    fn cleanup_owned_temp_dir(&self) {
        if self.owns_temp_data_dir {
            if let Some(ref dir) = self.data_dir {
                let _ = std::fs::remove_dir_all(dir);
            }
        }
    }

    /// Underlying `NexSendCore` reference for direct Rust consumers.
    pub fn core(&self) -> &NexSendCore {
        &self.core
    }

    fn notify_direct_listener(&self, events: &[CoreEvent]) {
        let listener_opt = self
            .direct_listener
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        let Some(listener) = listener_opt else {
            return;
        };
        for ev in events {
            if let Ok(json) = serde_json::to_string(ev) {
                listener.on_core_event(json);
            }
        }
    }
}

/// Streams a detached Unix/Android file descriptor (`ParcelFileDescriptor.detachFd()`) directly
/// into `dst_path` using native kernel I/O without JVM `byte[]` bounce buffers, closing the FD on completion.
#[cfg(unix)]
pub fn copy_detached_fd_to_path(raw_fd: i32, dst_path: &Path) -> Result<u64, String> {
    use std::io::{BufReader, BufWriter, Write};
    use std::os::unix::io::FromRawFd;

    if raw_fd < 0 {
        return Err("Invalid file descriptor".to_string());
    }
    // SAFETY: Caller detached `raw_fd` and transferred exclusive ownership to Rust.
    let src_file = unsafe { std::fs::File::from_raw_fd(raw_fd) };
    if let Some(parent) = dst_path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let dst_file = std::fs::File::create(dst_path)
        .map_err(|e| format!("Failed to create staged destination file: {e}"))?;
    let mut reader = BufReader::with_capacity(256 * 1024, src_file);
    let mut writer = BufWriter::with_capacity(256 * 1024, dst_file);
    let copied = std::io::copy(&mut reader, &mut writer)
        .map_err(|e| format!("Failed to copy from detached file descriptor: {e}"))?;
    writer
        .flush()
        .map_err(|e| format!("Failed to flush staged file: {e}"))?;
    Ok(copied)
}

#[cfg(not(unix))]
pub fn copy_detached_fd_to_path(raw_fd: i32, _dst_path: &Path) -> Result<u64, String> {
    Err(format!(
        "Detached file descriptor staging (fd={raw_fd}) is only supported on Unix/Android"
    ))
}

fn insert_path_mapping(map: &mut HashMap<String, String>, local_path: &str, clean_rel: &str) {
    if local_path.trim().is_empty() {
        return;
    }
    map.insert(local_path.to_string(), clean_rel.to_string());
    if let Ok(canon) = std::fs::canonicalize(local_path) {
        let canon_str = canon.to_string_lossy().to_string();
        if canon_str != local_path {
            map.insert(canon_str, clean_rel.to_string());
        }
    }
}

fn lookup_rel_path(rel_map: &HashMap<String, String>, disk_path: &Path) -> Option<String> {
    let key = disk_path.to_string_lossy();
    if let Some(rel) = rel_map.get(key.as_ref()) {
        return Some(rel.clone());
    }
    if let Ok(canon) = std::fs::canonicalize(disk_path) {
        let canon_key = canon.to_string_lossy();
        if let Some(rel) = rel_map.get(canon_key.as_ref()) {
            return Some(rel.clone());
        }
    }
    None
}

fn staged_relative_path_map(core: &NexSendCore) -> HashMap<String, String> {
    let snap = core.state_snapshot(current_unix_ms());
    let mut map = HashMap::new();
    for item in snap.browser_share.shared_items {
        if item.local_path.is_empty() {
            continue;
        }
        if let Ok(clean) = sanitize_relative_path(&item.display_name) {
            insert_path_mapping(&mut map, &item.local_path, &clean);
        }
    }
    map
}

fn apply_staged_relative_paths(
    specs: &mut [OutgoingFileSpec],
    rel_map: &HashMap<String, String>,
) {
    for spec in specs {
        if let Some(rel) = lookup_rel_path(rel_map, &spec.local_disk_path) {
            if rel != spec.relative_path {
                spec.relative_path = rel;
                if spec.content_kind != TransferContentKind::Directory {
                    spec.mime_type =
                        nexsend_core::folder_scanner::guess_mime_type(&spec.relative_path);
                    spec.content_kind = if spec.relative_path.contains('/') {
                        TransferContentKind::FolderItem
                    } else if spec.mime_type.starts_with("image/")
                        || spec.mime_type.starts_with("video/")
                    {
                        TransferContentKind::PhotoOrVideo
                    } else {
                        TransferContentKind::File
                    };
                }
            }
        }
    }
}

fn current_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

pub use nexsend_core::boundary::NoopHardwareAdapter as DefaultFfiHardwareAdapter;
pub type FfiHotspotCredentials = HotspotCredentials;
pub type FfiResult<T> = CoreResult<T>;

fn new_jstring_safe(env: &mut JNIEnv, text: String) -> jstring {
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => {
            clear_jni_exception(env);
            std::ptr::null_mut()
        }
    }
}

// ============================================================================
// C-ABI Entrypoints
// ============================================================================

#[no_mangle]
pub extern "C" fn nexsend_ffi_abi_version() -> i32 {
    NEXSEND_FFI_ABI_VERSION
}

/// # Safety
/// `device_name_ptr` and `lan_ip_ptr` must be either null or valid NUL-terminated UTF-8 C strings.
#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_create(
    device_name_ptr: *const c_char,
    is_tablet: bool,
    lan_ip_ptr: *const c_char,
) -> *mut NexSendFfiHandle {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let device_name = if device_name_ptr.is_null() {
            "Android Device".to_string()
        } else {
            CStr::from_ptr(device_name_ptr)
                .to_string_lossy()
                .to_string()
        };
        let lan_ip = if lan_ip_ptr.is_null() {
            "127.0.0.1".to_string()
        } else {
            CStr::from_ptr(lan_ip_ptr).to_string_lossy().to_string()
        };

        let data_dir = std::env::temp_dir().join(format!(
            "nexsend_capi_{}_{}_{}",
            std::process::id(),
            current_unix_ms(),
            NEXT_HANDLE_ID.load(Ordering::Relaxed)
        ));
        let id = register_handle(NexSendFfiHandle::new_with_live_runtime_inner(
            device_name,
            is_tablet,
            lan_ip,
            data_dir,
            true,
        ));
        id as *mut NexSendFfiHandle
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// `handle_ptr` must be a valid handle returned by `nexsend_ffi_create` and not freed more than once.
#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_destroy(handle_ptr: *mut NexSendFfiHandle) {
    let _ = std::panic::catch_unwind(AssertUnwindSafe(|| {
        if let Some(handle) = unregister_handle(handle_ptr as usize) {
            handle.shutdown_runtime();
            handle.cleanup_owned_temp_dir();
        }
    }));
}

/// # Safety
/// `handle_ptr` must point to an active handle registered by `nexsend_ffi_create`.
#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_get_snapshot_json(
    handle_ptr: *const NexSendFfiHandle,
) -> *mut c_char {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Some(handle) = checkout_handle(handle_ptr as usize) else {
            return std::ptr::null_mut();
        };
        let json = handle.state_snapshot_json();
        CString::new(json)
            .map(CString::into_raw)
            .unwrap_or(std::ptr::null_mut())
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// `handle_ptr` must be an active handle and `command_json_ptr` must be null or a valid C string.
#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_dispatch_command_json(
    handle_ptr: *const NexSendFfiHandle,
    command_json_ptr: *const c_char,
) -> *mut c_char {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let (Some(handle), false) = (
            checkout_handle(handle_ptr as usize),
            command_json_ptr.is_null(),
        ) else {
            return std::ptr::null_mut();
        };
        let cmd_str = CStr::from_ptr(command_json_ptr).to_string_lossy();
        let payload = match handle.dispatch_command_json(&cmd_str) {
            Ok(events_json) => events_json,
            Err(err_msg) => error_json(&err_msg),
        };
        CString::new(payload)
            .map(CString::into_raw)
            .unwrap_or(std::ptr::null_mut())
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// `str_ptr` must be null or a pointer previously allocated by an FFI C string getter.
#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_free_string(str_ptr: *mut c_char) {
    let _ = std::panic::catch_unwind(AssertUnwindSafe(|| {
        if !str_ptr.is_null() {
            drop(CString::from_raw(str_ptr));
        }
    }));
}

// ============================================================================
// Android JNI Entrypoints (`app.nexsend.bridge.NexSendNative`)
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeAbiProtocolVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    NEXSEND_FFI_ABI_VERSION as jint
}

#[no_mangle]
pub extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeCreate(
    mut env: JNIEnv,
    _class: JClass,
    device_name: JString,
    is_tablet: jboolean,
    lan_ip: JString,
    data_dir: JString,
) -> jlong {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let name = extract_jstring_strict(&mut env, &device_name)
            .unwrap_or_else(|_| "NexSend Android".to_string());
        let ip =
            extract_jstring_strict(&mut env, &lan_ip).unwrap_or_else(|_| "127.0.0.1".to_string());
        let dir = extract_jstring_strict(&mut env, &data_dir)
            .unwrap_or_else(|_| "/data/local/tmp".to_string());

        let id = register_handle(NexSendFfiHandle::new_with_live_runtime(
            name,
            is_tablet == JNI_TRUE,
            ip,
            PathBuf::from(dir),
        ));
        id as jlong
    }))
    .unwrap_or(0)
}

/// # Safety
/// Caller must pass a valid JNI environment, active `handle_ptr`, and live callback object.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeSetEventListener(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    callback_obj: JObject,
) {
    let _ = std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Some(handle) = checkout_handle(handle_ptr as usize) else {
            return;
        };
        if callback_obj.is_null() {
            return;
        }
        match (env.get_java_vm(), env.new_global_ref(callback_obj)) {
            (Ok(vm), Ok(callback_ref)) => {
                handle.set_jni_event_listener(vm, callback_ref);
            }
            _ => {
                clear_jni_exception(&mut env);
            }
        }
    }));
}

/// # Safety
/// Caller must pass a valid JNI environment, active `handle_ptr`, and live bridge object.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeSetHardwareBridge(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    bridge_obj: JObject,
) {
    let _ = std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Some(handle) = checkout_handle(handle_ptr as usize) else {
            return;
        };
        if bridge_obj.is_null() {
            return;
        }
        match (env.get_java_vm(), env.new_global_ref(bridge_obj)) {
            (Ok(vm), Ok(bridge_ref)) => {
                handle.hw_slot.attach(vm, bridge_ref);
                // Immediately synchronize Android MulticastLock once Kotlin hardware bridge is wired.
                handle.sync_multicast_lock();
            }
            _ => {
                clear_jni_exception(&mut env);
            }
        }
    }));
}

/// # Safety
/// Caller must pass a valid JNI environment and `handle_ptr` from `nativeCreate`.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeGetSnapshotJson(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let json = if let Some(handle) = checkout_handle(handle_ptr as usize) {
            handle.state_snapshot_json()
        } else {
            "{}".to_string()
        };
        new_jstring_safe(&mut env, json)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass a valid JNI environment, `handle_ptr`, and valid JNI string arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeDispatchCommandJson(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    command_json: JString,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Some(handle) = checkout_handle(handle_ptr as usize) else {
            return new_jstring_safe(&mut env, error_json("Native core is closed"));
        };
        let resp = match extract_jstring_strict(&mut env, &command_json) {
            Ok(cmd_str) => match handle.dispatch_command_json(&cmd_str) {
                Ok(events) => events,
                Err(err) => error_json(&err),
            },
            Err(err) => error_json(&err),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass a valid JNI environment, `handle_ptr`, and valid JSON array string.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeStageItemsBatchJson(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    batch_json: JString,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Some(handle) = checkout_handle(handle_ptr as usize) else {
            return new_jstring_safe(&mut env, error_json("Native core is closed"));
        };
        let resp = match extract_jstring_strict(&mut env, &batch_json) {
            Ok(raw) => match handle.stage_items_batch_json(&raw) {
                Ok(ok_json) => ok_json,
                Err(err) => error_json(&err),
            },
            Err(err) => error_json(&err),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass an exclusively detached OS file descriptor (`ParcelFileDescriptor.detachFd()`)
/// and destination file path. Rust takes ownership and closes `detached_fd`.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeCopyFdToFile(
    mut env: JNIEnv,
    _class: JClass,
    detached_fd: jint,
    dst_path: JString,
) -> jlong {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Ok(dst_str) = extract_jstring_strict(&mut env, &dst_path) else {
            #[cfg(unix)]
            if detached_fd >= 0 {
                let _ = libc::close(detached_fd);
            }
            return -1;
        };
        match copy_detached_fd_to_path(detached_fd, Path::new(&dst_str)) {
            Ok(bytes) => bytes.min(i64::MAX as u64) as jlong,
            Err(_) => -1,
        }
    }))
    .unwrap_or(-1)
}

/// # Safety
/// Caller must pass a valid JNI environment, `handle_ptr`, and valid JNI string arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeScanNetwork(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    subnet_prefix: JString,
) -> jboolean {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Some(handle) = checkout_handle(handle_ptr as usize) else {
            return JNI_FALSE;
        };
        let prefix = extract_jstring_strict(&mut env, &subnet_prefix).unwrap_or_default();
        if handle.trigger_network_scan(&prefix) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }))
    .unwrap_or(JNI_FALSE)
}

/// # Safety
/// Caller must pass a valid JNI environment, `handle_ptr`, and valid JNI string arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeStartSendFilesAsync(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    target_addr: JString,
    paths_newline_sep: JString,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Some(handle) = checkout_handle(handle_ptr as usize) else {
            return new_jstring_safe(&mut env, error_json("Native core is closed"));
        };
        let resp = match (
            extract_jstring_strict(&mut env, &target_addr),
            extract_jstring_strict(&mut env, &paths_newline_sep),
        ) {
            (Ok(addr_str), Ok(raw_paths)) => {
                let paths: Vec<PathBuf> = raw_paths
                    .lines()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(PathBuf::from)
                    .collect();
                match handle.start_send_files_async(&addr_str, &paths) {
                    Ok(ok_json) => ok_json,
                    Err(err) => error_json(&err),
                }
            }
            (Err(err), _) | (_, Err(err)) => error_json(&err),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass a valid JNI environment, `handle_ptr`, and valid JNI string arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeStartSendTextAsync(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    target_addr: JString,
    text_content: JString,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Some(handle) = checkout_handle(handle_ptr as usize) else {
            return new_jstring_safe(&mut env, error_json("Native core is closed"));
        };
        let resp = match (
            extract_jstring_strict(&mut env, &target_addr),
            extract_jstring_strict(&mut env, &text_content),
        ) {
            (Ok(addr_str), Ok(msg)) => match handle.start_send_text_async(&addr_str, &msg) {
                Ok(ok_json) => ok_json,
                Err(err) => error_json(&err),
            },
            (Err(err), _) | (_, Err(err)) => error_json(&err),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass a valid JNI environment and `handle_ptr` from `nativeCreate`.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeGetPairingUri(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let uri = if let Some(handle) = checkout_handle(handle_ptr as usize) {
            handle.local_pairing_uri()
        } else {
            String::new()
        };
        new_jstring_safe(&mut env, uri)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass a valid JNI environment and valid JNI string arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeVaultDeriveKeyHex(
    mut env: JNIEnv,
    _class: JClass,
    pin: JString,
    salt_hex: JString,
    iterations: jint,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let resp = match (
            extract_jstring_strict(&mut env, &pin),
            extract_jstring_strict(&mut env, &salt_hex),
        ) {
            (Ok(pin_str), Ok(salt_str)) => match hex::decode(salt_str.trim()) {
                Ok(salt) if salt.len() == 16 => {
                    let key = nexsend_core::vault::derive_vault_key_pbkdf2(
                        pin_str.trim(),
                        &salt,
                        iterations.max(10_000) as u32,
                    );
                    serde_json::json!({ "key_hex": hex::encode(key) }).to_string()
                }
                _ => error_json("Invalid vault salt."),
            },
            (Err(err), _) | (_, Err(err)) => error_json(&err),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass a valid JNI environment and valid `key_hex` JNI string.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeVaultComputeVerifier(
    mut env: JNIEnv,
    _class: JClass,
    key_hex: JString,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let resp = match extract_jstring_strict(&mut env, &key_hex) {
            Ok(hex_str) => match decode_key_32(&hex_str) {
                Ok(key) => nexsend_core::vault::compute_verifier(&key),
                Err(_) => String::new(),
            },
            Err(_) => String::new(),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass a valid JNI environment and valid JNI string arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeVaultEncryptFileV2(
    mut env: JNIEnv,
    _class: JClass,
    key_hex: JString,
    src_path: JString,
    dst_path: JString,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let resp = match (
            extract_jstring_strict(&mut env, &key_hex),
            extract_jstring_strict(&mut env, &src_path),
            extract_jstring_strict(&mut env, &dst_path),
        ) {
            (Ok(k_hex), Ok(src), Ok(dst)) => match decode_key_32(&k_hex) {
                Ok(key) => match nexsend_core::vault::stream_encrypt_file_v2(
                    &key,
                    Path::new(&src),
                    Path::new(&dst),
                ) {
                    Ok(()) => r#"{"ok":true}"#.to_string(),
                    Err(err) => error_json(&err),
                },
                Err(err) => error_json(&err),
            },
            (Err(err), _, _) | (_, Err(err), _) | (_, _, Err(err)) => error_json(&err),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// Caller must pass a valid JNI environment and valid JNI string arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeVaultDecryptFile(
    mut env: JNIEnv,
    _class: JClass,
    key_hex: JString,
    src_path: JString,
    dst_path: JString,
) -> jstring {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let resp = match (
            extract_jstring_strict(&mut env, &key_hex),
            extract_jstring_strict(&mut env, &src_path),
            extract_jstring_strict(&mut env, &dst_path),
        ) {
            (Ok(k_hex), Ok(src), Ok(dst)) => match decode_key_32(&k_hex) {
                Ok(key) => match nexsend_core::vault::stream_decrypt_file(
                    &key,
                    Path::new(&src),
                    Path::new(&dst),
                ) {
                    Ok(()) => r#"{"ok":true}"#.to_string(),
                    Err(err) => error_json(&err),
                },
                Err(err) => error_json(&err),
            },
            (Err(err), _, _) | (_, Err(err), _) | (_, _, Err(err)) => error_json(&err),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

fn decode_key_32(hex_str: &str) -> Result<[u8; 32], String> {
    let bytes =
        hex::decode(hex_str.trim()).map_err(|_| "Invalid vault key encoding.".to_string())?;
    let arr: [u8; 32] = bytes
        .try_into()
        .map_err(|_| "Invalid vault key length.".to_string())?;
    Ok(arr)
}

/// # Safety
/// `handle_ptr` must be a handle registered by `nativeCreate`.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeShutdown(
    _env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
) {
    let _ = std::panic::catch_unwind(AssertUnwindSafe(|| {
        if let Some(handle) = checkout_handle(handle_ptr as usize) {
            handle.shutdown_runtime();
        }
    }));
}

/// # Safety
/// `handle_ptr` must be a handle registered by `nativeCreate` and not destroyed twice.
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
) {
    nexsend_ffi_destroy(handle_ptr as *mut NexSendFfiHandle);
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};

    struct TestKotlinListener {
        count: AtomicUsize,
    }

    impl FfiEventListener for TestKotlinListener {
        fn on_core_event(&self, _event_json: String) {
            self.count.fetch_add(1, Ordering::SeqCst);
        }
    }

    #[test]
    fn test_abi_protocol_version_stamp_is_v3() {
        assert_eq!(NEXSEND_FFI_ABI_VERSION, 3);
        assert_eq!(nexsend_ffi_abi_version(), 3);
    }

    #[test]
    fn test_ffi_handle_dispatches_and_notifies_kotlin_listener() {
        let handle = NexSendFfiHandle::new(
            "Galaxy S25".to_string(),
            false,
            "192.168.1.88".to_string(),
            None,
        );
        let listener = Arc::new(TestKotlinListener {
            count: AtomicUsize::new(0),
        });
        handle.set_single_event_listener(listener.clone());

        let cmd_json = r#"{"command":"enable_everyone_for_ten_minutes"}"#;
        let resp = handle.dispatch_command_json(cmd_json).unwrap();
        assert!(resp.contains("visibility_changed"));
        assert_eq!(listener.count.load(Ordering::SeqCst), 1);

        let snap = handle.state_snapshot_json();
        assert!(snap.contains("Galaxy S25"));
    }

    #[test]
    fn test_c_abi_create_dispatch_snapshot_destroy_cleans_temp_dir() {
        let name = CString::new("Pixel 9 Pro").unwrap();
        let ip = CString::new("192.168.1.99").unwrap();

        unsafe {
            let ptr = nexsend_ffi_create(name.as_ptr(), false, ip.as_ptr());
            assert!(!ptr.is_null());

            let temp_dir_opt = checkout_handle(ptr as usize).and_then(|h| h.data_dir.clone());
            assert!(temp_dir_opt.as_ref().is_some_and(|d| d.exists()));

            let snap_ptr = nexsend_ffi_get_snapshot_json(ptr);
            assert!(!snap_ptr.is_null());
            let snap_str = CStr::from_ptr(snap_ptr).to_string_lossy().to_string();
            assert!(snap_str.contains("Pixel 9 Pro"));
            nexsend_ffi_free_string(snap_ptr);

            let cmd = CString::new(r#"{"command":"enable_everyone_for_ten_minutes"}"#).unwrap();
            let resp_ptr = nexsend_ffi_dispatch_command_json(ptr, cmd.as_ptr());
            assert!(!resp_ptr.is_null());
            let resp_str = CStr::from_ptr(resp_ptr).to_string_lossy().to_string();
            assert!(resp_str.contains("visibility_changed"));
            nexsend_ffi_free_string(resp_ptr);

            nexsend_ffi_destroy(ptr);

            // C-ABI fallback temp directory must be removed cleanly on destroy.
            assert!(!temp_dir_opt.unwrap().exists());

            // Stale pointer access after destroy must safely return null instead of UAF.
            assert!(nexsend_ffi_get_snapshot_json(ptr).is_null());
            assert!(nexsend_ffi_dispatch_command_json(ptr, cmd.as_ptr()).is_null());
            nexsend_ffi_destroy(ptr);
        }
    }

    #[test]
    fn test_ffi_batch_stage_items_avoids_per_file_sync_storm() {
        let data_dir = std::env::temp_dir().join(format!(
            "nexsend_ffi_batch_stage_{}_{}",
            std::process::id(),
            current_unix_ms()
        ));
        std::fs::create_dir_all(&data_dir).unwrap();
        let sample = data_dir.join("doc1.pdf");
        std::fs::write(&sample, b"sample-pdf-bytes").unwrap();

        let handle = NexSendFfiHandle::new_with_live_runtime(
            "Batch Stager".to_string(),
            false,
            "127.0.0.1".to_string(),
            data_dir.clone(),
        );

        let batch = serde_json::json!([
            {
                "file_id": "b-1",
                "relative_path": "FolderA/doc1.pdf",
                "local_path": sample.to_string_lossy(),
                "size_bytes": 16,
                "mime_type": "application/pdf",
                "content_kind": "File",
                "is_executable_warning": false,
                "share_on_web": true
            },
            {
                "file_id": "b-2",
                "relative_path": "FolderA/installer.apk",
                "local_path": sample.to_string_lossy(),
                "size_bytes": 4096,
                "mime_type": "application/vnd.android.package-archive",
                "content_kind": "File",
                "is_executable_warning": true,
                "share_on_web": true
            }
        ])
        .to_string();

        let resp = handle.stage_items_batch_json(&batch).unwrap();
        assert!(resp.contains(r#""staged_count":2"#), "got: {resp}");

        let snap: serde_json::Value = serde_json::from_str(&handle.state_snapshot_json()).unwrap();
        assert_eq!(snap["staged_send_items"].as_array().unwrap().len(), 2);
        assert_eq!(
            snap["browser_share"]["shared_items"]
                .as_array()
                .unwrap()
                .len(),
            2
        );

        handle.shutdown_runtime();
        assert!(data_dir.join("nexsend-state.json").exists());
        let _ = std::fs::remove_dir_all(&data_dir);
    }

    #[test]
    fn test_ffi_concurrent_scan_and_shutdown_no_deadlock() {
        let data_dir = std::env::temp_dir().join(format!(
            "nexsend_ffi_scan_shutdown_{}_{}",
            std::process::id(),
            current_unix_ms()
        ));
        let handle = Arc::new(NexSendFfiHandle::new_with_live_runtime(
            "Concurrent Scan".to_string(),
            false,
            "127.0.0.1".to_string(),
            data_dir.clone(),
        ));
        let h_scan = handle.clone();
        let scan_thread = std::thread::spawn(move || {
            let _ = h_scan.trigger_network_scan("127.0.0");
        });
        handle.shutdown_runtime();
        scan_thread
            .join()
            .expect("scan thread completes without deadlock");
        let _ = std::fs::remove_dir_all(&data_dir);
    }

    #[test]
    fn test_ffi_corrupt_state_emits_error_banner_and_respects_custom_download_dir() {
        let data_dir = std::env::temp_dir().join(format!(
            "nexsend_ffi_corrupt_dl_{}_{}",
            std::process::id(),
            current_unix_ms()
        ));
        std::fs::create_dir_all(&data_dir).unwrap();
        std::fs::write(data_dir.join("nexsend-state.json"), b"{ not valid json").unwrap();

        let handle = NexSendFfiHandle::new_with_live_runtime(
            "Corrupt Test".to_string(),
            false,
            "127.0.0.1".to_string(),
            data_dir.clone(),
        );
        let banners = Arc::new(Mutex::new(Vec::<String>::new()));
        struct BannerCollector(Arc<Mutex<Vec<String>>>);
        impl FfiEventListener for BannerCollector {
            fn on_core_event(&self, event_json: String) {
                if event_json.contains("error_banner") {
                    self.0.lock().unwrap().push(event_json);
                }
            }
        }
        handle.set_single_event_listener(Arc::new(BannerCollector(banners.clone())));
        assert!(data_dir.join("nexsend-state.json.corrupt.bak").exists());
        assert_eq!(banners.lock().unwrap().len(), 1);
        assert!(handle
            .local_pairing_uri()
            .starts_with("nexsend://pair?ip="));

        // Clean up and verify invalid JSON / address errors are humanized (no raw serde/AddrParse internals)
        let bad_cmd = handle.dispatch_command_json("{bad").unwrap_err();
        assert!(!bad_cmd.contains("expected ident") && !bad_cmd.contains("key must be"));
        let bad_addr = handle.start_send_text_async("not-an-ip", "hi").unwrap_err();
        assert!(!bad_addr.contains("invalid socket address syntax"));

        handle.shutdown_runtime();
        let _ = std::fs::remove_dir_all(&data_dir);
    }

    #[test]
    fn test_ffi_async_send_returns_canonical_id_and_cancels_cleanly() {
        let data_dir = std::env::temp_dir().join(format!(
            "nexsend_ffi_async_cancel_{}_{}",
            std::process::id(),
            current_unix_ms()
        ));
        std::fs::create_dir_all(&data_dir).unwrap();
        let sample = data_dir.join("large_sample.bin");
        std::fs::write(&sample, vec![0xABu8; 256 * 1024]).unwrap();

        let handle = NexSendFfiHandle::new_with_live_runtime(
            "Async Cancel".to_string(),
            false,
            "127.0.0.1".to_string(),
            data_dir.clone(),
        );

        let start_json = handle
            .start_send_files_async("127.0.0.1:9", std::slice::from_ref(&sample))
            .unwrap();
        assert!(start_json.contains("transfer_id"), "got: {start_json}");
        let start_val: serde_json::Value = serde_json::from_str(&start_json).unwrap();
        let tx_id = start_val["transfer_id"].as_str().unwrap().to_string();

        let snap_before: serde_json::Value =
            serde_json::from_str(&handle.state_snapshot_json()).unwrap();
        let active_arr = snap_before["active_transfers"].as_array().unwrap();
        assert!(
            active_arr
                .iter()
                .any(|t| t["transfer_id"].as_str() == Some(tx_id.as_str())),
            "expected pre-registered transfer {tx_id} in snapshot"
        );

        let cancel_cmd = serde_json::json!({
            "command": "control_transfer",
            "transfer_id": tx_id,
            "action": { "Cancel": { "reason": "Cancelled by Android UI" } }
        })
        .to_string();
        handle.dispatch_command_json(&cancel_cmd).unwrap();
        assert!(handle.core().is_transfer_stopped(&tx_id));

        handle.shutdown_runtime();
        let _ = std::fs::remove_dir_all(&data_dir);
    }

    #[test]
    fn test_ffi_vault_v2_derive_verify_encrypt_decrypt_roundtrip() {
        let dir = std::env::temp_dir().join(format!(
            "nexsend_ffi_vault_{}_{}",
            std::process::id(),
            current_unix_ms()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let plain = dir.join("secret.txt");
        let enc = dir.join("secret.txt.nxvault");
        let restored = dir.join("restored.txt");
        let payload = b"NexSend FFI NXVLT2 ChaCha20-Poly1305 vault payload";
        std::fs::write(&plain, payload).unwrap();

        let salt = [0x42u8; 16];
        let key = nexsend_core::vault::derive_vault_key_pbkdf2("739204", &salt, 10_000);
        let key_hex = hex::encode(key);
        let decoded = decode_key_32(&key_hex).unwrap();
        assert_eq!(decoded, key);
        assert!(decode_key_32("not-hex").is_err());

        let verifier = nexsend_core::vault::compute_verifier(&decoded);
        let wrong_key = nexsend_core::vault::derive_vault_key_pbkdf2("000000", &salt, 10_000);
        let wrong_verifier = nexsend_core::vault::compute_verifier(&wrong_key);
        assert!(nexsend_core::vault::constant_time_eq_hex(
            &verifier, &verifier
        ));
        assert!(!nexsend_core::vault::constant_time_eq_hex(
            &verifier,
            &wrong_verifier
        ));

        nexsend_core::vault::stream_encrypt_file_v2(&decoded, &plain, &enc).unwrap();
        assert!(std::fs::read(&enc).unwrap().starts_with(b"NXVLT2"));
        assert!(nexsend_core::vault::stream_decrypt_file(&wrong_key, &enc, &restored).is_err());
        nexsend_core::vault::stream_decrypt_file(&decoded, &enc, &restored).unwrap();
        assert_eq!(std::fs::read(&restored).unwrap(), payload);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_ffi_apply_staged_relative_paths_preserves_folder_hierarchy() {
        let dir = std::env::temp_dir().join(format!(
            "nexsend_ffi_relpath_{}_{}",
            std::process::id(),
            current_unix_ms()
        ));
        let staged_file = dir.join("stage").join("notes.txt");
        std::fs::create_dir_all(staged_file.parent().unwrap()).unwrap();
        std::fs::write(&staged_file, b"hello nested folder").unwrap();

        let core = NexSendCore::new(
            AppSettings {
                device_name: "FFI Folder Test".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "fld-1".to_string(),
                    display_name: "TripDocs/Day1/notes.txt".to_string(),
                    local_path: staged_file.to_string_lossy().to_string(),
                    size_bytes: 19,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1000,
        )
        .unwrap();

        let rel_map = staged_relative_path_map(&core);
        let mut specs = vec![OutgoingFileSpec {
            file_id: "fld-1".to_string(),
            relative_path: "notes.txt".to_string(),
            local_disk_path: staged_file.clone(),
            mime_type: "text/plain".to_string(),
            content_kind: TransferContentKind::File,
        }];
        apply_staged_relative_paths(&mut specs, &rel_map);
        assert_eq!(specs[0].relative_path, "TripDocs/Day1/notes.txt");
        assert_eq!(specs[0].content_kind, TransferContentKind::FolderItem);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_ffi_preserves_flat_logical_filenames_for_apks_and_non_web_staged_files() {
        let dir = std::env::temp_dir().join(format!(
            "nexsend_ffi_flatname_{}_{}",
            std::process::id(),
            current_unix_ms()
        ));
        let base_apk = dir.join("app_pkg").join("base.apk");
        let cached_pdf = dir.join("cache").join("report_1.pdf");
        std::fs::create_dir_all(base_apk.parent().unwrap()).unwrap();
        std::fs::create_dir_all(cached_pdf.parent().unwrap()).unwrap();
        std::fs::write(&base_apk, b"fake apk").unwrap();
        std::fs::write(&cached_pdf, b"fake pdf").unwrap();

        let handle = NexSendFfiHandle::new(
            "FFI Flat Filename Test".to_string(),
            false,
            "127.0.0.1".to_string(),
            None,
        );
        let batch = serde_json::json!([
            {
                "file_id": "apk-com.spotify.music",
                "relative_path": "Spotify.apk",
                "local_path": base_apk.to_string_lossy().to_string(),
                "size_bytes": 8,
                "mime_type": "application/vnd.android.package-archive",
                "share_on_web": true
            },
            {
                "file_id": "item-report",
                "relative_path": "report.pdf",
                "local_path": cached_pdf.to_string_lossy().to_string(),
                "size_bytes": 8,
                "mime_type": "application/pdf",
                "share_on_web": false
            }
        ]);
        handle.stage_items_batch_json(&batch.to_string()).unwrap();

        let mut rel_map = staged_relative_path_map(handle.core());
        assert_eq!(
            rel_map.get(base_apk.to_string_lossy().as_ref()).map(String::as_str),
            Some("Spotify.apk")
        );
        {
            let local = handle.staged_local_rel_paths.lock().unwrap().clone();
            rel_map.extend(local);
        }

        let mut specs = vec![
            OutgoingFileSpec {
                file_id: "scan-1".to_string(),
                relative_path: "base.apk".to_string(),
                local_disk_path: base_apk.clone(),
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            },
            OutgoingFileSpec {
                file_id: "scan-2".to_string(),
                relative_path: "report_1.pdf".to_string(),
                local_disk_path: cached_pdf.clone(),
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            },
        ];
        apply_staged_relative_paths(&mut specs, &rel_map);
        assert_eq!(specs[0].relative_path, "Spotify.apk");
        assert_eq!(
            specs[0].mime_type,
            "application/vnd.android.package-archive"
        );
        assert_eq!(specs[1].relative_path, "report.pdf");
        assert_eq!(specs[1].mime_type, "application/pdf");

        handle
            .dispatch_command_json(r#"{"command":"clear_staged_items"}"#)
            .unwrap();
        assert!(handle.staged_local_rel_paths.lock().unwrap().is_empty());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_ffi_sync_multicast_and_ble_fast_beacon_payload() {
        struct RecordingHw {
            ble_enabled: Mutex<bool>,
            ble_payload: Mutex<Vec<u8>>,
        }
        impl PlatformHardwareAdapter for RecordingHw {
            fn set_multicast_lock(&self, _enabled: bool) -> CoreResult<()> {
                Ok(())
            }
            fn set_ble_discovery(&self, enabled: bool, payload_bytes: &[u8]) -> CoreResult<()> {
                *self.ble_enabled.lock().unwrap() = enabled;
                *self.ble_payload.lock().unwrap() = payload_bytes.to_vec();
                Ok(())
            }
            fn start_local_hotspot(&self) -> CoreResult<HotspotCredentials> {
                NoopHardwareAdapter.start_local_hotspot()
            }
            fn stop_local_hotspot(&self) -> CoreResult<()> {
                Ok(())
            }
            fn query_available_storage_bytes(&self, _path: &str) -> CoreResult<u64> {
                Ok(10_000_000)
            }
        }

        let hw = Arc::new(RecordingHw {
            ble_enabled: Mutex::new(false),
            ble_payload: Mutex::new(Vec::new()),
        });
        let core = NexSendCore::new(
            AppSettings {
                device_name: "Pixel BLE".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "192.168.1.77",
            Some(hw.clone()),
        );

        sync_multicast_for_core(&core, hw.as_ref());
        assert!(*hw.ble_enabled.lock().unwrap());
        let raw = hw.ble_payload.lock().unwrap().clone();
        assert_eq!(raw.len(), 20);
        assert_eq!(&raw[0..2], b"NX");
        let parsed = BleFastBeacon::from_bytes(&raw).unwrap();
        assert_eq!(parsed.platform, DevicePlatform::Android);
        assert_eq!(parsed.form_factor, DeviceFormFactor::Phone);
        assert!(parsed.supports_lan);

        core.dispatch(
            CoreCommand::SetVisibilityMode {
                mode: VisibilityMode::Hidden,
            },
            2_000,
        )
        .unwrap();
        sync_multicast_for_core(&core, hw.as_ref());
        assert!(!*hw.ble_enabled.lock().unwrap());
    }
}
