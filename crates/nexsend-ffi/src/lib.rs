//! FFI / JNI bridge for Android (Kotlin + Jetpack Compose) and C-ABI shells.
//!
//! Embeds the Tokio async runtime and `NexSendRuntime` background daemon inside
//! `NexSendFfiHandle` so Android and FFI consumers get live UDP discovery, encrypted
//! TCP file transfers, and the embedded Browser Share HTTP server out of the box.

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use nexsend_core::folder_scanner::scan_paths_for_transfer;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::BeaconKind;
use nexsend_core::net_transport::{send_files_over_lan, OutgoingFileSpec};
use nexsend_core::runtime::{NexSendRuntime, RuntimeConfig};
use nexsend_core::settings::AppSettings;
use nexsend_core::{
    CoreCommand, CoreEvent, CoreResult, HotspotCredentials, NexSendCore, PlatformHardwareAdapter,
};
use std::ffi::{CStr, CString};
use std::net::SocketAddr;
use std::os::raw::c_char;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// Callback interface implemented in Kotlin so Android receives live `CoreEvent` notifications.
pub trait FfiEventListener: Send + Sync {
    fn on_core_event(&self, event_json: String);
}

/// Thread-safe FFI handle wrapping `NexSendCore` and its live Tokio `NexSendRuntime` daemon.
pub struct NexSendFfiHandle {
    core: NexSendCore,
    data_dir: Option<PathBuf>,
    tokio_rt: tokio::runtime::Runtime,
    net_runtime: Mutex<Option<NexSendRuntime>>,
    listeners: Mutex<Vec<Arc<dyn FfiEventListener>>>,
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

