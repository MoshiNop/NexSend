package app.nexsend.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thin Kotlin bridge and OS Hardware Adapter connecting Android (Jetpack Compose + Material 3)
 * to the shared Rust brain (`nexsend-core` via `nexsend-ffi`).
 *
 * Architectural Rule (Section 2):
 * The Android UI never makes decisions; it forwards user actions as `CoreCommand` JSON into Rust
 * and observes `stateJson` / `CoreEvent` updates emitted by Rust.
 */
interface AndroidPlatformHardwareCallbacks {
    /** Acquires or releases `WifiManager.MulticastLock` so mDNS/UDP broadcast isn't dropped. */
    fun setMulticastLock(enabled: Boolean)

    /** Starts or stops BLE advertisement and scanning (`BluetoothLeAdvertiser` / `BluetoothLeScanner`). */
    fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray)

    /** Starts `WifiManager.startLocalOnlyHotspot` and returns `(ssid, passphrase, gatewayIp)`. */
    fun startLocalHotspot(): Triple<String, String, String>

    /** Stops the active local-only hotspot. */
    fun stopLocalHotspot()

    /** Queries `StatFs` available bytes for the target save directory. */
    fun queryAvailableStorageBytes(path: String): Long
}

class NexSendAndroidBridge(
    private val hardwareCallbacks: AndroidPlatformHardwareCallbacks
) {
    private val _stateSnapshotJson = MutableStateFlow("{}")
    val stateSnapshotJson: StateFlow<String> = _stateSnapshotJson.asStateFlow()

    /** Called by the Rust FFI `FfiEventListener` callback whenever `nexsend-core` emits an event. */
    fun onRustCoreEvent(eventJson: String, updatedSnapshotJson: String) {
        _stateSnapshotJson.value = updatedSnapshotJson
    }
}

