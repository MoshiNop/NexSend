package app.nexsend.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidPlatformHardwareCallbacks
import app.nexsend.bridge.NexSendDiagLog
import app.nexsend.bridge.ParsedBleFastBeacon
import app.nexsend.bridge.WifiDirectGroupResult
import app.nexsend.bridge.safeCatching
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Real Android OS adapter for MulticastLock, LocalOnlyHotspot, 5 GHz Wi-Fi Direct (`WifiP2pManager`),
 * BLE Fast Beacon (`BluetoothLeAdvertiser` + `BluetoothLeScanner`), Battery Optimization queries, and StatFs.
 * Methods with exact JNI names are invoked by `crates/nexsend-ffi` via `nativeSetHardwareBridge`.
 */
class RealAndroidHardwareAdapter(private val context: Context) : AndroidPlatformHardwareCallbacks {

    private val lock = Any()
    private var multicastLock: WifiManager.MulticastLock? = null
    private var engineWantsMulticast = false
    private var appOnScreen = false
    private var localHotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var onHotspotEnded: (() -> Unit)? = null
    private var activeAdvertiser: BluetoothLeAdvertiser? = null
    private var activeAdvertiseCallback: AdvertiseCallback? = null
    private var activeAdvertisedPayload: ByteArray = ByteArray(0)
    private var activeScanner: BluetoothLeScanner? = null
    private var activeScanCallback: ScanCallback? = null
    private var p2pManager: WifiP2pManager? = null
    private var p2pChannel: WifiP2pManager.Channel? = null

    @Volatile
    private var localBleDeviceIdHex: String = ""

    @Volatile
    private var bleWakeCallback: ((ParsedBleFastBeacon) -> Unit)? = null

    private val recentBlePeerWakeMs = ConcurrentHashMap<String, Long>()

    private val bleFastBeaconUuid = ParcelUuid(UUID.fromString(BLE_FAST_BEACON_SERVICE_UUID))
    private val bleInteropServiceUuid = ParcelUuid(UUID.fromString(BLE_FD6F_SERVICE_UUID))

    fun hasHotspotPermission(): Boolean {
        val requiredPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(context, requiredPerm) == PackageManager.PERMISSION_GRANTED
    }

