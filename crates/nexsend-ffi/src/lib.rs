//! FFI / UniFFI bridge for Android (Kotlin + Jetpack Compose) shells.
//!
//! Keeps 100% of business logic inside `nexsend-core` while giving the Android Kotlin
//! layer a clean, thread-safe handle for commands, state snapshots, event callbacks,
//! and OS hardware adapters (`MulticastLock`, `WifiP2pManager`, `BluetoothLeScanner`, `LocalOnlyHotspot`).

use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::settings::AppSettings;
use nexsend_core::{
    CoreCommand, CoreEvent, CoreResult, HotspotCredentials, NexSendCore, PlatformHardwareAdapter,
};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

/// Callback interface implemented in Kotlin so Android receives live `CoreEvent` notifications.
pub trait FfiEventListener: Send + Sync {
    fn on_core_event(&self, event_json: String);
}

/// Thread-safe FFI handle wrapping `NexSendCore` for Android Kotlin / JNI / UniFFI consumers.
pub struct NexSendFfiHandle {
    core: NexSendCore,
    listeners: Mutex<Vec<Arc<dyn FfiEventListener>>>,
}

impl NexSendFfiHandle {
    /// Creates a new Android/FFI core instance.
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

        Self {
            core,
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

    /// Dispatches a serialized `CoreCommand` from Kotlin and notifies all registered listeners.
    pub fn dispatch_command_json(&self, command_json: &str) -> Result<String, String> {
        let cmd: CoreCommand = serde_json::from_str(command_json)
            .map_err(|e| format!("Invalid command payload: {e}"))?;

        let events = self
            .core
            .dispatch(cmd, current_unix_ms())
            .map_err(|e| e.user_message())?;

        self.notify_listeners(&events);
        serde_json::to_string(&events).map_err(|e| e.to_string())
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

use std::ffi::{CStr, CString};
use std::os::raw::c_char;

/// Allocates a new `NexSendFfiHandle` on the heap and returns an opaque pointer for C/JNI callers.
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

/// Frees a `NexSendFfiHandle` previously allocated by `nexsend_ffi_create`.
#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_destroy(handle_ptr: *mut NexSendFfiHandle) {
    if !handle_ptr.is_null() {
        drop(Box::from_raw(handle_ptr));
    }
}

/// Returns a newly allocated NUL-terminated JSON string containing the current `CoreStateSnapshot`.
/// Caller must release the returned pointer using `nexsend_ffi_free_string`.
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

/// Dispatches a NUL-terminated `CoreCommand` JSON string and returns a newly allocated JSON response.
/// Caller must release the returned pointer using `nexsend_ffi_free_string`.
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

/// Releases a NUL-terminated string allocated by `nexsend-ffi`.
#[no_mangle]
pub unsafe extern "C" fn nexsend_ffi_free_string(str_ptr: *mut c_char) {
    if !str_ptr.is_null() {
        drop(CString::from_raw(str_ptr));
    }
}

/// JNI entrypoint: `app.nexsend.bridge.NexSendNative.nativeCreate(isTablet: Boolean): Long`
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeCreate(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    is_tablet: u8,
) -> i64 {
    let handle = Box::new(NexSendFfiHandle::new(
        "NexSend Android".to_string(),
        is_tablet != 0,
        "192.168.1.50".to_string(),
        None,
    ));
    Box::into_raw(handle) as i64
}

/// JNI entrypoint: `app.nexsend.bridge.NexSendNative.nativeEnableTenMinuteVisibility(handle: Long): Boolean`
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeEnableTenMinuteVisibility(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle_ptr: i64,
) -> u8 {
    let ptr = handle_ptr as *const NexSendFfiHandle;
    let Some(handle) = ptr.as_ref() else {
        return 0;
    };
    u8::from(
        handle
            .core()
            .dispatch(CoreCommand::EnableEveryoneForTenMinutes, current_unix_ms())
            .is_ok(),
    )
}

/// JNI entrypoint: `app.nexsend.bridge.NexSendNative.nativeSetTheme(handle: Long, modeOrdinal: Int): Boolean`
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeSetTheme(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle_ptr: i64,
    mode_ordinal: i32,
) -> u8 {
    use nexsend_core::settings::ThemePreference;
    let ptr = handle_ptr as *const NexSendFfiHandle;
    let Some(handle) = ptr.as_ref() else {
        return 0;
    };
    let theme = match mode_ordinal {
        1 => ThemePreference::Dark,
        2 => ThemePreference::Light,
        _ => ThemePreference::System,
    };
    u8::from(
        handle
            .core()
            .dispatch(CoreCommand::SetThemePreference { theme }, current_unix_ms())
            .is_ok(),
    )
}

/// JNI entrypoint: `app.nexsend.bridge.NexSendNative.nativeDestroy(handle: Long)`
#[no_mangle]
pub unsafe extern "system" fn Java_app_nexsend_bridge_NexSendNative_nativeDestroy(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle_ptr: i64,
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

