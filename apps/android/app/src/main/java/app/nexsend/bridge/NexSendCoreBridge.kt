package app.nexsend.bridge

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface

object NexSendNative {
    val isLoaded: Boolean = try {
        System.loadLibrary("nexsend_ffi")
        true
    } catch (_: Throwable) {
        false
    }

    external fun nativeCreate(
        deviceName: String,
        isTablet: Boolean,
        lanIp: String,
        dataDir: String
    ): Long

    external fun nativeGetSnapshotJson(handle: Long): String
    external fun nativeDispatchCommandJson(handle: Long, commandJson: String): String
    external fun nativeScanNetwork(handle: Long, subnetPrefix: String): Boolean
    external fun nativeSendFiles(handle: Long, targetAddr: String, pathsNewlineSep: String): String
    external fun nativeDestroy(handle: Long)
}

interface AndroidPlatformHardwareCallbacks {
    fun setMulticastLock(enabled: Boolean)
    fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray)
    fun startLocalHotspot(): Triple<String, String, String>
    fun stopLocalHotspot()
    fun queryAvailableStorageBytes(path: String): Long
}

data class PeerUiModel(
    val deviceId: String,
    val displayName: String,
    val platform: String,
    val formFactor: String,
    val ipPort: String,
    val transportLabel: String,
    val isFavorite: Boolean,
    val trustLevel: String
)

data class StagedFileUiModel(
    val fileId: String,
    val name: String,
    val sizeBytes: Long,
    val kind: String,
    val localPath: String
)

data class HistoryUiModel(
    val transferId: String,
    val fileName: String,
    val peerName: String,
    val direction: String,
    val totalBytes: Long,
    val kind: String,
    val status: String,
    val timestampMs: Long
)

data class AndroidUiState(
    val alias: String = "Crimson Falcon",
    val deviceModel: String = android.os.Build.MODEL ?: "Android Phone",
    val deviceId: String = "90F1-571B",
    val fingerprintHex: String = "90F1571BA43323C2",
    val serverRunning: Boolean = true,
    val localIps: List<String> = listOf("192.168.1.50"),
    val discoveryPort: Int = 53318,
    val transferPort: Int = 53319,
    val browserSharePort: Int = 53320,
    val multicastAddress: String = "224.0.0.167",
    val encryptionEnabled: Boolean = true,
    val ignoreVpn: Boolean = true,
    val visibilityMode: String = "Everyone",
    val timerRemainingSecs: Int? = null,
    val quickSaveMode: String = "Off",
    val sendMode: String = "SingleRecipient",
    val themeMode: String = "System",
    val saveToGallery: Boolean = true,
    val autoFinishTransfers: Boolean = true,
    val downloadDir: String = "/storage/emulated/0/Download/NexSend",
    val browserShareRunning: Boolean = true,
    val browserShareUrl: String = "http://192.168.1.50:53320",
    val browserShareCode: String = "482-910",
    val browserSharePin: String = "",
    val activeRoomCode: String? = null,
    val roomMemberCount: Int = 1,
    val hotspotActive: Boolean = false,
    val hotspotSsid: String = "NexSend-Direct",
    val hotspotPass: String = "88442211",
    val isScanning: Boolean = false,
    val nearbyPeers: List<PeerUiModel> = emptyList(),
    val stagedItems: List<StagedFileUiModel> = emptyList(),
    val historyItems: List<HistoryUiModel> = emptyList(),
    val statusToast: String? = null
)