        let core = NexSendCore::new(
            settings,
            form_factor,
            DevicePlatform::Android,
            initial_lan_ip,
            hardware_adapter,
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
            listeners: Mutex::new(Vec::new()),
        }
    }

    /// Loads or initializes persisted state in `data_dir` and launches the live `NexSendRuntime`
    /// background network daemon (UDP discovery 53318, TCP transfer 53319, Web Share HTTP 53320).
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

        let core = NexSendCore::load_or_init(
            &data_dir,
            settings.clone(),
            form_factor,
            DevicePlatform::Android,
            initial_lan_ip.clone(),
            None,
        )
        .unwrap_or_else(|_| {
            NexSendCore::new(
                settings,
                form_factor,
                DevicePlatform::Android,
                initial_lan_ip,
                None,
            )
        });

        let tokio_rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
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
                    // Fallback to OS-assigned ephemeral ports if default ports are already bound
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

        Self {
            core,
            data_dir: Some(data_dir),
            tokio_rt,
            net_runtime: Mutex::new(net_rt),
            listeners: Mutex::new(Vec::new()),
        }
    }

    /// Registers a Kotlin event listener to receive real-time events from `nexsend-core`.
    pub fn add_event_listener(&self, listener: Arc<dyn FfiEventListener>) {
        let mut guard = self.listeners.lock().expect("listener mutex poisoned");
        guard.push(listener);
    }

    /// Returns the complete current state snapshot as JSON for hydrating Compose `StateFlow`.
    pub fn state_snapshot_json(&self) -> String {
        let snap = self.core.state_snapshot(current_unix_ms());
        serde_json::to_string(&snap).unwrap_or_else(|_| "{}".to_string())
    }

    /// Dispatches a serialized `CoreCommand` from Kotlin, persists state, and notifies listeners.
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

        self.notify_listeners(&events);
        serde_json::to_string(&events).map_err(|e| e.to_string())
    }

    /// Broadcasts UDP discovery `Probe` beacons across the local subnet so nearby devices respond immediately.
    pub fn trigger_network_scan(&self, subnet_prefix: &str) -> bool {
        let disc_port = self.core.state_snapshot(current_unix_ms()).settings.discovery_port;
        let prefix = subnet_prefix.trim().trim_end_matches('.').to_string();
        let rt_guard = self.net_runtime.lock().expect("net_runtime mutex poisoned");
        let Some(rt) = rt_guard.as_ref() else {
            return false;
        };

        self.tokio_rt.block_on(async move {
            let bcast = SocketAddr::from(([255, 255, 255, 255], disc_port));
            let _ = rt.send_beacon(BeaconKind::Probe, bcast).await;
            let mcast = SocketAddr::from(([224, 0, 0, 167], disc_port));
            let _ = rt.send_beacon(BeaconKind::Probe, mcast).await;

            if prefix.split('.').count() == 3 {
                let subnet_bcast = format!("{prefix}.255:{disc_port}");
                if let Ok(addr) = subnet_bcast.parse::<SocketAddr>() {
                    let _ = rt.send_beacon(BeaconKind::Probe, addr).await;
                }
                for host in 1u8..=254u8 {
                    if let Ok(addr) = format!("{prefix}.{host}:{disc_port}").parse::<SocketAddr>() {
                        let _ = rt.send_beacon(BeaconKind::Probe, addr).await;
                    }
                }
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

        let result = self.tokio_rt.block_on(async move {
            let scanned = scan_paths_for_transfer(&paths_vec, 1024 * 1024)
                .await
                .map_err(|e| e.user_message())?;
            let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();
            let tx_id = format!("tx-{}", current_unix_ms());
            send_files_over_lan(&core_clone, target_addr, tx_id, &specs, 1024 * 1024)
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

    /// Underlying `NexSendCore` reference for direct Rust consumers.
    pub fn core(&self) -> &NexSendCore {
        &self.core
    }

    fn notify_listeners(&self, events: &[CoreEvent]) {
        let guard = self.listeners.lock().expect("listener mutex poisoned");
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

// ============================================================================
// C-ABI Entrypoints
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_create(
    device_name_ptr: *const c_char,
    is_tablet: bool,
    lan_ip_ptr: *const c_char,
) -> *mut NexSendFfiHandle {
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

    let handle = Box::new(NexSendFfiHandle::new(device_name, is_tablet, lan_ip, None));
    Box::into_raw(handle)
}

#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_destroy(handle_ptr: *mut NexSendFfiHandle) {
    if !handle_ptr.is_null() {
        drop(Box::from_raw(handle_ptr));
    }
}

#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_get_snapshot_json(
    handle_ptr: *const NexSendFfiHandle,
) -> *mut c_char {
    let Some(handle) = handle_ptr.as_ref() else {
        return std::ptr::null_mut();
    };
    let json = handle.state_snapshot_json();
    CString::new(json)
        .map(CString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_dispatch_command_json(
    handle_ptr: *const NexSendFfiHandle,
    command_json_ptr: *const c_char,
) -> *mut c_char {
    let (Some(handle), false) = (handle_ptr.as_ref(), command_json_ptr.is_null()) else {
        return std::ptr::null_mut();
    };
    let cmd_str = CStr::from_ptr(command_json_ptr).to_string_lossy();
    let payload = match handle.dispatch_command_json(&cmd_str) {
        Ok(events_json) => events_json,
        Err(err_msg) => serde_json::json!({ "error": err_msg }).to_string(),
    };
    CString::new(payload)
        .map(CString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_free_string(str_ptr: *mut c_char) {
    if !str_ptr.is_null() {
        drop(CString::from_raw(str_ptr));
    }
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
    let name: String = env
        .get_string(&device_name)
        .map(Into::into)
        .unwrap_or_else(|_| "NexSend Android".to_string());
    let ip: String = env
        .get_string(&lan_ip)
        .map(Into::into)
        .unwrap_or_else(|_| "192.168.1.50".to_string());
    let dir: String = env
        .get_string(&data_dir)
        .map(Into::into)
        .unwrap_or_else(|_| "/data/local/tmp".to_string());

    let handle = Box::new(NexSendFfiHandle::new_with_live_runtime(
        name,
        is_tablet == JNI_TRUE,
        ip,
        PathBuf::from(dir),
    ));
    Box::into_raw(handle) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeGetSnapshotJson(
    env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
) -> jstring {
    let ptr = handle_ptr as *const NexSendFfiHandle;
    let json = if let Some(handle) = ptr.as_ref() {
        handle.state_snapshot_json()
    } else {
        "{}".to_string()
    };
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeDispatchCommandJson(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    command_json: JString,
) -> jstring {
    let ptr = handle_ptr as *const NexSendFfiHandle;
    let Some(handle) = ptr.as_ref() else {
        return std::ptr::null_mut();
    };
    let cmd_str: String = env
        .get_string(&command_json)
        .map(Into::into)
        .unwrap_or_default();
    let resp = match handle.dispatch_command_json(&cmd_str) {
        Ok(events) => events,
        Err(err) => serde_json::json!({ "error": err }).to_string(),
    };
    env.new_string(resp)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeScanNetwork(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    subnet_prefix: JString,
) -> jboolean {
    let ptr = handle_ptr as *const NexSendFfiHandle;
    let Some(handle) = ptr.as_ref() else {
        return JNI_FALSE;
    };
    let prefix: String = env
        .get_string(&subnet_prefix)
        .map(Into::into)
        .unwrap_or_default();
    if handle.trigger_network_scan(&prefix) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeSendFiles(
    mut env: JNIEnv,
    _class: JClass,
    handle_ptr: jlong,
    target_addr: JString,
    paths_newline_sep: JString,
) -> jstring {
    let ptr = handle_ptr as *const NexSendFfiHandle;
    let Some(handle) = ptr.as_ref() else {
        return std::ptr::null_mut();
    };
    let addr_str: String = env
        .get_string(&target_addr)
        .map(Into::into)
        .unwrap_or_default();
    let raw_paths: String = env
        .get_string(&paths_newline_sep)
        .map(Into::into)
        .unwrap_or_default();
    let paths: Vec<PathBuf> = raw_paths
        .lines()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .collect();

    let resp = match handle.send_files_blocking(&addr_str, &paths) {
        Ok(ok_json) => ok_json,
        Err(err) => serde_json::json!({ "error": err }).to_string(),
    };
    env.new_string(resp)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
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
    fn test_c_abi_create_dispatch_snapshot_destroy() {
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
        }
    }
}
