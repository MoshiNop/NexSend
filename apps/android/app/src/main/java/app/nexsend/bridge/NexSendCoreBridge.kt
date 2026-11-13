package app.nexsend.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * JNI declarations mapped to `Java_app_nexsend_bridge_NexSendNative_*` in `libnexsend_ffi.so`.
 */
object NexSendNative {
    val isLoaded: Boolean = try {
        System.loadLibrary("nexsend_ffi")
        true
    } catch (_: Throwable) {
        false
    }

    external fun nativeCreate(isTablet: Boolean): Long
    external fun nativeEnableTenMinuteVisibility(handle: Long): Boolean
    external fun nativeSetTheme(handle: Long, modeOrdinal: Int): Boolean
    external fun nativeDestroy(handle: Long)
}

interface AndroidPlatformHardwareCallbacks {
    fun setMulticastLock(enabled: Boolean)
    fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray)
    fun startLocalHotspot(): Triple<String, String, String>
    fun stopLocalHotspot()
    fun queryAvailableStorageBytes(path: String): Long
}

class NexSendAndroidBridge(
    private val hardwareCallbacks: AndroidPlatformHardwareCallbacks,
    isTablet: Boolean = false
) {
    private val _stateSnapshotJson = MutableStateFlow("{}")
    val stateSnapshotJson: StateFlow<String> = _stateSnapshotJson.asStateFlow()

    val nativeHandle: Long = if (NexSendNative.isLoaded) {
        NexSendNative.nativeCreate(isTablet)
    } else {
        0L
    }

    fun enableTenMinuteVisibility(): Boolean {
        return if (nativeHandle != 0L) {
            NexSendNative.nativeEnableTenMinuteVisibility(nativeHandle)
        } else {
            false
        }
    }

    fun setThemeMode(modeOrdinal: Int): Boolean {
        return if (nativeHandle != 0L) {
            NexSendNative.nativeSetTheme(nativeHandle, modeOrdinal)
        } else {
            false
        }
    }

    fun onRustCoreEvent(eventJson: String, updatedSnapshotJson: String) {
        _stateSnapshotJson.value = updatedSnapshotJson
    }

    fun close() {
        if (nativeHandle != 0L) {
            NexSendNative.nativeDestroy(nativeHandle)
        }
    }
}
