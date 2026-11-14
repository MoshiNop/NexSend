//! FFI / JNI bridge for Android (Kotlin + Jetpack Compose) and C-ABI shells.
//!
//! Embeds the Tokio async runtime and `NexSendRuntime` background daemon inside
//! `NexSendFfiHandle` so Android and FFI consumers get live UDP discovery, encrypted
//! TCP file/text transfers, embedded Browser Share HTTP server, real event pushing,
//! and native Android hardware delegation (`LocalOnlyHotspot`, MulticastLock, BLE, StatFs).

use jni::objects::{GlobalRef, JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::{JNIEnv, JavaVM};
use nexsend_core::boundary::NoopHardwareAdapter;
use nexsend_core::error::{CoreError, CoreResult};
use nexsend_core::folder_scanner::scan_paths_for_transfer;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::BeaconKind;
use nexsend_core::net_transport::{send_files_over_lan, send_text_over_lan, OutgoingFileSpec};
use nexsend_core::runtime::{NexSendRuntime, RuntimeConfig};
use nexsend_core::settings::AppSettings;
use nexsend_core::{
    CoreCommand, CoreEvent, HotspotCredentials, NexSendCore, PlatformHardwareAdapter,
};
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::net::SocketAddr;
use std::os::raw::c_char;
use std::panic::AssertUnwindSafe;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, OnceLock, RwLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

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

/// Callback interface implemented in Kotlin so Android receives live `CoreEvent` notifications.
pub trait FfiEventListener: Send + Sync {
    fn on_core_event(&self, event_json: String);
}

/// Optional Kotlin-backed hardware bridge attached via `nativeSetHardwareBridge`.
#[derive(Clone, Default)]
struct JniHardwareSlot {
    jvm: Arc<RwLock<Option<Arc<(JavaVM, GlobalRef)>>>>,
}

impl JniHardwareSlot {
    fn attach(&self, vm: JavaVM, bridge_ref: GlobalRef) {
        *self.jvm.write().unwrap_or_else(|e| e.into_inner()) = Some(Arc::new((vm, bridge_ref)));
    }

    fn clear(&self) {
        *self.jvm.write().unwrap_or_else(|e| e.into_inner()) = None;
    }

    fn current(&self) -> Option<Arc<(JavaVM, GlobalRef)>> {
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
        let payload_hex: String = payload_bytes.iter().map(|b| format!("{b:02x}")).collect();
        if let Ok(mut env) = vm.attach_current_thread() {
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
        let res = env.call_method(obj.as_obj(), "startLocalHotspotJson", "()Ljava/lang/String;", &[]);
        if clear_jni_exception(&mut env) {
            return Err(CoreError::IoError {
                message: "Android LocalOnlyHotspot threw an exception".to_string(),
            });
        }
        let Ok(val) = res else {
            return Err(CoreError::IoError {
                message: "Android LocalOnlyHotspot invocation failed".to_string(),
            });
        };
        let Ok(jobj) = val.l() else {
            return Err(CoreError::IoError {
                message: "Android LocalOnlyHotspot returned null".to_string(),
            });
        };
        if jobj.is_null() {
            return Err(CoreError::IoError {
                message: "LocalOnlyHotspot unavailable (check Wi-Fi & Location permission)"
                    .to_string(),
            });
        }
        let jstr = JString::from(jobj);
        let json: String = env.get_string(&jstr).map(Into::into).unwrap_or_default();
        clear_jni_exception(&mut env);
        if let Some(err) = json.strip_prefix("ERROR:") {
            return Err(CoreError::IoError {
                message: err.to_string(),
            });
        }
        serde_json::from_str::<HotspotCredentials>(&json).map_err(|e| CoreError::IoError {
            message: format!("Invalid HotspotCredentials JSON from Android: {e}"),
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
        if let Ok(mut env) = vm.attach_current_thread() {
            if let Ok(jdir) = env.new_string(target_dir) {
                if let Ok(val) = env.call_method(
                    obj.as_obj(),
                    "queryAvailableStorageBytes",
                    "(Ljava/lang/String;)J",
                    &[JValue::Object(&jdir)],
                ) {
                    if !clear_jni_exception(&mut env) {
                        if let Ok(bytes) = val.j() {
                            if bytes > 0 {
                                return Ok(bytes as u64);
                            }
                        }
                    }
                }
            }
            clear_jni_exception(&mut env);
        }
        NoopHardwareAdapter.query_available_storage_bytes(target_dir)
    }
}

/// JNI implementation forwarding serialized `CoreEvent`s to Kotlin `onCoreEvent(String)`.
struct JniEventListener {
    vm: JavaVM,
    callback_ref: GlobalRef,
}

impl FfiEventListener for JniEventListener {
    fn on_core_event(&self, event_json: String) {
        if let Ok(mut env) = self.vm.attach_current_thread() {
            if let Ok(jstr) = env.new_string(&event_json) {
                let _ = env.call_method(
                    self.callback_ref.as_obj(),
                    "onCoreEvent",
                    "(Ljava/lang/String;)V",
                    &[JValue::Object(&jstr)],
                );
            }
            clear_jni_exception(&mut env);
        }
    }
}

/// Thread-safe FFI handle wrapping `NexSendCore`, Android hardware bridge, and `NexSendRuntime`.
pub struct NexSendFfiHandle {
    core: NexSendCore,
    data_dir: Option<PathBuf>,
    tokio_rt: tokio::runtime::Runtime,
    net_runtime: Mutex<Option<NexSendRuntime>>,
    listeners: Arc<Mutex<Vec<Arc<dyn FfiEventListener>>>>,
    hw_slot: JniHardwareSlot,
    has_event_pump: bool,
    pump_abort: Mutex<Option<tokio::task::AbortHandle>>,
    transfer_seq: AtomicU64,
}

impl NexSendFfiHandle {
    /// Creates a new Android/FFI core instance without starting background sockets (used in unit tests).
    pub fn new(
        device_name: String,
        is_tablet: bool,
        initial_lan_ip: String,
        hardware_adapter: Option<Arc<dyn PlatformHardwareAdapter>>,
    ) -> Self {
        let mut settings = AppSettings::default();
        settings.device_name = device_name;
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
            tokio_rt,
            net_runtime: Mutex::new(None),
            listeners: Arc::new(Mutex::new(Vec::new())),
            hw_slot,
            has_event_pump: false,
            pump_abort: Mutex::new(None),
            transfer_seq: AtomicU64::new(0),
        }
    }

    /// Loads or initializes persisted state in `data_dir` and launches the live `NexSendRuntime`
    /// background network daemon + async `CoreEvent` pump.
    pub fn new_with_live_runtime(
        device_name: String,
        is_tablet: bool,
        initial_lan_ip: String,
        data_dir: PathBuf,
    ) -> Self {
        let mut settings = AppSettings::default();
        settings.device_name = device_name;
        let form_factor = if is_tablet {
            DeviceFormFactor::Tablet
        } else {
            DeviceFormFactor::Phone
        };

        let hw_slot = JniHardwareSlot::default();
        let hw_arc: Arc<dyn PlatformHardwareAdapter> = Arc::new(hw_slot.clone());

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

        let download_dir = data_dir.join("Downloads");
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
            match NexSendRuntime::start(core_clone.clone(), cfg).await {
                Ok(rt) => Some(rt),
                Err(_) => {
                    let fallback_cfg = RuntimeConfig {
                        discovery_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        transfer_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        browser_share_bind_addr: SocketAddr::from(([0, 0, 0, 0], 0)),
                        download_dir,
                        heartbeat_interval: Duration::from_secs(2),
                    };
                    NexSendRuntime::start(core_clone, fallback_cfg).await.ok()
                }
            }
        });

        let listeners: Arc<Mutex<Vec<Arc<dyn FfiEventListener>>>> =
            Arc::new(Mutex::new(Vec::new()));

        // Forward every CoreEvent (background discovery, offers, progress, completions, text) to registered listeners.
        let mut rx = core.subscribe_events();
        let pump_listeners = listeners.clone();
        let pump_core = core.clone();
        let pump_dir = data_dir.clone();
        let pump_handle = tokio_rt.spawn(async move {
            loop {
                let ev = match rx.recv().await {
                    Ok(ev) => ev,
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(skipped)) => {
                        eprintln!(
                            "nexsend-ffi warning: broadcast listener lagged by {skipped} events; continuing pump"
                        );
                        continue;
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                };
                if matches!(
                    ev,
                    CoreEvent::TransferCompleted { .. } | CoreEvent::SettingsUpdated { .. }
                ) {
                    let core_save = pump_core.clone();
                    let dir_save = pump_dir.clone();
                    let _ = tokio::task::spawn_blocking(move || {
                        let _ = core_save.save_to_dir(&dir_save);
                    })
                    .await;
                }
                if let Ok(json) = serde_json::to_string(&ev) {
                    let snapshot_vec = {
                        let guard = pump_listeners.lock().unwrap_or_else(|e| e.into_inner());
                        guard.clone()
                    };
                    if !snapshot_vec.is_empty() {
                        let _ = tokio::task::spawn_blocking(move || {
                            for listener in snapshot_vec {
                                listener.on_core_event(json.clone());
                            }
                        })
                        .await;
                    }
                }
            }
        });

        Self {
            core,
            data_dir: Some(data_dir),
            tokio_rt,
            net_runtime: Mutex::new(net_rt),
            listeners,
            hw_slot,
            has_event_pump: true,
            pump_abort: Mutex::new(Some(pump_handle.abort_handle())),
            transfer_seq: AtomicU64::new(0),
        }
    }

    /// Registers a Kotlin event listener to receive real-time events from `nexsend-core`.
    pub fn add_event_listener(&self, listener: Arc<dyn FfiEventListener>) {
        let mut guard = self.listeners.lock().unwrap_or_else(|e| e.into_inner());
        guard.push(listener);
    }

    /// Replaces registered listeners with a single Kotlin bridge listener (avoids duplicates across recompositions).
    pub fn set_single_event_listener(&self, listener: Arc<dyn FfiEventListener>) {
        let mut guard = self.listeners.lock().unwrap_or_else(|e| e.into_inner());
        guard.clear();
        guard.push(listener);
    }

    /// Returns the complete current state snapshot as JSON for hydrating Compose `StateFlow`.
    pub fn state_snapshot_json(&self) -> String {
        let snap = self.core.state_snapshot(current_unix_ms());
        serde_json::to_string(&snap).unwrap_or_else(|_| "{}".to_string())
    }

    /// Dispatches a serialized `CoreCommand` from Kotlin, persists state, and notifies listeners if no async pump is running.
    pub fn dispatch_command_json(&self, command_json: &str) -> Result<String, String> {
        let cmd: CoreCommand = serde_json::from_str(command_json)
            .map_err(|e| format!("Invalid command payload: {e}"))?;

        let events = self
            .core
            .dispatch(cmd, current_unix_ms())
            .map_err(|e| e.user_message())?;

        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }

        if !self.has_event_pump {
            self.notify_listeners(&events);
        }
        serde_json::to_string(&events).map_err(|e| e.to_string())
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
        self.tokio_rt.block_on(async move {
            let bcast = SocketAddr::from(([255, 255, 255, 255], disc_port));
            let _ = udp_node
                .send_beacon_with_identity(BeaconKind::Probe, bcast, &identity, tx_port, room.clone())
                .await;
            let mcast = SocketAddr::from((mcast_ip, disc_port));
            let _ = udp_node
                .send_beacon_with_identity(BeaconKind::Probe, mcast, &identity, tx_port, room.clone())
                .await;

            let parts: Vec<u8> = prefix
                .split('.')
                .filter_map(|p| p.parse::<u8>().ok())
                .collect();
            if parts.len() == 3 {
                let subnet_bcast = SocketAddr::from(([parts[0], parts[1], parts[2], 255], disc_port));
                let _ = udp_node
                    .send_beacon_with_identity(BeaconKind::Probe, subnet_bcast, &identity, tx_port, room)
                    .await;
                udp_node
                    .scan_subnet_with_identity(&identity, tx_port, [parts[0], parts[1], parts[2]], disc_port)
                    .await;
            }
            true
        })
    }

    /// Sends one or more local files or folders over an encrypted LAN session to `target_addr`.
    pub fn send_files_blocking(
        &self,
        target_addr_str: &str,
        paths: &[PathBuf],
    ) -> Result<String, String> {
        let target_addr: SocketAddr = target_addr_str
            .parse()
            .map_err(|e| format!("Invalid target address '{target_addr_str}': {e}"))?;
        let core_clone = self.core.clone();
        let paths_vec = paths.to_vec();
        let seq = self.transfer_seq.fetch_add(1, Ordering::Relaxed);
        let tx_id = format!("tx-{}-{seq}", current_unix_ms());

        let result = self.tokio_rt.block_on(async move {
            let scanned = scan_paths_for_transfer(&paths_vec, 256 * 1024)
                .await
                .map_err(|e| e.user_message())?;
            let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();
            send_files_over_lan(&core_clone, target_addr, tx_id, &specs, 0)
                .await
                .map_err(|e| e.user_message())
        })?;

        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }

        Ok(serde_json::json!({
            "transfer_id": result.transfer_id,
            "total_bytes": result.total_bytes,
            "peer_name": result.peer_profile.display_name,
            "sas_digits": result.sas.digits,
        })
        .to_string())
    }

    /// Sends an instant text/URL snippet over an encrypted LAN session to `target_addr`.
    pub fn send_text_blocking(
        &self,
        target_addr_str: &str,
        text_content: &str,
    ) -> Result<String, String> {
        let target_addr: SocketAddr = target_addr_str
            .parse()
            .map_err(|e| format!("Invalid target address '{target_addr_str}': {e}"))?;
        let core_clone = self.core.clone();
        let msg = text_content.to_string();
        let seq = self.transfer_seq.fetch_add(1, Ordering::Relaxed);
        let tx_id = format!("tx-txt-{}-{seq}", current_unix_ms());
        let result = self.tokio_rt.block_on(async move {
            send_text_over_lan(&core_clone, target_addr, tx_id, &msg)
                .await
                .map_err(|e| e.user_message())
        })?;

        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }

        Ok(serde_json::json!({
            "transfer_id": result.transfer_id,
            "total_bytes": result.total_bytes,
            "peer_name": result.peer_profile.display_name,
        })
        .to_string())
    }

    /// Gracefully shuts down the background network daemon (broadcasting `Goodbye`).
    pub fn shutdown_runtime(&self) {
        if let Some(abort) = self
            .pump_abort
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            abort.abort();
        }
        self.listeners
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
        self.hw_slot.clear();

        let rt_opt = self
            .net_runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take();
        if let Some(rt) = rt_opt {
            self.tokio_rt.block_on(rt.shutdown());
        }
        if let Some(dir) = &self.data_dir {
            let _ = self.core.save_to_dir(dir);
        }
    }

    /// Underlying `NexSendCore` reference for direct Rust consumers.
    pub fn core(&self) -> &NexSendCore {
        &self.core
    }

    fn notify_listeners(&self, events: &[CoreEvent]) {
        let guard = self.listeners.lock().unwrap_or_else(|e| e.into_inner());
        if guard.is_empty() {
            return;
        }
        for ev in events {
            if let Ok(json) = serde_json::to_string(ev) {
                for listener in guard.iter() {
                    listener.on_core_event(json.clone());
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
pub unsafe extern "C" fn nexsend_ffi_create(
    device_name_ptr: *const c_char,
    is_tablet: bool,
    lan_ip_ptr: *const c_char,
) -> *mut NexSendFfiHandle {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let device_name = if device_name_ptr.is_null() {
            "Android Device".to_string()
        } else {
            CStr::from_ptr(device_name_ptr).to_string_lossy().to_string()
        };
        let lan_ip = if lan_ip_ptr.is_null() {
            "127.0.0.1".to_string()
        } else {
            CStr::from_ptr(lan_ip_ptr).to_string_lossy().to_string()
        };

        let id = register_handle(NexSendFfiHandle::new(device_name, is_tablet, lan_ip, None));
        id as *mut NexSendFfiHandle
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_destroy(handle_ptr: *mut NexSendFfiHandle) {
    let _ = std::panic::catch_unwind(AssertUnwindSafe(|| {
        if let Some(handle) = unregister_handle(handle_ptr as usize) {
            handle.shutdown_runtime();
        }
    }));
}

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

#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_dispatch_command_json(
    handle_ptr: *const NexSendFfiHandle,
    command_json_ptr: *const c_char,
) -> *mut c_char {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let (Some(handle), false) = (checkout_handle(handle_ptr as usize), command_json_ptr.is_null())
        else {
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
                handle.set_single_event_listener(Arc::new(JniEventListener { vm, callback_ref }));
            }
            _ => {
                clear_jni_exception(&mut env);
            }
        }
    }));
}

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
            }
            _ => {
                clear_jni_exception(&mut env);
            }
        }
    }));
}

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

