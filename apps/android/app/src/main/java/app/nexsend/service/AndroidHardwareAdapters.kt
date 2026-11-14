package app.nexsend.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidPlatformHardwareCallbacks
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Real Android OS adapter for MulticastLock, LocalOnlyHotspot, BLE Advertising,
 * Battery Optimization queries, and StatFs.
 * Methods with exact JNI names are invoked by `crates/nexsend-ffi` via `nativeSetHardwareBridge`.
 */
class RealAndroidHardwareAdapter(private val context: Context) : AndroidPlatformHardwareCallbacks {

    private val lock = Any()
    private var multicastLock: WifiManager.MulticastLock? = null
    private var localHotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var activeAdvertiser: BluetoothLeAdvertiser? = null
    private var activeAdvertiseCallback: AdvertiseCallback? = null

    private val bleServiceUuid = ParcelUuid(UUID.fromString("0000FEEC-0000-1000-8000-00805F9B34FB"))

    fun hasHotspotPermission(): Boolean {
        val requiredPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(context, requiredPerm) == PackageManager.PERMISSION_GRANTED
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun buildBatteryOptimizationSettingsIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    override fun setMulticastLock(enabled: Boolean) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        synchronized(lock) {
            if (enabled) {
                if (multicastLock == null) {
                    multicastLock = wifi.createMulticastLock("nexsend_discovery").apply {
                        setReferenceCounted(false)
                    }
                }
                if (multicastLock?.isHeld == false) {
                    runCatching { multicastLock?.acquire() }
                }
            } else {
                if (multicastLock?.isHeld == true) {
                    runCatching { multicastLock?.release() }
                }
            }
        }
    }

    /** JNI-facing entrypoint called directly by `nexsend-ffi`. */
    @Suppress("unused")
    fun setBleAdvertising(enabled: Boolean, payloadHex: String) {
        val bytes = payloadHex.chunked(2).mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
        setBleDiscovery(enabled, bytes)
    }

    @SuppressLint("MissingPermission")
    override fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPerm) return
        }
        val btMgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = btMgr.adapter ?: return
        if (!adapter.isEnabled) return

        val advertiser = adapter.bluetoothLeAdvertiser ?: return
        synchronized(lock) {
            if (!enabled) {
                activeAdvertiseCallback?.let { cb ->
                    runCatching { activeAdvertiser?.stopAdvertising(cb) }
                }
                activeAdvertiseCallback = null
                activeAdvertiser = null
                return
            }

            if (activeAdvertiseCallback != null) return
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setConnectable(false)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .build()
            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceUuid(bleServiceUuid)
                .addServiceData(bleServiceUuid, payloadBytes.take(20).toByteArray())
                .build()
            val cb = object : AdvertiseCallback() {}
            runCatching {
                advertiser.startAdvertising(settings, data, cb)
                activeAdvertiser = advertiser
                activeAdvertiseCallback = cb
            }
        }
    }

    /** JNI-facing entrypoint called by `nexsend-ffi` -> returns JSON `{ssid, passphrase, gateway_ip}` or `""`. */
    @Suppress("unused")
    fun startLocalHotspotJson(): String {
        val (ssid, pass, gw) = startLocalHotspot()
        if (ssid.isBlank() || pass.isBlank()) return ""
        return JSONObject().apply {
            put("ssid", ssid)
            put("passphrase", pass)
            put("gateway_ip", gw)
        }.toString()
    }

    private fun extractCredentials(reservation: WifiManager.LocalOnlyHotspotReservation?): Pair<String, String>? {
        if (reservation == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val softAp = reservation.softApConfiguration
            val rawSsid = readSoftApSsid(softAp)
            val pass = softAp.passphrase ?: ""
            (rawSsid.ifBlank { "NexSend-Direct" }) to pass
        } else {
            @Suppress("DEPRECATION")
            val cfg = reservation.wifiConfiguration ?: return null
            @Suppress("DEPRECATION")
            val legacySsid = cfg.SSID ?: "NexSend-Direct"
            @Suppress("DEPRECATION")
            val legacyPass = cfg.preSharedKey ?: ""
            legacySsid to legacyPass
        }
    }

    private fun readSoftApSsid(softAp: SoftApConfiguration): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val bytes = softAp.wifiSsid?.bytes
            if (bytes != null && bytes.isNotEmpty()) String(bytes, Charsets.UTF_8) else ""
        } else {
            @Suppress("DEPRECATION")
            softAp.ssid ?: ""
        }
    }

    @SuppressLint("MissingPermission")
    override fun startLocalHotspot(): Triple<String, String, String> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return Triple("", "", "192.168.43.1")

        synchronized(lock) {
            extractCredentials(localHotspotReservation)?.let { (ssid, pass) ->
                if (pass.isNotBlank()) return Triple(ssid, pass, "192.168.43.1")
            }
        }

        if (!hasHotspotPermission()) {
            return Triple("", "", "192.168.43.1")
        }

        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<Triple<String, String, String>?>(null)

        try {
            wifi.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation?) {
                        synchronized(lock) {
                            localHotspotReservation = reservation
                        }
                        val (ssid, pass) = extractCredentials(reservation) ?: ("NexSend-Direct" to "")
                        resultRef.set(Triple(ssid, pass, "192.168.43.1"))
                        latch.countDown()
                    }

                    override fun onFailed(reason: Int) {
                        latch.countDown()
                    }
                },
                Handler(Looper.getMainLooper())
            )
            latch.await(6, TimeUnit.SECONDS)
        } catch (_: Throwable) {
            return Triple("", "", "192.168.43.1")
        }

        return resultRef.get() ?: Triple("", "", "192.168.43.1")
    }

    override fun stopLocalHotspot() {
        synchronized(lock) {
            runCatching { localHotspotReservation?.close() }
            localHotspotReservation = null
        }
    }

    override fun queryAvailableStorageBytes(path: String): Long {
        val target = File(path).takeIf { it.exists() } ?: context.filesDir
        val stat = StatFs(target.absolutePath)
        return stat.availableBytes
    }
}
