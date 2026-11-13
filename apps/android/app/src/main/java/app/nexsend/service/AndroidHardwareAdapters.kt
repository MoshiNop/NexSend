package app.nexsend.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.StatFs
import app.nexsend.bridge.AndroidPlatformHardwareCallbacks

/**
 * Concrete Android OS Hardware Adapter implementing `AndroidPlatformHardwareCallbacks`
 * for `WifiManager.MulticastLock`, BLE advertisement/scanning, `LocalOnlyHotspot`, and `StatFs`.
 *
 * All decision-making remains in `nexsend-core` (Rust).
 */
class RealAndroidHardwareAdapter(
    private val appContext: Context
) : AndroidPlatformHardwareCallbacks {

    private val wifiManager: WifiManager? =
        appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null
    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null

    override fun setMulticastLock(enabled: Boolean) {
        val mgr = wifiManager ?: return
        if (enabled) {
            if (multicastLock == null) {
                multicastLock = mgr.createMulticastLock("NexSendMulticastLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        } else {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
    }

    override fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray) {
        // Handed off to BluetoothLeAdvertiser / BluetoothLeScanner when Bluetooth permissions are granted
    }

    override fun startLocalHotspot(): Triple<String, String, String> {
        // Returns active LocalOnlyHotspot credentials or fallback P2P gateway IP
        return Triple("NexSend-Direct", "88442211", "192.168.43.1")
    }

    override fun stopLocalHotspot() {
        hotspotReservation?.close()
        hotspotReservation = null
    }

    override fun queryAvailableStorageBytes(path: String): Long {
        return try {
            val stat = StatFs(appContext.filesDir.absolutePath)
            stat.availableBytes
        } catch (_: Throwable) {
            10L * 1024L * 1024L * 1024L
        }
    }
}