    fun hasBleAdvertisePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_ADMIN
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasBleScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            val hasAdmin = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_ADMIN
            ) == PackageManager.PERMISSION_GRANTED
            val hasLoc = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            hasAdmin && hasLoc
        }
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun buildBatteryOptimizationSettingsIntent(): Intent {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isIgnoring = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        return if (!isIgnoring) {
            // The direct "allow" dialog (ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) only opens
            // for apps that declare REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, which NexSend does not
            // (it is a restricted permission). Open the system list instead, which needs none.
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun snapshotActiveIpv4Map(): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        safeCatching("HardwareAdapter", "snapshotActiveIpv4Map") {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (nif in ifaces) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.orEmpty()
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("169.254.")) {
                            out.add(name to ip)
                        }
                    }
                }
            }
        }
        return out
    }

    private fun pollHotspotGatewayIp(
        preHotspotSnapshot: Set<String>,
        maxWaitMs: Long = 1_500L,
        pollStepMs: Long = 100L,
        fallbackIp: String = DEFAULT_SOFTAP_FALLBACK_IP
    ): String {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (true) {
            val current = snapshotActiveIpv4Map()
            selectHotspotGatewayIp(preHotspotSnapshot, current, requireNewOrSoftAp = true)?.let {
                return it
            }
            val now = System.currentTimeMillis()
            if (now >= deadline) break
            try {
                Thread.sleep(pollStepMs.coerceAtMost(deadline - now))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        val finalSnapshot = snapshotActiveIpv4Map()
        return selectHotspotGatewayIp(
            preHotspotSnapshot,
            finalSnapshot,
            requireNewOrSoftAp = false,
            fallbackIp = fallbackIp
        ) ?: fallbackIp
    }

    override fun setMulticastLock(enabled: Boolean) = synchronized(lock) {
        engineWantsMulticast = enabled
        applyMulticastLock(engineWantsMulticast || appOnScreen)
    }

    override fun setAppOnScreen(onScreen: Boolean) = synchronized(lock) {
        appOnScreen = onScreen
        applyMulticastLock(engineWantsMulticast || appOnScreen)
    }

    /**
     * Without this lock many phones drop the announcements of other devices. The engine gives it
     * up while this device is hidden; the app keeps it as long as someone looks at the list.
     */
    private fun applyMulticastLock(enabled: Boolean) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        synchronized(lock) {
            if (enabled) {
                if (multicastLock == null) {
                    multicastLock = wifi.createMulticastLock("nexsend_discovery").apply {
                        setReferenceCounted(false)
                    }
                }
                if (multicastLock?.isHeld == false) {
                    safeCatching("HardwareAdapter", "acquire MulticastLock") {
                        multicastLock?.acquire()
                    }
                }
            } else {
                if (multicastLock?.isHeld == true) {
                    safeCatching("HardwareAdapter", "release MulticastLock") {
                        multicastLock?.release()
                    }
                }
            }
        }
    }

    override fun isMulticastLockHeld(): Boolean = synchronized(lock) {
        multicastLock?.isHeld == true
    }

    override fun setBleWakeCallback(localDeviceIdHex: String, onWake: ((ParsedBleFastBeacon) -> Unit)?) {
        localBleDeviceIdHex = localDeviceIdHex.filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
            .take(16)
            .uppercase(Locale.US)
        bleWakeCallback = onWake
    }

    override fun isBleDiscoveryActive(): Boolean = synchronized(lock) {
        activeAdvertiseCallback != null || activeScanCallback != null
    }

    /** JNI-facing hex fallback entrypoint called by legacy `nexsend-ffi` builds. */
    @Suppress("unused")
    fun setBleAdvertising(enabled: Boolean, payloadHex: String) {
        val bytes = decodeHexBytes(payloadHex)
        setBleDiscovery(enabled, bytes)
    }

    @SuppressLint("MissingPermission")
    private fun stopBleAdvertisingLocked() {
        activeAdvertiseCallback?.let { cb ->
            safeCatching("HardwareAdapter", "stop BLE advertising") {
                activeAdvertiser?.stopAdvertising(cb)
            }
        }
        activeAdvertiseCallback = null
        activeAdvertiser = null
        activeAdvertisedPayload = ByteArray(0)
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScanningLocked() {
        activeScanCallback?.let { cb ->
            safeCatching("HardwareAdapter", "stop BLE scanning") {
                activeScanner?.stopScan(cb)
            }
        }
        activeScanCallback = null
        activeScanner = null
    }

    private fun handleBleScanResult(result: ScanResult?) {
        val record = result?.scanRecord ?: return
        val serviceMap = record.serviceData ?: return
        val candidateBytes = serviceMap[bleFastBeaconUuid]
            ?: serviceMap[bleInteropServiceUuid]
            ?: serviceMap.values.firstOrNull { bytes ->
                bytes != null && bytes.size == BLE_FAST_BEACON_LEN &&
                    bytes[0] == 'N'.code.toByte() && bytes[1] == 'X'.code.toByte()
            }
            ?: return

        val parsed = parseBleFastBeacon(candidateBytes) ?: return
        val selfId = localBleDeviceIdHex
        if (selfId.isNotEmpty() && parsed.deviceIdHex.equals(selfId, ignoreCase = true)) {
            return
        }

        val now = System.currentTimeMillis()
        val lastWake = recentBlePeerWakeMs[parsed.deviceIdHex] ?: 0L
        if (now - lastWake < BLE_WAKE_DEBOUNCE_MS) {
            return
        }
        recentBlePeerWakeMs[parsed.deviceIdHex] = now
        if (recentBlePeerWakeMs.size > 64) {
            recentBlePeerWakeMs.entries.removeIf { now - it.value > 60_000L }
        }
        bleWakeCallback?.invoke(parsed)
    }

    @SuppressLint("MissingPermission")
    override fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray) {
        val btMgr = safeCatching("HardwareAdapter", "get BluetoothManager") {
            context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        }
        val adapter = safeCatching("HardwareAdapter", "get BluetoothAdapter") {
            btMgr?.adapter
        }
        val btEnabled = safeCatching("HardwareAdapter", "check adapter.isEnabled") {
            adapter?.isEnabled == true
        } ?: false

        synchronized(lock) {
            if (!enabled || adapter == null || !btEnabled) {
                stopBleAdvertisingLocked()
                stopBleScanningLocked()
                return
            }

            // 1. BLE Fast Beacon Low-Power Advertiser (20-byte "NX" service data frame)
            if (hasBleAdvertisePermission() && payloadBytes.size >= 2) {
                val frame20 = normalizeBleBeaconBytes(payloadBytes)
                val alreadySame = activeAdvertiseCallback != null && activeAdvertisedPayload.contentEquals(frame20)
                if (!alreadySame) {
                    stopBleAdvertisingLocked()
                    val advertiser = safeCatching("HardwareAdapter", "get bluetoothLeAdvertiser") {
                        adapter.bluetoothLeAdvertiser
                    }
                    if (advertiser != null) {
                        val settings = AdvertiseSettings.Builder()
                            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                            .setConnectable(false)
                            .setTimeout(0)
                            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_LOW)
                            .build()
                        val data = AdvertiseData.Builder()
                            .setIncludeDeviceName(false)
                            .setIncludeTxPowerLevel(false)
                            .addServiceData(bleFastBeaconUuid, frame20)
                            .build()
                        val cb = object : AdvertiseCallback() {
                            override fun onStartFailure(errorCode: Int) {
                                NexSendDiagLog.warn("HardwareAdapter", "BLE advertise failed (code=$errorCode)")
                            }
                        }
                        safeCatching("HardwareAdapter", "start BLE advertising") {
                            advertiser.startAdvertising(settings, data, cb)
                            activeAdvertiser = advertiser
                            activeAdvertiseCallback = cb
                            activeAdvertisedPayload = frame20
                        }
                    }
                }
            } else if (!hasBleAdvertisePermission()) {
                stopBleAdvertisingLocked()
            }

            // 2. BLE Fast Beacon Low-Power Scanner (wakes LAN discovery on incoming "NX" frame)
            if (hasBleScanPermission()) {
                if (activeScanCallback == null) {
                    val scanner = safeCatching("HardwareAdapter", "get bluetoothLeScanner") {
                        adapter.bluetoothLeScanner
                    }
                    if (scanner != null) {
                        val magicPrefix = byteArrayOf('N'.code.toByte(), 'X'.code.toByte())
                        val magicMask = byteArrayOf(0xFF.toByte(), 0xFF.toByte())
                        val filters = listOf(
                            ScanFilter.Builder()
                                .setServiceData(bleFastBeaconUuid, magicPrefix, magicMask)
                                .build(),
                            ScanFilter.Builder()
                                .setServiceData(bleInteropServiceUuid, magicPrefix, magicMask)
                                .build()
                        )
                        val scanSettings = ScanSettings.Builder()
                            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                            .build()
                        val scanCb = object : ScanCallback() {
                            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                                safeCatching("HardwareAdapter", "onScanResult") {
                                    handleBleScanResult(result)
                                }
                            }

                            override fun onBatchScanResults(results: MutableList<ScanResult>?) {
                                safeCatching("HardwareAdapter", "onBatchScanResults") {
                                    results?.forEach { handleBleScanResult(it) }
                                }
                            }

                            override fun onScanFailed(errorCode: Int) {
                                NexSendDiagLog.warn("HardwareAdapter", "BLE scan failed (code=$errorCode)")
                            }
                        }
                        safeCatching("HardwareAdapter", "start BLE scanning") {
                            scanner.startScan(filters, scanSettings, scanCb)
                            activeScanner = scanner
                            activeScanCallback = scanCb
                        }
                    }
                }
            } else {
                stopBleScanningLocked()
            }
        }
    }

    /**
     * Starts a high-throughput 5 GHz Wi-Fi Direct (`WifiP2pManager`) Group Owner link on API 29+
     * (`GROUP_OWNER_BAND_5GHZ` with automatic fallback to `GROUP_OWNER_BAND_AUTO` / legacy `createGroup` on API 26–28).
     */
    @SuppressLint("MissingPermission")
    override fun startWifiDirect5GhzGroup(): WifiDirectGroupResult? {
        if (!hasHotspotPermission()) return null
        val appCtx = context.applicationContext
        val mgr = appCtx.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return null

        stopWifiDirectGroup()

        val channel = safeCatching("HardwareAdapter", "WifiP2pManager.initialize") {
            mgr.initialize(appCtx, Looper.getMainLooper(), null)
        } ?: return null

        synchronized(lock) {
            p2pManager = mgr
            p2pChannel = channel
        }

        val preP2pIps = snapshotActiveIpv4Map().mapTo(HashSet()) { it.second }
        val requestedSsid = buildWifiDirectNetworkName()
        val requestedPass = generateWifiDirectPassphrase()
        var used5GhzBand = false

        val createdOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val latch5g = CountDownLatch(1)
            val ok5g = AtomicBoolean(false)
            val cfg5g = WifiP2pConfig.Builder()
                .setNetworkName(requestedSsid)
                .setPassphrase(requestedPass)
                .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                .build()
            safeCatching("HardwareAdapter", "createGroup 5GHz") {
                mgr.createGroup(
                    channel,
                    cfg5g,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            ok5g.set(true)
                            latch5g.countDown()
                        }

                        override fun onFailure(reason: Int) {
                            NexSendDiagLog.warn("HardwareAdapter", "5GHz WifiP2p createGroup fallback (reason=$reason)")
                            latch5g.countDown()
                        }
                    }
                )
                latch5g.await(4, TimeUnit.SECONDS)
            }
            if (ok5g.get()) {
                used5GhzBand = true
                true
            } else {
                val latchAuto = CountDownLatch(1)
                val okAuto = AtomicBoolean(false)
                val cfgAuto = WifiP2pConfig.Builder()
                    .setNetworkName(requestedSsid)
                    .setPassphrase(requestedPass)
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                    .build()
                safeCatching("HardwareAdapter", "createGroup Auto band") {
                    mgr.createGroup(
                        channel,
                        cfgAuto,
                        object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                okAuto.set(true)
                                latchAuto.countDown()
                            }

                            override fun onFailure(reason: Int) {
                                NexSendDiagLog.warn("HardwareAdapter", "Auto WifiP2p createGroup failed (reason=$reason)")
                                latchAuto.countDown()
                            }
                        }
                    )
                    latchAuto.await(4, TimeUnit.SECONDS)
                }
                okAuto.get()
            }
        } else {
            val latchLegacy = CountDownLatch(1)
            val okLegacy = AtomicBoolean(false)
            safeCatching("HardwareAdapter", "createGroup API 26-28") {
                mgr.createGroup(
                    channel,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            okLegacy.set(true)
                            latchLegacy.countDown()
                        }

                        override fun onFailure(reason: Int) {
                            NexSendDiagLog.warn("HardwareAdapter", "Legacy WifiP2p createGroup failed (reason=$reason)")
                            latchLegacy.countDown()
                        }
                    }
                )
                latchLegacy.await(4, TimeUnit.SECONDS)
            }
            okLegacy.get()
        }

        if (!createdOk) {
            stopWifiDirectGroup()
            return null
        }

        var resolvedGroup: WifiP2pGroup? = null
        val groupDeadline = System.currentTimeMillis() + 1_800L
        while (System.currentTimeMillis() < groupDeadline) {
            val infoLatch = CountDownLatch(1)
            val groupRef = AtomicReference<WifiP2pGroup?>(null)
            safeCatching("HardwareAdapter", "requestGroupInfo") {
                mgr.requestGroupInfo(channel) { group ->
                    groupRef.set(group)
                    infoLatch.countDown()
                }
                infoLatch.await(500, TimeUnit.MILLISECONDS)
            }
            val candidate = groupRef.get()
            if (candidate != null && !candidate.networkName.isNullOrBlank()) {
                resolvedGroup = candidate
                break
            }
            try {
                Thread.sleep(150L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }

        val finalSsid = resolvedGroup?.networkName?.takeIf { it.isNotBlank() } ?: requestedSsid
        val finalPass = resolvedGroup?.passphrase?.takeIf { it.isNotBlank() }
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) requestedPass else ""
        if (finalPass.isBlank()) {
            stopWifiDirectGroup()
            return null
        }

        val freqMhz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && resolvedGroup != null) {
            resolvedGroup.frequency
        } else {
            0
        }
        val bandLabel = when {
            freqMhz >= 4_900 -> "5 GHz (${freqMhz} MHz)"
            freqMhz in 2_400..2_500 -> "2.4 GHz (${freqMhz} MHz)"
            used5GhzBand -> "5 GHz"
            else -> "Wi-Fi Direct"
        }
        val gatewayIp = pollHotspotGatewayIp(
            preHotspotSnapshot = preP2pIps,
            maxWaitMs = 1_200L,
            pollStepMs = 100L,
            fallbackIp = DEFAULT_WIFI_DIRECT_FALLBACK_IP
        )
        return WifiDirectGroupResult(
            ssid = finalSsid,
            passphrase = finalPass,
            gatewayIp = gatewayIp,
            wifiQrString = formatWifiQrString(finalSsid, finalPass),
            bandLabel = bandLabel
        )
    }

    override fun stopWifiDirectGroup() {
        val (mgr, ch) = synchronized(lock) {
            val m = p2pManager
            val c = p2pChannel
            p2pManager = null
            p2pChannel = null
            m to c
        }
        if (mgr != null && ch != null) {
            val latch = CountDownLatch(1)
            safeCatching("HardwareAdapter", "WifiP2pManager.removeGroup") {
                mgr.removeGroup(
                    ch,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            latch.countDown()
                        }

                        override fun onFailure(reason: Int) {
                            latch.countDown()
                        }
                    }
                )
                latch.await(1, TimeUnit.SECONDS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                safeCatching("HardwareAdapter", "close WifiP2pManager.Channel") {
                    ch.close()
                }
            }
        }
    }

    /**
     * JNI-facing entrypoint called by `nexsend-ffi` -> returns JSON matching `HotspotCredentials`
     * (`{ssid, passphrase, gateway_ip, wifi_qr_string}`) or `""` on failure.
     */
    @Suppress("unused")
    fun startLocalHotspotJson(): String {
        val (ssid, pass, gw) = startLocalHotspot()
        if (ssid.isBlank() || pass.isBlank()) {
            stopLocalHotspot()
            return ""
        }
        return buildHotspotCredentialsJson(ssid, pass, gw)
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

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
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
            ?: return Triple("", "", DEFAULT_SOFTAP_FALLBACK_IP)

        synchronized(lock) {
            extractCredentials(localHotspotReservation)?.let { (ssid, pass) ->
                if (pass.isNotBlank()) {
                    val activeMap = snapshotActiveIpv4Map()
                    val gw = selectHotspotGatewayIp(emptySet(), activeMap, requireNewOrSoftAp = false)
                        ?: DEFAULT_SOFTAP_FALLBACK_IP
                    return Triple(ssid, pass, gw)
                }
            }
        }

        if (!hasHotspotPermission()) {
            return Triple("", "", DEFAULT_SOFTAP_FALLBACK_IP)
        }

        // Snapshot existing active IPv4 addresses BEFORE starting LocalOnlyHotspot.
        val preHotspotIps = snapshotActiveIpv4Map().mapTo(HashSet()) { it.second }
        val latch = CountDownLatch(1)
        val credsRef = AtomicReference<Pair<String, String>?>(null)
        var gaveUp = false

        try {
            wifi.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation?) {
                        synchronized(lock) {
                            if (gaveUp) {
                                // Nobody waits for it any more, and nothing in the app could stop it.
                                reservation?.close()
                                return
                            }
                            localHotspotReservation = reservation
                        }
                        credsRef.set(extractCredentials(reservation))
                        latch.countDown()
                    }

                    override fun onStopped() {
                        val onEnded = synchronized(lock) {
                            localHotspotReservation = null
                            onHotspotEnded
                        }
                        onEnded?.invoke()
                    }

                    override fun onFailed(reason: Int) {
                        NexSendDiagLog.warn("HardwareAdapter", "LocalOnlyHotspot onFailed(reason=$reason)")
                        latch.countDown()
                    }
                },
                Handler(Looper.getMainLooper())
            )
            if (!latch.await(6, TimeUnit.SECONDS)) synchronized(lock) { gaveUp = localHotspotReservation == null }
        } catch (e: Exception) {
            NexSendDiagLog.error("HardwareAdapter", "startLocalOnlyHotspot failed", e)
            stopLocalHotspot()
            return Triple("", "", DEFAULT_SOFTAP_FALLBACK_IP)
        }

        val (ssid, pass) = credsRef.get() ?: run {
            stopLocalHotspot()
            return Triple("", "", DEFAULT_SOFTAP_FALLBACK_IP)
        }
        if (ssid.isBlank() || pass.isBlank()) {
            stopLocalHotspot()
            return Triple("", "", DEFAULT_SOFTAP_FALLBACK_IP)
        }

        val gatewayIp = pollHotspotGatewayIp(preHotspotIps, maxWaitMs = 1_500L, pollStepMs = 100L)
        return Triple(ssid, pass, gatewayIp)
    }

    override fun setHotspotEndedCallback(onEnded: (() -> Unit)?) {
        synchronized(lock) { onHotspotEnded = onEnded }
    }

    override fun stopLocalHotspot() {
        synchronized(lock) {
            safeCatching("HardwareAdapter", "close LocalOnlyHotspotReservation") {
                localHotspotReservation?.close()
            }
            localHotspotReservation = null
        }
    }

    override fun queryAvailableStorageBytes(path: String): Long {
        val target = File(path).takeIf { it.exists() } ?: context.filesDir
        val stat = StatFs(target.absolutePath)
        return stat.availableBytes
    }

    companion object {
        const val DEFAULT_SOFTAP_FALLBACK_IP = "192.168.43.1"
        const val DEFAULT_WIFI_DIRECT_FALLBACK_IP = "192.168.49.1"
        const val BLE_FAST_BEACON_SERVICE_UUID = "00004E58-0000-1000-8000-00805F9B34FB"
        const val BLE_FD6F_SERVICE_UUID = "0000FD6F-0000-1000-8000-00805F9B34FB"
        const val BLE_FAST_BEACON_LEN = 20
        private const val BLE_WAKE_DEBOUNCE_MS = 8_000L
        private const val ALPHANUM = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private const val PASS_CHARS = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun decodeHexBytes(hex: String): ByteArray {
            val clean = hex.trim()
            if (clean.length < 2) return ByteArray(0)
            val pairCount = clean.length / 2
            val out = ByteArray(pairCount)
            var outIdx = 0
            for (i in 0 until pairCount) {
                val parsed = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return ByteArray(0)
                out[outIdx++] = parsed.toByte()
            }
            return out
        }

        fun normalizeBleBeaconBytes(raw: ByteArray): ByteArray {
            if (raw.size == BLE_FAST_BEACON_LEN) return raw.copyOf()
            val out = ByteArray(BLE_FAST_BEACON_LEN)
            raw.copyInto(out, destinationOffset = 0, startIndex = 0, endIndex = raw.size.coerceAtMost(BLE_FAST_BEACON_LEN))
            return out
        }

        /**
         * Encodes a 20-byte `BleFastBeacon` matching `nexsend_core::radio_coordinator::BleFastBeacon::to_bytes()`.
         */
        fun encodeBleFastBeacon(
            deviceIdHex: String,
            shortToken: String,
            isTablet: Boolean = false,
            supportsLan: Boolean = true,
            supportsWifiDirect: Boolean = true,
            supportsHotspot: Boolean = true
        ): ByteArray {
            val cleanHex = deviceIdHex
                .filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
                .padEnd(16, '0')
                .take(16)
            val idBytes = decodeHexBytes(cleanHex).let {
                if (it.size >= 8) it else ByteArray(8)
            }

            val out = ByteArray(BLE_FAST_BEACON_LEN)
            out[0] = 'N'.code.toByte()
            out[1] = 'X'.code.toByte()
            out[2] = 1 // version = 1
            val platformNibble = 1 // Android
            val formFactorNibble = if (isTablet) 2 else 1 // Tablet = 2, Phone = 1
            out[3] = ((platformNibble shl 4) or formFactorNibble).toByte()
            for (i in 0 until 8) {
                out[4 + i] = idBytes[i]
            }
            var caps = 0x08 // bit 3 = BLE
            if (supportsLan) caps = caps or 0x01
            if (supportsWifiDirect) caps = caps or 0x02
            if (supportsHotspot) caps = caps or 0x04
            out[12] = caps.toByte()

            val cleanToken = shortToken
                .filter { it.code in 0x21..0x7E && it != '-' && it != ' ' }
                .take(7)
                .toByteArray(Charsets.US_ASCII)
            cleanToken.copyInto(out, destinationOffset = 13, startIndex = 0, endIndex = cleanToken.size.coerceAtMost(7))
            return out
        }

        /**
         * Parses a 20-byte BLE service data payload into [ParsedBleFastBeacon].
         */
        fun parseBleFastBeacon(raw: ByteArray): ParsedBleFastBeacon? {
            if (raw.size != BLE_FAST_BEACON_LEN) return null
            if (raw[0] != 'N'.code.toByte() || raw[1] != 'X'.code.toByte()) return null
            val version = raw[2].toInt() and 0xFF
            val nibbleByte = raw[3].toInt() and 0xFF
            val platformNibble = (nibbleByte ushr 4) and 0x0F
            val formFactorNibble = nibbleByte and 0x0F
            val idHex = buildString(16) {
                for (i in 4 until 12) {
                    append(String.format(Locale.US, "%02X", raw[i].toInt() and 0xFF))
                }
            }
            val caps = raw[12].toInt() and 0xFF
            var tokenEnd = 20
            while (tokenEnd > 13 && raw[tokenEnd - 1] == 0.toByte()) {
                tokenEnd--
            }
            val shortToken = String(raw, 13, tokenEnd - 13, Charsets.UTF_8)
            return ParsedBleFastBeacon(
                version = version,
                platformNibble = platformNibble,
                formFactorNibble = formFactorNibble,
                deviceIdHex = idHex,
                supportsLan = (caps and 0x01) != 0,
                supportsWifiDirect = (caps and 0x02) != 0,
                supportsHotspot = (caps and 0x04) != 0,
                shortToken = shortToken
            )
        }

        fun buildWifiDirectNetworkName(suffix: String? = null): String {
            val cleanSuffix = suffix?.filter { it.isLetterOrDigit() }?.take(8)?.takeIf { it.isNotEmpty() }
                ?: run {
                    val rng = SecureRandom()
                    buildString(4) {
                        repeat(4) { append(ALPHANUM[rng.nextInt(ALPHANUM.length)]) }
                    }
                }
            return "DIRECT-NX-$cleanSuffix"
        }

        fun generateWifiDirectPassphrase(): String {
            val rng = SecureRandom()
            return buildString(12) {
                repeat(12) { append(PASS_CHARS[rng.nextInt(PASS_CHARS.length)]) }
            }
        }

        fun escapeWifiQr(raw: String): String = buildString(raw.length + 8) {
            for (ch in raw) {
                if (ch == '\\' || ch == ';' || ch == ',' || ch == '"' || ch == ':') {
                    append('\\')
                }
                append(ch)
            }
        }

        fun formatWifiQrString(ssid: String, passphrase: String): String =
            "WIFI:T:WPA;S:${escapeWifiQr(ssid)};P:${escapeWifiQr(passphrase)};;"

        private fun escapeJsonString(raw: String): String = buildString(raw.length + 4) {
            for (ch in raw) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) {
                        append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        append(ch)
                    }
                }
            }
        }

        fun buildHotspotCredentialsJson(ssid: String, passphrase: String, gatewayIp: String): String {
            val qr = formatWifiQrString(ssid, passphrase)
            return buildString(128) {
                append("{\"ssid\":\"")
                append(escapeJsonString(ssid))
                append("\",\"passphrase\":\"")
                append(escapeJsonString(passphrase))
                append("\",\"gateway_ip\":\"")
                append(escapeJsonString(gatewayIp))
                append("\",\"wifi_qr_string\":\"")
                append(escapeJsonString(qr))
                append("\"}")
            }
        }

        private fun isPrivateIpv4(ip: String): Boolean {
            if (ip.startsWith("192.168.") || ip.startsWith("10.")) return true
            if (ip.startsWith("172.")) {
                val secondOctet = ip.removePrefix("172.").substringBefore('.').toIntOrNull() ?: return false
                return secondOctet in 16..31
            }
            return false
        }

        private fun isSoftApInterfaceName(rawName: String): Boolean {
            val n = rawName.lowercase(Locale.US)
            return n.startsWith("ap") ||
                n.startsWith("swlan") ||
                n == "wlan1" ||
                n == "wlan2" ||
                n.startsWith("softap") ||
                n.contains("wifi_sap") ||
                n.startsWith("p2p")
        }

        private fun isVpnOrCellularInterfaceName(rawName: String): Boolean {
            return LocalNetworks.isMobileData(rawName) || LocalNetworks.isVpnOrVirtual(rawName)
        }

        /**
         * Selects the newly assigned SoftAP / Wi-Fi Direct IPv4 gateway address by comparing post-AP
         * interfaces against [preHotspotSnapshot].
         */
        fun selectHotspotGatewayIp(
            preHotspotSnapshot: Set<String>,
            activeInterfaces: List<Pair<String, String>>,
            requireNewOrSoftAp: Boolean,
            fallbackIp: String = DEFAULT_SOFTAP_FALLBACK_IP
        ): String? {
            // 1. Newly assigned private IPv4 on an explicit SoftAP / P2P interface (ap*, swlan*, wlan1, softap*, p2p*).
            activeInterfaces.firstOrNull { (name, ip) ->
                isSoftApInterfaceName(name) && isPrivateIpv4(ip) && ip !in preHotspotSnapshot
            }?.let { return it.second }

            // 2. Newly assigned private IPv4 on any non-VPN/non-cellular interface not present before hotspot started.
            activeInterfaces.firstOrNull { (name, ip) ->
                !isVpnOrCellularInterfaceName(name) && isPrivateIpv4(ip) && ip !in preHotspotSnapshot
            }?.let { return it.second }

            // 3. Existing explicit SoftAP / P2P interface IPv4 (e.g. if SoftAP interface was already up).
            activeInterfaces.firstOrNull { (name, ip) ->
                isSoftApInterfaceName(name) && isPrivateIpv4(ip)
            }?.let { return it.second }

            if (requireNewOrSoftAp) {
                return null
            }
            return fallbackIp
        }
    }
}