#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeSendFiles(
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
                match handle.send_files_blocking(&addr_str, &paths) {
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

#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeSendText(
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
            (Ok(addr_str), Ok(msg)) => match handle.send_text_blocking(&addr_str, &msg) {
                Ok(ok_json) => ok_json,
                Err(err) => error_json(&err),
            },
            (Err(err), _) | (_, Err(err)) => error_json(&err),
        };
        new_jstring_safe(&mut env, resp)
    }))
    .unwrap_or(std::ptr::null_mut())
}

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
        handle.add_event_listener(listener.clone());

        let cmd_json = r#"{"command":"enable_everyone_for_ten_minutes"}"#;
        let resp = handle.dispatch_command_json(cmd_json).unwrap();
        assert!(resp.contains("visibility_changed"));
        assert_eq!(listener.count.load(Ordering::SeqCst), 1);

        let snap = handle.state_snapshot_json();
        assert!(snap.contains("Galaxy S25"));
    }

    #[test]
    fn test_c_abi_create_dispatch_snapshot_destroy_and_stale_handle_safety() {
        let name = CString::new("Pixel 9 Pro").unwrap();
        let ip = CString::new("192.168.1.99").unwrap();

        unsafe {
            let ptr = nexsend_ffi_create(name.as_ptr(), false, ip.as_ptr());
            assert!(!ptr.is_null());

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

            // Stale pointer access after destroy must safely return null instead of UAF.
            assert!(nexsend_ffi_get_snapshot_json(ptr).is_null());
            assert!(nexsend_ffi_dispatch_command_json(ptr, cmd.as_ptr()).is_null());
            nexsend_ffi_destroy(ptr);
        }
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
        scan_thread.join().expect("scan thread completes without deadlock");
        let _ = std::fs::remove_dir_all(&data_dir);
    }
}
