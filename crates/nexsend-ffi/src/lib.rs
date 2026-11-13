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
}