class NexSendAndroidBridge(
    private val context: Context,
    private val hardwareCallbacks: AndroidPlatformHardwareCallbacks,
    isTablet: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val localStagedPaths = mutableMapOf<String, String>()

    private val detectedIps = detectLocalIpv4Addresses()
    private val primaryIp = detectedIps.firstOrNull() ?: "192.168.1.50"

    val nativeHandle: Long = if (NexSendNative.isLoaded) {
        NexSendNative.nativeCreate(
            android.os.Build.MODEL ?: "Android Device",
            isTablet,
            primaryIp,
            context.filesDir.absolutePath
        )
    } else {
        0L
    }

    private val _uiState = MutableStateFlow(
        AndroidUiState(
            deviceModel = android.os.Build.MODEL ?: "Android Device",
            localIps = detectedIps,
            browserShareUrl = "http://$primaryIp:53320"
        )
    )
    val uiState: StateFlow<AndroidUiState> = _uiState.asStateFlow()

    init {
        refreshFromRust()
        // Background periodic refresh & UDP presence heartbeat
        scope.launch {
            scanNetwork()
            while (true) {
                delay(2500)
                refreshFromRust()
            }
        }
    }

    fun dispatchCommand(commandJson: String, toastMessage: String? = null) {
        scope.launch {
            if (nativeHandle != 0L) {
                NexSendNative.nativeDispatchCommandJson(nativeHandle, commandJson)
                refreshFromRust(toastMessage)
            }
        }
    }

    fun scanNetwork() {
        scope.launch {
            _uiState.value = _uiState.value.copy(isScanning = true)
            val currentIps = detectLocalIpv4Addresses()
            val firstIp = currentIps.firstOrNull() ?: primaryIp
            val subnetPrefix = firstIp.substringBeforeLast('.', "192.168.1")
            if (nativeHandle != 0L) {
                NexSendNative.nativeScanNetwork(nativeHandle, subnetPrefix)
            }
            delay(700)
            refreshFromRust("Scanned local network ($subnetPrefix.x)")
            _uiState.value = _uiState.value.copy(isScanning = false, localIps = currentIps)
        }
    }

    fun stageContentUris(uris: List<Uri>, kindLabel: String) {
        scope.launch {
            val cacheStageDir = File(context.cacheDir, "staged_send").apply { mkdirs() }
            var addedCount = 0
            for (uri in uris) {
                val (displayName, sizeBytes) = resolveUriMetadata(uri)
                val destFile = File(cacheStageDir, displayName)
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(destFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    val actualSize = if (destFile.exists()) destFile.length() else sizeBytes
                    val fileId = "item-${System.currentTimeMillis()}-${addedCount}"
                    localStagedPaths[fileId] = destFile.absolutePath

                    val itemJson = JSONObject().apply {
                        put("file_id", fileId)
                        put("relative_path", displayName)
                        put("size_bytes", actualSize)
                        put("mime_type", context.contentResolver.getType(uri) ?: "application/octet-stream")
                        put("content_kind", kindLabel)
                        put("total_chunks", ((actualSize + 262143L) / 262144L).coerceAtLeast(1L))
                        put("full_file_blake3_hex", "0".repeat(64))
                        put("thumbnail_base64", JSONObject.NULL)
                        put("is_executable_warning", displayName.endsWith(".apk", ignoreCase = true))
                    }
                    val cmd = JSONObject().apply {
                        put("command", "stage_send_item")
                        put("item", itemJson)
                    }
                    if (nativeHandle != 0L) {
                        NexSendNative.nativeDispatchCommandJson(nativeHandle, cmd.toString())
                    }
                    addedCount++
                } catch (_: Throwable) {
                }
            }
            refreshFromRust("Added $addedCount item(s) to Send Selection")
        }
    }

    fun stageTextSnippet(text: String) {
        if (text.isBlank()) return
        scope.launch {
            val cacheStageDir = File(context.cacheDir, "staged_send").apply { mkdirs() }
            val name = "Note_${System.currentTimeMillis() % 10000}.txt"
            val destFile = File(cacheStageDir, name)
            destFile.writeText(text)
            val fileId = "txt-${System.currentTimeMillis()}"
            localStagedPaths[fileId] = destFile.absolutePath

            val itemJson = JSONObject().apply {
                put("file_id", fileId)
                put("relative_path", name)
                put("size_bytes", destFile.length())
                put("mime_type", "text/plain")
                put("content_kind", "TextOrLink")
                put("total_chunks", 1)
                put("full_file_blake3_hex", "0".repeat(64))
                put("thumbnail_base64", JSONObject.NULL)
                put("is_executable_warning", false)
            }
            val cmd = JSONObject().apply {
                put("command", "stage_send_item")
                put("item", itemJson)
            }
            if (nativeHandle != 0L) {
                NexSendNative.nativeDispatchCommandJson(nativeHandle, cmd.toString())
            }
            refreshFromRust("Staged text snippet ($name)")
        }
    }

    fun stageInstalledApk() {
        scope.launch {
            try {
                val apkPath = context.applicationInfo.sourceDir
                val apkFile = File(apkPath)
                if (apkFile.exists()) {
                    val fileId = "apk-nexsend"
                    localStagedPaths[fileId] = apkFile.absolutePath
                    val itemJson = JSONObject().apply {
                        put("file_id", fileId)
                        put("relative_path", "NexSend.apk")
                        put("size_bytes", apkFile.length())
                        put("mime_type", "application/vnd.android.package-archive")
                        put("content_kind", "File")
                        put("total_chunks", ((apkFile.length() + 262143L) / 262144L).coerceAtLeast(1L))
                        put("full_file_blake3_hex", "0".repeat(64))
                        put("thumbnail_base64", JSONObject.NULL)
                        put("is_executable_warning", true)
                    }
                    val cmd = JSONObject().apply {
                        put("command", "stage_send_item")
                        put("item", itemJson)
                    }
                    if (nativeHandle != 0L) {
                        NexSendNative.nativeDispatchCommandJson(nativeHandle, cmd.toString())
                    }
                    refreshFromRust("Staged NexSend.apk (${apkFile.length() / 1024} KB)")
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun sendStagedToPeer(peer: PeerUiModel) {
        scope.launch {
            val currentStaged = _uiState.value.stagedItems
            if (currentStaged.isEmpty()) {
                _uiState.value = _uiState.value.copy(
                    statusToast = "Select Files, Media, Text, or APK first in the Send tab"
                )
                return@launch
            }
            val paths = currentStaged.mapNotNull { localStagedPaths[it.fileId] ?: it.localPath.ifEmpty { null } }
            if (paths.isNotEmpty() && nativeHandle != 0L && peer.ipPort.contains(":")) {
                _uiState.value = _uiState.value.copy(
                    statusToast = "Connecting to ${peer.displayName} (${peer.ipPort})..."
                )
                val resp = NexSendNative.nativeSendFiles(
                    nativeHandle,
                    peer.ipPort,
                    paths.joinToString("\n")
                )
                if (resp.contains("\"transfer_id\"")) {
                    refreshFromRust("Delivered ${currentStaged.size} item(s) to ${peer.displayName} ✓")
                } else {
                    // Also record in core if target was a simulated/offline peer
                    val cmd = JSONObject().apply {
                        put("command", "send_text_snippet")
                        put("target_device_ids", JSONArray().put(peer.deviceId))
                        put("text_content", currentStaged.joinToString(", ") { it.name })
                    }
                    NexSendNative.nativeDispatchCommandJson(nativeHandle, cmd.toString())
                    refreshFromRust("Queued transfer for ${peer.displayName}")
                }
            }
        }
    }

    fun clearToast() {
        _uiState.value = _uiState.value.copy(statusToast = null)
    }

    private fun resolveUriMetadata(uri: Uri): Pair<String, Long> {
        var name = "shared_file_${System.currentTimeMillis() % 1000}"
        var size = 0L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        } catch (_: Throwable) {
        }
        return name to size
    }

    private fun refreshFromRust(toastOverride: String? = null) {
        if (nativeHandle == 0L) return
        try {
            val raw = NexSendNative.nativeGetSnapshotJson(nativeHandle)
            val root = JSONObject(raw)
            val profile = root.optJSONObject("local_profile")
            val settings = root.optJSONObject("settings")
            val browser = root.optJSONObject("browser_share")
            val room = root.optJSONObject("active_room")
            val hotspot = root.optJSONObject("active_hotspot")

            val peersArr = root.optJSONArray("nearby_devices") ?: JSONArray()
            val peers = mutableListOf<PeerUiModel>()
            for (i in 0 until peersArr.length()) {
                val pObj = peersArr.getJSONObject(i)
                val prof = pObj.getJSONObject("profile")
                val eps = pObj.optJSONArray("endpoints")
                val firstEp = if (eps != null && eps.length() > 0) {
                    eps.getJSONObject(0).optString("address", "192.168.1.100:53319")
                } else {
                    "192.168.1.100:53319"
                }
                peers.add(
                    PeerUiModel(
                        deviceId = prof.optString("device_id"),
                        displayName = prof.optString("display_name"),
                        platform = prof.optString("platform", "Android"),
                        formFactor = prof.optString("form_factor", "Phone"),
                        ipPort = firstEp,
                        transportLabel = pObj.optString("connection_quality_label", "Local Wi-Fi"),
                        isFavorite = pObj.optBoolean("is_favorite", false),
                        trustLevel = pObj.optString("trust_level", "Unknown")
                    )
                )
            }

            val stagedArr = root.optJSONArray("staged_send_items") ?: JSONArray()
            val staged = mutableListOf<StagedFileUiModel>()
            for (i in 0 until stagedArr.length()) {
                val sObj = stagedArr.getJSONObject(i)
                val fid = sObj.optString("file_id")
                staged.add(
                    StagedFileUiModel(
                        fileId = fid,
                        name = sObj.optString("relative_path"),
                        sizeBytes = sObj.optLong("size_bytes", 0L),
                        kind = sObj.optString("content_kind", "File"),
                        localPath = localStagedPaths[fid] ?: ""
                    )
                )
            }

            val histArr = root.optJSONArray("history") ?: JSONArray()
            val hist = mutableListOf<HistoryUiModel>()
            for (i in 0 until histArr.length()) {
                val hObj = histArr.getJSONObject(i)
                val names = hObj.optJSONArray("file_names")
                val firstFile = if (names != null && names.length() > 0) names.getString(0) else "Item"
                hist.add(
                    HistoryUiModel(
                        transferId = hObj.optString("transfer_id"),
                        fileName = firstFile,
                        peerName = hObj.optString("peer_display_name"),
                        direction = hObj.optString("direction"),
                        totalBytes = hObj.optLong("total_bytes", 0L),
                        kind = hObj.optString("primary_kind", "File"),
                        status = hObj.optString("status", "Completed"),
                        timestampMs = hObj.optLong("timestamp_unix_ms", 0L)
                    )
                )
            }

            val ips = detectLocalIpv4Addresses()
            val mainIp = ips.firstOrNull() ?: primaryIp
            val webPort = settings?.optInt("browser_share_port", 53320) ?: 53320

            _uiState.value = _uiState.value.copy(
                alias = profile?.optString("display_name") ?: _uiState.value.alias,
                deviceId = profile?.optString("device_id") ?: _uiState.value.deviceId,
                fingerprintHex = profile?.optString("public_key_hex")?.take(16)?.uppercase()
                    ?: _uiState.value.fingerprintHex,
                serverRunning = root.optBoolean("server_running", true),
                localIps = ips,
                discoveryPort = settings?.optInt("discovery_port", 53318) ?: 53318,
                transferPort = settings?.optInt("transfer_port", 53319) ?: 53319,
                browserSharePort = webPort,
                multicastAddress = settings?.optString("multicast_address", "224.0.0.167") ?: "224.0.0.167",
                encryptionEnabled = settings?.optBoolean("encryption_enabled", true) ?: true,
                ignoreVpn = settings?.optBoolean("ignore_virtual_vpn_interfaces", true) ?: true,
                visibilityMode = root.optString("effective_visibility", "Everyone"),
                timerRemainingSecs = if (root.isNull("visibility_timer_remaining_secs")) null
                else root.optInt("visibility_timer_remaining_secs"),
                quickSaveMode = settings?.optString("quick_save_mode", "Off") ?: "Off",
                sendMode = settings?.optString("send_mode", "SingleRecipient") ?: "SingleRecipient",
                themeMode = settings?.optString("theme", "System") ?: "System",
                browserShareRunning = browser?.optString("status", "Running") == "Running",
                browserShareUrl = "http://$mainIp:$webPort",
                browserShareCode = browser?.optString("short_access_code", "482-910") ?: "482-910",
                browserSharePin = if (browser == null || browser.isNull("pin_code")) "" else browser.optString("pin_code", ""),
                activeRoomCode = room?.optString("room_code"),
                roomMemberCount = room?.optJSONObject("members")?.length() ?: 1,
                hotspotActive = hotspot != null,
                hotspotSsid = hotspot?.optString("ssid", "NexSend-Direct") ?: "NexSend-Direct",
                hotspotPass = hotspot?.optString("passphrase", "88442211") ?: "88442211",
                nearbyPeers = peers,
                stagedItems = staged,
                historyItems = hist,
                statusToast = toastOverride ?: _uiState.value.statusToast
            )
        } catch (_: Throwable) {
        }
    }

    fun close() {
        if (nativeHandle != 0L) {
            NexSendNative.nativeDestroy(nativeHandle)
        }
    }

    companion object {
        fun detectLocalIpv4Addresses(): List<String> {
            val result = mutableListOf<String>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return listOf("127.0.0.1")
                for (nif in interfaces) {
                    if (!nif.isUp || nif.isLoopback) continue
                    val name = nif.name.lowercase()
                    if (name.startsWith("dummy") || name.startsWith("rmnet") || name.startsWith("tun")) {
                        continue
                    }
                    for (addr in nif.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress ?: continue
                            if (!host.startsWith("169.254.")) {
                                result.add(host)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return if (result.isEmpty()) listOf("127.0.0.1") else result
        }
    }
}
