package app.nexsend.bridge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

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
    external fun nativeSendText(handle: Long, targetAddr: String, textContent: String): String
    external fun nativeStartSendFilesAsync(handle: Long, targetAddr: String, pathsNewlineSep: String): String
    external fun nativeStartSendTextAsync(handle: Long, targetAddr: String, textContent: String): String
    external fun nativeGetPairingUri(handle: Long): String
    external fun nativeSetEventListener(handle: Long, callback: Any)
    external fun nativeSetHardwareBridge(handle: Long, bridge: Any)
    external fun nativeShutdown(handle: Long)
    external fun nativeDestroy(handle: Long)
    external fun nativeVaultDeriveKeyHex(pin: String, saltHex: String, iterations: Int): String
    external fun nativeVaultComputeVerifier(keyHex: String): String
    external fun nativeVaultEncryptFileV2(keyHex: String, srcPath: String, dstPath: String): String
    external fun nativeVaultDecryptFile(keyHex: String, srcPath: String, dstPath: String): String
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
    val localPath: String,
    val progressFraction: Float = 1.0f,
    val isPaused: Boolean = false
)

data class IncomingTransferPromptUiModel(
    val transferId: String,
    val senderName: String,
    val itemCount: Int,
    val itemNames: List<String>,
    val totalBytes: Long,
    val textPreview: String?,
    val sasDigits: String?,
    val sasEmojis: List<String>,
    val hasExecutableWarning: Boolean
)

data class SasPairingPromptUiModel(
    val deviceId: String,
    val peerName: String,
    val sasDigits: String,
    val sasEmojis: List<String>
)

data class IncomingTextUiModel(
    val senderName: String,
    val textContent: String,
    val savedPath: String?
)

data class BrowserUploadApprovalUiModel(
    val requestId: String,
    val clientLabel: String,
    val fileNames: List<String>,
    val totalBytes: Long
)

data class BrowserVisitorApprovalUiModel(
    val requestId: String,
    val visitorLabel: String
)

data class ActiveTransferUiModel(
    val transferId: String,
    val peerName: String,
    val direction: String,
    val statusLabel: String,
    val isPaused: Boolean,
    val percentComplete: Float,
    val speedMbPerSec: Int,
    val etaSeconds: Long?,
    val itemCount: Int
)

data class HistoryUiModel(
    val transferId: String,
    val fileName: String,
    val peerName: String,
    val direction: String,
    val totalBytes: Long,
    val kind: String,
    val status: String,
    val timestampMs: Long,
    val formattedTime: String,
    val savedPaths: List<String> = emptyList()
)

data class TrustedDeviceUiModel(
    val deviceId: String,
    val displayName: String,
    val deviceModel: String,
    val platform: String,
    val trustLevel: String,
    val isFavorite: Boolean,
    val lastSeenUnixMs: Long
)

data class InstalledAppUiModel(
    val appName: String,
    val packageName: String,
    val apkPath: String,
    val sizeBytes: Long,
    val splitApkPaths: List<String> = emptyList()
)

data class VaultFileUiModel(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val encryptedPath: String,
    val lockedAtFormatted: String
)

data class TrashFileUiModel(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val trashPath: String,
    val deletedAtFormatted: String
)

data class RecentFileUiModel(
    val id: String,
    val name: String,
    val category: String,
    val sizeBytes: Long,
    val localPath: String,
    val contentUriString: String,
    val accentIndex: Int
)

data class DiagnosticFindingUiModel(
    val checkId: String,
    val title: String,
    val severity: String,
    val plainExplanation: String,
    val suggestedFix: String? = null
)

data class RoomMemberUiModel(
    val deviceId: String,
    val displayName: String,
    val platform: String
)

data class RoomDroppedItemUiModel(
    val itemId: String,
    val senderName: String,
    val title: String,
    val sizeBytes: Long
)

data class AndroidUiState(
    val nativeLibraryLoaded: Boolean = NexSendNative.isLoaded,
    val alias: String = Build.MODEL ?: "Android Phone",
    val deviceModel: String = Build.MODEL ?: "Android Phone",
    val deviceId: String = "90F1-571B",
    val fingerprintHex: String = "90F1571BA43323C2",
    val publicKeyHex: String = "",
    val localPairingUri: String = "",
    val serverRunning: Boolean = true,
    val localIps: List<String> = listOf("192.168.1.100"),
    val discoveryPort: Int = 53318,
    val transferPort: Int = 53319,
    val browserSharePort: Int = 53320,
    val multicastAddress: String = "224.0.0.167",
    val encryptionEnabled: Boolean = true,
    val encryptFilesBeforeSend: Boolean = true,
    val secureShareAes256: Boolean = true,
    val speedBoostEnabled: Boolean = true,
    val autoCloseWhenDone: Boolean = true,
    val largeFileLinkExpiry: String = "All moments",
    val largeFileLinkPasswordEnabled: Boolean = false,
    val largeFileLinkPassword: String = "",
    val browserShareRequireApproval: Boolean = true,
    val ignoreVpn: Boolean = true,
    val visibilityMode: String = "Everyone",
    val timerRemainingSecs: Int? = null,
    val quickSaveMode: String = "Off",
    val conflictResolutionPolicy: String = "Rename",
    val sendMode: String = "SingleRecipient",
    val themeMode: String = "System",
    val localeCode: String = "en",
    val isRtl: Boolean = false,
    val localizedStrings: Map<String, String> = emptyMap(),
    val saveToGallery: Boolean = true,
    val autoFinishTransfers: Boolean = true,
    val downloadDir: String = "Downloads/NexSend",
    val customDownloadTreeUriString: String? = null,
    val browserShareRunning: Boolean = true,
    val browserShareUrl: String = "http://192.168.1.100:53320",
    val browserShareCode: String = "482-910",
    val browserSharePin: String = "",
    val browserShareHasApprovedVisitor: Boolean = false,
    val browserShareRequireVisitorApproval: Boolean = true,
    val activeRoomCode: String? = null,
    val roomMemberCount: Int = 1,
    val roomMembers: List<RoomMemberUiModel> = emptyList(),
    val roomDroppedItems: List<RoomDroppedItemUiModel> = emptyList(),
    val hotspotActive: Boolean = false,
    val hotspotSsid: String = "NexSend-Direct",
    val hotspotPass: String = "88442211",
    val isScanning: Boolean = false,
    val isStagingFiles: Boolean = false,
    val stagingFileCount: Int = 0,
    val pendingTargetPeer: PeerUiModel? = null,
    val isRunningDiagnostics: Boolean = false,
    val diagnosticOverallHealthy: Boolean? = null,
    val diagnosticFindings: List<DiagnosticFindingUiModel> = emptyList(),
    val diagnosticScrubbedLog: String = "",
    val isAllPaused: Boolean = false,
    val isTransferringNow: Boolean = false,
    val powerLocksActive: Boolean = false,
    val activeNetworkSummary: String = "Active LAN",
    val activeTransferProgress: Float = 0.0f,
    val activeTransferSpeedMbPerSec: Int = 0,
    val activeTransferRemainingText: String = "Ready to send",
    val storageUsedGb: Int = 64,
    val storageTotalGb: Int = 128,
    val storageFreeGb: Int = 64,
    val storagePrimaryFraction: Float = 0.45f,
    val storageSecondaryFraction: Float = 0.15f,
    val nearbyPeers: List<PeerUiModel> = emptyList(),
    val trustedDevices: List<TrustedDeviceUiModel> = emptyList(),
    val stagedItems: List<StagedFileUiModel> = emptyList(),
    val historyItems: List<HistoryUiModel> = emptyList(),
    val installedApps: List<InstalledAppUiModel> = emptyList(),
    val vaultItems: List<VaultFileUiModel> = emptyList(),
    val trashItems: List<TrashFileUiModel> = emptyList(),
    val recentFiles: List<RecentFileUiModel> = emptyList(),
    val receivedFiles: List<RecentFileUiModel> = emptyList(),
    val activeTransfers: List<ActiveTransferUiModel> = emptyList(),
    val sasPrompts: List<SasPairingPromptUiModel> = emptyList(),
    val incomingPrompts: List<IncomingTransferPromptUiModel> = emptyList(),
    val incomingTextAlert: IncomingTextUiModel? = null,
    val browserUploadApprovals: List<BrowserUploadApprovalUiModel> = emptyList(),
    val browserVisitorApprovals: List<BrowserVisitorApprovalUiModel> = emptyList(),
    val vaultPinInitialized: Boolean = false,
    val vaultUnlocked: Boolean = false,
    val browserLinkExpired: Boolean = false,
    val statusToast: String? = null
)

class NexSendAndroidBridge(
    private val context: Context,
    private val hardwareCallbacks: AndroidPlatformHardwareCallbacks,
    isTablet: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nativeLock = Any()
    private val isClosed = AtomicBoolean(false)

    private val localStagedPaths = ConcurrentHashMap<String, String>()
    private val pausedFileIds = ConcurrentHashMap.newKeySet<String>()
    private val progressByFileId = ConcurrentHashMap<String, Float>()
    private val stagedIdCounter = AtomicLong(0L)
    private val failedVaultAttempts = AtomicLong(0L)
    @Volatile
    private var vaultLockedUntilMs: Long = 0L

    @Volatile
    private var activeTransferJob: Job? = null

    @Volatile
    private var activeOutgoingTransferId: String? = null

    private val vaultDir = File(context.filesDir, "safe_vault").apply { mkdirs() }
    private val trashDir = File(context.filesDir, "trash_bin").apply { mkdirs() }
    private val stageDir = File(context.cacheDir, "staged_send").apply { mkdirs() }
    private val rustIncomingDir = File(context.filesDir, "Downloads").apply { mkdirs() }
    private val stagedPathsMapFile = File(context.filesDir, "staged_paths.json")
    private val exportedIndexFile = File(context.filesDir, "exported_received_index.json")
    private val exportMutex = Mutex()

    private val vaultPrefs = context.getSharedPreferences("nexsend_vault_prefs", Context.MODE_PRIVATE)
    private val syncPrefs = context.getSharedPreferences("nexsend_sync_prefs", Context.MODE_PRIVATE)

    @Volatile
    private var activeVaultPin: String? = null

    @Volatile
    private var activeVaultKeyHex: String? = null

    @Volatile
    private var activeWifiRequestCallback: ConnectivityManager.NetworkCallback? = null

    private val legacyPublicDownloadsDir: File? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching {
                @Suppress("DEPRECATION")
                File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "NexSend"
                ).apply { mkdirs() }
            }.getOrNull()
        } else {
            null
        }

    private val detectedIps = detectLocalIpv4Addresses()
    private val primaryIp = detectedIps.firstOrNull() ?: "127.0.0.1"

    private val nativeHandleRef = AtomicLong(
        if (NexSendNative.isLoaded) {
            NexSendNative.nativeCreate(
                Build.MODEL ?: "Android Phone",
                isTablet,
                primaryIp,
                context.filesDir.absolutePath
            )
        } else {
            0L
        }
    )

    val nativeHandle: Long
        get() = nativeHandleRef.get()

    private inline fun <T> withNativeHandle(block: (Long) -> T): T? {
        if (isClosed.get()) return null
        val h = nativeHandleRef.get()
        return if (h == 0L || isClosed.get()) null else block(h)
    }

    private val eventCallbackBridge = object {
        @Suppress("unused")
        fun onCoreEvent(eventJson: String) {
            if (!isClosed.get()) {
                handleCoreEventJson(eventJson)
            }
        }
    }

    private val initialCustomUri = syncPrefs.getString(KEY_CUSTOM_TREE_URI, null)
    private val initialCustomLabel = syncPrefs.getString(KEY_CUSTOM_TREE_LABEL, null)

    private val _uiState = MutableStateFlow(
        AndroidUiState(
            alias = Build.MODEL ?: "Android Phone",
            deviceModel = Build.MODEL ?: "Android Phone",
            localIps = detectedIps,
            downloadDir = initialCustomLabel ?: "Downloads/NexSend",
            customDownloadTreeUriString = initialCustomUri,
            browserShareUrl = "http://$primaryIp:53320",
            vaultPinInitialized = vaultPrefs.contains("vault_verifier") || vaultPrefs.contains("vault_pin_hash")
        )
    )
    val uiState: StateFlow<AndroidUiState> = _uiState.asStateFlow()

    init {
        loadPersistedStagedPaths()
        withNativeHandle { h ->
            NexSendNative.nativeSetHardwareBridge(h, hardwareCallbacks)
            NexSendNative.nativeSetEventListener(h, eventCallbackBridge)
        }
        refreshAllMediaAndStorage()
        refreshFromRust()
        scope.launch {
            loadInstalledApps()
            scanNetwork()
            while (!isClosed.get()) {
                delay(15_000)
                if (isClosed.get()) break
                syncIncomingFilesToPublicDownloads()
                refreshFromRust()
            }
        }
    }

    private fun handleCoreEventJson(eventJson: String) {
        scope.launch {
            try {
                val obj = JSONObject(eventJson)
                when (obj.optString("event")) {
                    "incoming_transfer_request" -> {
                        val sender = obj.optJSONObject("sender")
                        val itemsArr = obj.optJSONArray("items") ?: JSONArray()
                        val itemNames = mutableListOf<String>()
                        var hasExec = false
                        for (i in 0 until itemsArr.length()) {
                            val it = itemsArr.getJSONObject(i)
                            itemNames.add(it.optString("relative_path", "File"))
                            if (it.optBoolean("is_executable_warning", false)) hasExec = true
                        }
                        val sasObj = obj.optJSONObject("sas")
                        val emojis = mutableListOf<String>()
                        val emoArr = sasObj?.optJSONArray("emojis")
                        if (emoArr != null) {
                            for (i in 0 until emoArr.length()) emojis.add(emoArr.getString(i))
                        }
                        val prompt = IncomingTransferPromptUiModel(
                            transferId = obj.optString("transfer_id"),
                            senderName = sender?.optString("display_name") ?: "Nearby Peer",
                            itemCount = itemsArr.length(),
                            itemNames = itemNames,
                            totalBytes = obj.optLong("total_bytes", 0L),
                            textPreview = if (obj.isNull("text_preview")) null else obj.optString("text_preview"),
                            sasDigits = sasObj?.optString("digits"),
                            sasEmojis = emojis,
                            hasExecutableWarning = hasExec
                        )
                        _uiState.update { state ->
                            if (state.incomingPrompts.any { it.transferId == prompt.transferId }) {
                                state
                            } else {
                                state.copy(incomingPrompts = state.incomingPrompts + prompt)
                            }
                        }
                    }
                    "sas_pairing_verification_required" -> {
                        val peerObj = obj.optJSONObject("peer_profile")
                        val sasObj = obj.optJSONObject("sas")
                        val deviceId = peerObj?.optString("device_id").orEmpty()
                        val peerName = peerObj?.optString("display_name").orEmpty().ifBlank { "Nearby Device" }
                        val emojisArr = sasObj?.optJSONArray("emojis") ?: JSONArray()
                        val emojis = mutableListOf<String>()
                        for (i in 0 until emojisArr.length()) {
                            val emoji = emojisArr.optString(i)
                            if (emoji.isNotBlank()) emojis.add(emoji)
                        }
                        if (deviceId.isNotBlank()) {
                            val prompt = SasPairingPromptUiModel(
                                deviceId = deviceId,
                                peerName = peerName,
                                sasDigits = sasObj?.optString("digits").orEmpty(),
                                sasEmojis = emojis
                            )
                            _uiState.update { state ->
                                if (state.sasPrompts.any { it.deviceId == deviceId }) {
                                    state
                                } else {
                                    state.copy(sasPrompts = state.sasPrompts + prompt)
                                }
                            }
                        }
                    }
                    "browser_upload_approval_requested" -> {
                        val reqObj = obj.optJSONObject("request") ?: obj
                        val reqId = reqObj.optString("request_id")
                        val clientLabel = reqObj.optString("visitor_label")
                            .ifBlank { reqObj.optString("client_label", "LAN Browser") }
                        val namesArr = reqObj.optJSONArray("file_names") ?: JSONArray()
                        val names = mutableListOf<String>()
                        for (i in 0 until namesArr.length()) names.add(namesArr.optString(i, "File"))
                        val approval = BrowserUploadApprovalUiModel(
                            requestId = reqId,
                            clientLabel = clientLabel,
                            fileNames = names,
                            totalBytes = reqObj.optLong("total_bytes", 0L)
                        )
                        _uiState.update { state ->
                            if (reqId.isBlank() || state.browserUploadApprovals.any { it.requestId == reqId }) {
                                state
                            } else {
                                state.copy(browserUploadApprovals = state.browserUploadApprovals + approval)
                            }
                        }
                    }
                    "browser_visitor_approval_requested" -> {
                        val reqObj = obj.optJSONObject("request") ?: obj
                        val reqId = reqObj.optString("request_id")
                        val visitorLabel = reqObj.optString("visitor_label", "LAN Browser")
                            .ifBlank { "LAN Browser" }
                        if (reqId.isNotBlank()) {
                            val approval = BrowserVisitorApprovalUiModel(
                                requestId = reqId,
                                visitorLabel = visitorLabel
                            )
                            _uiState.update { state ->
                                if (state.browserVisitorApprovals.any { it.requestId == reqId }) {
                                    state
                                } else {
                                    state.copy(browserVisitorApprovals = state.browserVisitorApprovals + approval)
                                }
                            }
                        }
                    }
                    "incoming_text_received" -> {
                        _uiState.update { state ->
                            state.copy(
                                incomingTextAlert = IncomingTextUiModel(
                                    senderName = obj.optString("sender_name", "Peer"),
                                    textContent = obj.optString("text_content", ""),
                                    savedPath = if (obj.isNull("saved_path")) null else obj.optString("saved_path")
                                )
                            )
                        }
                        syncIncomingFilesToPublicDownloads()
                        refreshFromRust("Received note from ${obj.optString("sender_name", "Peer")}")
                    }
                    "transfer_progress_updated" -> {
                        val progressObj = obj.optJSONObject("progress")
                        if (progressObj != null) {
                            val totalBytes = progressObj.optLong("total_bytes", 0L)
                            val doneBytes = if (progressObj.has("bytes_transferred")) {
                                progressObj.optLong("bytes_transferred", 0L)
                            } else {
                                progressObj.optLong("total_bytes_transferred", 0L)
                            }
                            val frac = if (totalBytes > 0L) {
                                (doneBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                            } else {
                                (progressObj.optDouble("percent_complete", 0.0).toFloat() / 100f).coerceIn(0f, 1f)
                            }
                            val bps = progressObj.optDouble("smoothed_bytes_per_sec", 0.0).toLong()
                            val mbps = (bps / (1024L * 1024L)).toInt().coerceAtLeast(0)
                            val doneFiles = progressObj.optInt("files_completed", 0)
                            val totalFiles = progressObj.optInt("total_files", 1).coerceAtLeast(1)
                            val etaSecs = if (progressObj.isNull("estimated_remaining_secs")) null
                            else progressObj.optLong("estimated_remaining_secs")
                            val etaText = etaSecs?.let { " • ~${it}s left" } ?: ""
                            val statusText = progressObj.optString("transport_status_text", "")
                                .takeIf { it.isNotBlank() }
                                ?: "File $doneFiles/$totalFiles$etaText"
                            _uiState.update { state ->
                                state.copy(
                                    isTransferringNow = true,
                                    activeTransferProgress = frac,
                                    activeTransferSpeedMbPerSec = mbps,
                                    activeTransferRemainingText = statusText
                                )
                            }
                        }
                        refreshFromRust()
                    }
                    "transfer_completed" -> {
                        val completedId = obj.optString("transfer_id")
                        if (completedId.isNotBlank() && completedId == activeOutgoingTransferId) {
                            activeOutgoingTransferId = null
                        }
                        _uiState.update { state ->
                            state.copy(
                                isTransferringNow = false,
                                activeTransferProgress = 1.0f,
                                activeTransferRemainingText = "Completed ✓"
                            )
                        }
                        syncIncomingFilesToPublicDownloads()
                        refreshFromRust("Transfer complete ✓")
                    }
                    "transfer_failed" -> {
                        val failedId = obj.optString("transfer_id")
                        if (failedId.isNotBlank() && failedId == activeOutgoingTransferId) {
                            activeOutgoingTransferId = null
                        }
                        val reason = obj.optString("user_message", "Transfer stopped")
                        _uiState.update { state ->
                            state.copy(
                                isTransferringNow = false,
                                activeTransferSpeedMbPerSec = 0,
                                activeTransferRemainingText = reason
                            )
                        }
                        refreshFromRust("Transfer stopped: $reason")
                    }
                    "diagnostic_report_ready" -> {
                        val rep = obj.optJSONObject("report")
                        if (rep != null) {
                            val findingsArr = rep.optJSONArray("findings") ?: JSONArray()
                            val parsedFindings = mutableListOf<DiagnosticFindingUiModel>()
                            for (i in 0 until findingsArr.length()) {
                                val fObj = findingsArr.getJSONObject(i)
                                parsedFindings.add(
                                    DiagnosticFindingUiModel(
                                        checkId = fObj.optString("check_id"),
                                        title = fObj.optString("title"),
                                        severity = fObj.optString("severity", "Healthy"),
                                        plainExplanation = fObj.optString("plain_explanation"),
                                        suggestedFix = if (fObj.isNull("suggested_fix")) null else fObj.optString("suggested_fix")
                                    )
                                )
                            }
                            _uiState.update { state ->
                                state.copy(
                                    isRunningDiagnostics = false,
                                    diagnosticOverallHealthy = rep.optBoolean("overall_healthy", true),
                                    diagnosticFindings = parsedFindings,
                                    diagnosticScrubbedLog = rep.optString("privacy_scrubbed_log")
                                )
                            }
                        }
                    }
                    else -> {
                        refreshFromRust()
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun showToast(message: String) {
        _uiState.update { it.copy(statusToast = message) }
    }

    fun refreshAllMediaAndStorage() {
        scope.launch {
            loadInstalledApps()
            syncIncomingFilesToPublicDownloads()
            refreshStorageAndLocalCollections()
        }
    }

    // =========================================================================
    // Scoped Storage Export (`OpenDocumentTree` SAF + `MediaStore.Downloads`)
    // =========================================================================
    fun setCustomDownloadTreeUri(uri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
            val friendlyName = docId.substringAfterLast(':', docId).ifBlank { "Custom Folder" }
            syncPrefs.edit()
                .putString(KEY_CUSTOM_TREE_URI, uri.toString())
                .putString(KEY_CUSTOM_TREE_LABEL, friendlyName)
                .apply()
            _uiState.update {
                it.copy(
                    customDownloadTreeUriString = uri.toString(),
                    downloadDir = friendlyName,
                    statusToast = "Save folder set to $friendlyName"
                )
            }
            scope.launch {
                syncIncomingFilesToPublicDownloads()
                refreshStorageAndLocalCollections()
            }
        } catch (_: Throwable) {
            showToast("Could not persist access to selected folder")
        }
    }

    fun resetDefaultDownloadFolder() {
        syncPrefs.edit()
            .remove(KEY_CUSTOM_TREE_URI)
            .remove(KEY_CUSTOM_TREE_LABEL)
            .apply()
        _uiState.update {
            it.copy(
                customDownloadTreeUriString = null,
                downloadDir = "Downloads/NexSend",
                statusToast = "Restored default Downloads/NexSend save location"
            )
        }
    }

    private suspend fun syncIncomingFilesToPublicDownloads() {
        var newlySynced = false
        exportMutex.withLock {
            try {
                if (!rustIncomingDir.exists()) return
                val allFiles = mutableListOf<Pair<String, File>>()
                collectIncomingFilesRecursive(rustIncomingDir, "", allFiles)

                for ((relPath, srcFile) in allFiles) {
                    if (!srcFile.exists()) continue
                    val sig = "${srcFile.length()}:${srcFile.lastModified()}"
                    val prefKey = "$SYNC_PREF_PREFIX$relPath"
                    val existingUri = syncPrefs.getString("$EXPORTED_URI_PREFIX$relPath", null)
                    if (syncPrefs.getString(prefKey, null) == sig && !existingUri.isNullOrBlank()) {
                        // Already exported earlier: delete any leftover internal duplicate outside fallback mode.
                        if (existingUri != srcFile.absolutePath) {
                            runCatching {
                                if (srcFile.delete()) {
                                    pruneEmptyIncomingParents(srcFile.parentFile)
                                }
                            }
                        }
                        continue
                    }
                    val fileSize = srcFile.length()
                    val fileName = srcFile.name
                    val exported = exportFileToConfiguredDownloads(srcFile, relPath)
                    if (exported != null) {
                        syncPrefs.edit()
                            .putString(prefKey, sig)
                            .putString("$EXPORTED_URI_PREFIX$relPath", exported)
                            .apply()
                        recordExportedReceivedEntry(relPath, fileName, fileSize, exported)
                        // Remove the internal copy once safely written to MediaStore / SAF / public Downloads.
                        if (exported != srcFile.absolutePath) {
                            runCatching {
                                if (srcFile.delete()) {
                                    pruneEmptyIncomingParents(srcFile.parentFile)
                                }
                            }
                        }
                        newlySynced = true
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (newlySynced) {
            refreshStorageAndLocalCollections()
        }
    }

    private fun pruneEmptyIncomingParents(startDir: File?) {
        val rootCanon = runCatching { rustIncomingDir.canonicalFile }.getOrNull() ?: return
        var cursor = startDir
        while (cursor != null) {
            val curCanon = runCatching { cursor.canonicalFile }.getOrNull() ?: break
            if (curCanon == rootCanon) break
            val children = cursor.listFiles()
            if (children != null && children.isEmpty()) {
                val parent = cursor.parentFile
                if (!cursor.delete()) break
                cursor = parent
            } else {
                break
            }
        }
    }

    private fun recordExportedReceivedEntry(
        relPath: String,
        name: String,
        sizeBytes: Long,
        exportedUriOrPath: String
    ) {
        try {
            val arr = if (exportedIndexFile.exists()) {
                runCatching { JSONArray(exportedIndexFile.readText()) }.getOrElse { JSONArray() }
            } else {
                JSONArray()
            }
            val next = JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("exportedUriOrPath") != exportedUriOrPath) {
                    next.put(obj)
                }
            }
            next.put(
                JSONObject().apply {
                    put("relPath", relPath)
                    put("name", name)
                    put("sizeBytes", sizeBytes.coerceAtLeast(0L))
                    put("exportedUriOrPath", exportedUriOrPath)
                    put("timestampMs", System.currentTimeMillis())
                }
            )
            val tmp = File(exportedIndexFile.parentFile, "exported_received_index.json.tmp")
            tmp.writeText(next.toString())
            if (!tmp.renameTo(exportedIndexFile)) {
                exportedIndexFile.writeText(next.toString())
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private fun isExportedTargetAccessible(uriOrPath: String): Boolean {
        if (uriOrPath.isBlank()) return false
        return if (uriOrPath.startsWith("content://")) {
            runCatching {
                context.contentResolver.query(
                    Uri.parse(uriOrPath),
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { it.moveToFirst() } ?: false
            }.getOrDefault(false)
        } else {
            File(uriOrPath).exists()
        }
    }

    private fun collectIncomingFilesRecursive(
        dir: File,
        relPrefix: String,
        out: MutableList<Pair<String, File>>
    ) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (isSymlinkCompat(child)) continue
            val rel = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
            if (child.isDirectory) {
                collectIncomingFilesRecursive(child, rel, out)
            } else if (child.isFile) {
                val lower = child.name.lowercase(Locale.US)
                if (lower.endsWith(".nexsend.part") ||
                    lower.endsWith(".part") ||
                    lower.endsWith(".resume.json") ||
                    lower.endsWith(".tmp")
                ) {
                    continue
                }
                out.add(rel to child)
            }
        }
    }

    private fun isSymlinkCompat(file: File): Boolean =
        runCatching {
            val canonical = file.canonicalPath
            val abs = file.absolutePath
            canonical != abs && file.parentFile?.let { File(it.canonicalFile, file.name).canonicalPath != canonical } == true
        }.getOrDefault(false)

    private fun exportFileToConfiguredDownloads(srcFile: File, relPath: String): String? {
        val cleanRel = relPath.replace('\\', '/').trimStart('/')
        val slashIdx = cleanRel.lastIndexOf('/')
        val subDir = if (slashIdx > 0) cleanRel.substring(0, slashIdx) else ""
        val fileName = if (slashIdx >= 0) cleanRel.substring(slashIdx + 1) else cleanRel
        if (fileName.isBlank()) return null

        val mime = guessMimeType(fileName)

        // 1. Custom SAF folder chosen via OpenDocumentTree
        val customTreeStr = syncPrefs.getString(KEY_CUSTOM_TREE_URI, null)
        if (!customTreeStr.isNullOrBlank()) {
            val safUri = runCatching {
                writeToSafTree(Uri.parse(customTreeStr), subDir, fileName, mime) { os ->
                    FileInputStream(srcFile).use { it.copyTo(os) }
                }
            }.getOrNull()
            if (safUri != null) return safUri.toString()
        }

        // 2. Android 10+ MediaStore.Downloads (Scoped Storage compliant)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return writeToMediaStoreDownloads(subDir, fileName, mime) { os ->
                FileInputStream(srcFile).use { it.copyTo(os) }
            }?.toString()
        }

        // 3. Android 8–9 legacy public Downloads with conflict-safe unique naming (never overwrite)
        val baseDir = legacyPublicDownloadsDir ?: rustIncomingDir
        val targetDir = if (subDir.isEmpty()) baseDir else File(baseDir, subDir).apply { mkdirs() }
        val destFile = resolveUniqueFile(targetDir, fileName)
        FileInputStream(srcFile).use { input ->
            FileOutputStream(destFile).use { output -> input.copyTo(output) }
        }
        MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mime), null)
        return destFile.absolutePath
    }

    private fun writeToMediaStoreDownloads(
        subDir: String,
        fileName: String,
        mime: String,
        writer: (java.io.OutputStream) -> Unit
    ): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val relPath = buildString {
            append(Environment.DIRECTORY_DOWNLOADS)
            append("/NexSend")
            if (subDir.isNotBlank()) {
                append('/')
                append(subDir)
            }
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(itemUri, "w")?.use { os ->
                writer(os)
            } ?: throw IllegalStateException("Cannot open MediaStore output stream")
            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(itemUri, doneValues, null, null)
            itemUri
        } catch (_: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            null
        }
    }

    private fun writeToSafTree(
        treeUri: Uri,
        subDir: String,
        fileName: String,
        mime: String,
        writer: (java.io.OutputStream) -> Unit
    ): Uri? {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var currentDirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)

        if (subDir.isNotBlank()) {
            for (segment in subDir.split('/').filter { it.isNotBlank() && it != "." && it != ".." }) {
                val existing = findSafChildByName(treeUri, currentDirUri, segment)
                currentDirUri = if (existing != null) {
                    existing
                } else {
                    DocumentsContract.createDocument(
                        resolver,
                        currentDirUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        segment
                    ) ?: return null
                }
            }
        }

        val uniqueName = resolveUniqueSafDisplayName(treeUri, currentDirUri, fileName)
        val docUri = DocumentsContract.createDocument(resolver, currentDirUri, mime, uniqueName)
            ?: return null
        return try {
            resolver.openOutputStream(docUri, "w")?.use { os ->
                writer(os)
            } ?: throw IllegalStateException("Cannot open SAF output stream")
            docUri
        } catch (_: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, docUri) }
            null
        }
    }

    private fun findSafChildByName(treeUri: Uri, parentDocUri: Uri, targetName: String): Uri? {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )
        context.contentResolver.query(childrenUri, proj, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                if (name == targetName && idIdx >= 0) {
                    val childId = cursor.getString(idIdx)
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                }
            }
        }
        return null
    }

    private fun resolveUniqueSafDisplayName(treeUri: Uri, parentDocUri: Uri, desiredName: String): String {
        val existing = mutableSetOf<String>()
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        runCatching {
            context.contentResolver.query(childrenUri, proj, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) cursor.getString(nameIdx)?.let { existing.add(it) }
                }
            }
        }
        if (!existing.contains(desiredName)) return desiredName
        val dot = desiredName.lastIndexOf('.')
        val stem = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        for (i in 1..9999) {
            val cand = "${stem}_$i$ext"
            if (!existing.contains(cand)) return cand
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    private fun guessMimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    // =========================================================================
    // Staged Path Mapping & Rust Core Commands
    // =========================================================================
    private fun loadPersistedStagedPaths() {
        try {
            if (!stagedPathsMapFile.exists()) return
            val obj = JSONObject(stagedPathsMapFile.readText())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val fid = keys.next()
                val p = obj.optString(fid)
                if (p.isNotBlank() && File(p).exists()) {
                    localStagedPaths[fid] = p
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun persistStagedPaths() {
        try {
            val obj = JSONObject()
            for ((k, v) in localStagedPaths) {
                if (File(v).exists()) obj.put(k, v)
            }
            stagedPathsMapFile.writeText(obj.toString())
        } catch (_: Throwable) {
        }
    }

    private fun nextUniqueId(prefix: String): String {
        val seq = stagedIdCounter.incrementAndGet()
        val rand = UUID.randomUUID().toString().substring(0, 8)
        return "$prefix-$seq-$rand"
    }

    private fun stageAndShareLocalFile(
        fileId: String,
        name: String,
        localFile: File,
        mimeType: String,
        kind: String
    ) {
        localStagedPaths[fileId] = localFile.absolutePath
        progressByFileId[fileId] = 1.0f
        persistStagedPaths()

        withNativeHandle { h ->
            val sizeBytes = localFile.length().coerceAtLeast(1L)
            val itemJson = JSONObject().apply {
                put("file_id", fileId)
                put("relative_path", name)
                put("size_bytes", sizeBytes)
                put("mime_type", mimeType)
                put("content_kind", kind)
                put("total_chunks", ((sizeBytes + 262143L) / 262144L).coerceAtLeast(1L))
                put("full_file_blake3_hex", "0".repeat(64))
                put("thumbnail_base64", JSONObject.NULL)
                put("is_executable_warning", name.endsWith(".apk", ignoreCase = true) || name.endsWith(".apks", ignoreCase = true))
            }
            val stageCmd = JSONObject().apply {
                put("command", "stage_send_item")
                put("item", itemJson)
            }
            NexSendNative.nativeDispatchCommandJson(h, stageCmd.toString())

            val webItemJson = JSONObject().apply {
                put("item_id", fileId)
                put("display_name", name)
                put("local_path", localFile.absolutePath)
                put("size_bytes", sizeBytes)
                put("mime_type", mimeType)
                put("is_folder", false)
            }
            val webCmd = JSONObject().apply {
                put("command", "add_browser_shared_item")
                put("item", webItemJson)
            }
            NexSendNative.nativeDispatchCommandJson(h, webCmd.toString())
        }
    }

    fun dispatchCommand(commandJson: String, toastMessage: String? = null) {
        scope.launch {
            dispatchCommandSuspend(commandJson, toastMessage)
        }
    }

    suspend fun dispatchCommandSuspend(commandJson: String, toastMessage: String? = null): String? {
        return dispatchCommandWithResult(commandJson, toastMessage).first
    }

    private suspend fun dispatchCommandWithResult(
        commandJson: String,
        toastMessage: String? = null
    ): Pair<String?, String?> {
        return withContext(Dispatchers.IO) {
            val raw = withNativeHandle { h ->
                NexSendNative.nativeDispatchCommandJson(h, commandJson)
            }
            val parsedError = raw?.let { response ->
                runCatching {
                    val trimmed = response.trim()
                    if (trimmed.startsWith("{")) {
                        val obj = JSONObject(trimmed)
                        obj.optString("error").takeIf { it.isNotBlank() }
                    } else null
                }.getOrNull()
            }
            refreshFromRust(parsedError ?: toastMessage)
            if (parsedError == null) raw to null else null to parsedError
        }
    }

    fun updatePowerLockStatus(locksHeld: Boolean, networkSummary: String? = null) {
        _uiState.update { state ->
            state.copy(
                powerLocksActive = locksHeld,
                activeNetworkSummary = networkSummary ?: state.activeNetworkSummary
            )
        }
    }

    fun notifyOsNetworkChanged(networkSummary: String? = null) {
        if (networkSummary != null) {
            _uiState.update { it.copy(activeNetworkSummary = networkSummary) }
        }
        scope.launch(Dispatchers.IO) {
            val ifaces = detectLocalInterfaceDescriptorsJson()
            val cmd = JSONObject().apply {
                put("command", "notify_network_changed")
                put("interfaces", ifaces)
            }
            withNativeHandle { h ->
                NexSendNative.nativeDispatchCommandJson(h, cmd.toString())
            }
            val currentIps = detectLocalIpv4Addresses()
            val firstIp = currentIps.firstOrNull() ?: primaryIp
            val subnetPrefix = firstIp.substringBeforeLast('.', "192.168.1")
            withNativeHandle { h ->
                NexSendNative.nativeScanNetwork(h, subnetPrefix)
            }
            refreshFromRust()
        }
    }

    private fun detectLocalInterfaceDescriptorsJson(): JSONArray {
        val arr = JSONArray()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return arr
            for (nif in interfaces) {
                val name = nif.name ?: ""
                val lower = name.lowercase(Locale.US)
                val isVpn = lower.startsWith("tun") ||
                    lower.startsWith("tap") ||
                    lower.startsWith("wg") ||
                    lower.startsWith("utun") ||
                    lower.startsWith("tailscale") ||
                    lower.startsWith("zerotier") ||
                    lower.startsWith("ppp") ||
                    lower.startsWith("rmnet") ||
                    lower.startsWith("dummy") ||
                    lower.startsWith("veth") ||
                    lower.startsWith("docker") ||
                    lower.startsWith("br-")
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        arr.put(
                            JSONObject().apply {
                                put("name", name)
                                put("ip_address", ip)
                                put("is_loopback", nif.isLoopback || addr.isLoopbackAddress)
                                put("is_up", nif.isUp)
                                put("is_vpn_or_tunnel", isVpn)
                            }
                        )
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return arr
    }

    fun scanNetwork() {
        scope.launch {
            _uiState.update { it.copy(isScanning = true) }
            val currentIps = detectLocalIpv4Addresses()
            val firstIp = currentIps.firstOrNull() ?: primaryIp
            val subnetPrefix = firstIp.substringBeforeLast('.', "192.168.1")
            withNativeHandle { h ->
                NexSendNative.nativeScanNetwork(h, subnetPrefix)
            }
            delay(500)
            refreshFromRust("Scanned $subnetPrefix.1–254 on UDP ${_uiState.value.discoveryPort}")
            _uiState.update { it.copy(isScanning = false, localIps = currentIps) }
        }
    }

    fun stageContentUris(uris: List<Uri>, kindLabel: String) {
        if (uris.isEmpty()) return
        scope.launch {
            _uiState.update { it.copy(isStagingFiles = true, stagingFileCount = uris.size) }
            try {
                var addedCount = 0
                for (uri in uris) {
                    val (displayName, _) = resolveUriMetadata(uri)
                    val safeName = sanitizeSingleName(displayName)
                    val destFile = resolveUniqueFile(stageDir, safeName)
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(destFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                        if (destFile.exists()) {
                            val fileId = nextUniqueId("item")
                            stageAndShareLocalFile(
                                fileId = fileId,
                                name = safeName,
                                localFile = destFile,
                                mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream",
                                kind = kindLabel
                            )
                            addedCount++
                        }
                    } catch (_: Throwable) {
                        runCatching { destFile.delete() }
                    }
                }
                refreshStorageAndLocalCollections()
                val targetPeer = _uiState.value.pendingTargetPeer
                if (targetPeer != null && addedCount > 0) {
                    refreshFromRust("Sending $addedCount file(s) to ${targetPeer.displayName}...")
                    sendStagedToPeer(targetPeer)
                } else {
                    refreshFromRust("Ready to send $addedCount file(s) via LAN or Web Link")
                }
            } finally {
                _uiState.update { it.copy(isStagingFiles = false, stagingFileCount = 0) }
            }
        }
    }

    fun stageFolderTreeUri(treeUri: Uri) {
        scope.launch {
            _uiState.update { it.copy(isStagingFiles = true, stagingFileCount = 0) }
            try {
                var addedCount = 0
                val rootFolderName: String = withContext(Dispatchers.IO) {
                    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                    val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
                    val rawRootName = context.contentResolver.query(
                        rootDocUri,
                        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    } ?: rootDocId.substringAfterLast('/', "SharedFolder")
                    val folderName = sanitizeSingleName(rawRootName)
                    val folderRunRoot = File(File(stageDir, "folder_${nextUniqueId("dir")}"), folderName)
                    folderRunRoot.mkdirs()

                    val visitedDirs = HashSet<String>()
                    val stack = ArrayDeque<Pair<String, String>>()
                    stack.addLast(rootDocId to folderName)

                    val projection = arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                    )

                    while (stack.isNotEmpty()) {
                        val (dirDocId, relPrefix) = stack.removeLast()
                        if (!visitedDirs.add(dirDocId)) continue
                        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
                        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                            while (cursor.moveToNext()) {
                                val childDocId = if (idCol >= 0) cursor.getString(idCol) else continue
                                val rawName = if (nameCol >= 0) cursor.getString(nameCol) else null
                                val childName = sanitizeSingleName(rawName ?: "item")
                                val childMime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                                val childRel = "$relPrefix/$childName"

                                if (childMime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                    stack.addLast(childDocId to childRel)
                                } else {
                                    val subRel = childRel.removePrefix("$folderName/")
                                    val subParent = subRel.substringBeforeLast('/', "")
                                    val targetDir = if (subParent.isNotEmpty()) {
                                        File(folderRunRoot, subParent).apply { mkdirs() }
                                    } else {
                                        folderRunRoot
                                    }
                                    val destFile = resolveUniqueFile(targetDir, childName)
                                    val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                                    try {
                                        context.contentResolver.openInputStream(childUri)?.use { input ->
                                            FileOutputStream(destFile).use { output ->
                                                input.copyTo(output)
                                            }
                                        }
                                        if (destFile.exists()) {
                                            val fileId = nextUniqueId("fld")
                                            val resolvedMime = childMime?.takeIf { it.isNotBlank() }
                                                ?: context.contentResolver.getType(childUri)
                                                ?: guessMimeType(childName)
                                            val finalRel = if (destFile.name == childName) {
                                                childRel
                                            } else if (subParent.isNotEmpty()) {
                                                "$folderName/$subParent/${destFile.name}"
                                            } else {
                                                "$folderName/${destFile.name}"
                                            }
                                            stageAndShareLocalFile(
                                                fileId = fileId,
                                                name = finalRel,
                                                localFile = destFile,
                                                mimeType = resolvedMime,
                                                kind = "File"
                                            )
                                            addedCount++
                                            _uiState.update { it.copy(stagingFileCount = addedCount) }
                                        }
                                    } catch (_: Throwable) {
                                        runCatching { destFile.delete() }
                                    }
                                }
                            }
                        }
                    }
                    folderName
                }

                refreshStorageAndLocalCollections()
                if (addedCount == 0) {
                    showToast("No files found inside folder $rootFolderName")
                    return@launch
                }
                val targetPeer = _uiState.value.pendingTargetPeer
                if (targetPeer != null) {
                    refreshFromRust("Sending $addedCount file(s) from $rootFolderName to ${targetPeer.displayName}...")
                    sendStagedToPeer(targetPeer)
                } else {
                    refreshFromRust("Staged $addedCount file(s) from folder $rootFolderName")
                }
            } catch (t: Throwable) {
                showToast("Could not stage folder: ${t.message ?: "Access denied"}")
            } finally {
                _uiState.update { it.copy(isStagingFiles = false, stagingFileCount = 0) }
            }
        }
    }

    fun stageRecentItem(recent: RecentFileUiModel) {
        scope.launch {
            try {
                if (recent.contentUriString.isNotBlank()) {
                    val uri = Uri.parse(recent.contentUriString)
                    val kind = if (recent.category == "Photos" || recent.category == "Videos") {
                        "PhotoOrVideo"
                    } else {
                        "File"
                    }
                    stageContentUris(listOf(uri), kind)
                    return@launch
                }
                val src = File(recent.localPath)
                if (src.exists()) {
                    val fid = nextUniqueId("rec")
                    stageAndShareLocalFile(
                        fileId = fid,
                        name = src.name,
                        localFile = src,
                        mimeType = guessMimeType(src.name),
                        kind = "File"
                    )
                    refreshFromRust("Staged ${src.name} (${formatShortSize(src.length())})")
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun stageTextSnippet(text: String) {
        if (text.isBlank()) return
        scope.launch {
            val name = "Note_${System.currentTimeMillis() % 10000}.txt"
            val destFile = resolveUniqueFile(stageDir, name)
            destFile.writeText(text)
            val fileId = nextUniqueId("txt")
            stageAndShareLocalFile(
                fileId = fileId,
                name = destFile.name,
                localFile = destFile,
                mimeType = "text/plain",
                kind = "TextOrLink"
            )
            refreshStorageAndLocalCollections()
            refreshFromRust("Staged ${destFile.name} & hosted on Web Share")
        }
    }

    fun stageInstalledApp(app: InstalledAppUiModel) {
        scope.launch {
            try {
                val srcApk = File(app.apkPath)
                if (!srcApk.exists() || !srcApk.canRead()) {
                    showToast("Unable to access APK for ${app.appName}")
                    return@launch
                }
                val baseSafeName = app.appName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val readableSplits = app.splitApkPaths
                    .map { File(it) }
                    .filter { it.exists() && it.canRead() }
                val fileId = "apk-${app.packageName}"

                if (readableSplits.isEmpty()) {
                    val safeName = "$baseSafeName.apk"
                    stageAndShareLocalFile(
                        fileId = fileId,
                        name = safeName,
                        localFile = srcApk,
                        mimeType = "application/vnd.android.package-archive",
                        kind = "File"
                    )
                    refreshFromRust("Staged ${app.appName} (${formatShortSize(srcApk.length())})")
                } else {
                    val bundleName = "$baseSafeName.apks"
                    val bundleFile = resolveUniqueFile(stageDir, bundleName)
                    val seenEntries = HashSet<String>()
                    withContext(Dispatchers.IO) {
                        ZipOutputStream(BufferedOutputStream(FileOutputStream(bundleFile))).use { zos ->
                            fun writeApkEntry(entryName: String, apkFile: File) {
                                var uniqueName = entryName
                                var idx = 1
                                while (!seenEntries.add(uniqueName.lowercase(Locale.US))) {
                                    val stem = entryName.substringBeforeLast('.', entryName)
                                    uniqueName = "${stem}_$idx.apk"
                                    idx++
                                }
                                zos.putNextEntry(ZipEntry(uniqueName))
                                BufferedInputStream(FileInputStream(apkFile)).use { input ->
                                    input.copyTo(zos)
                                }
                                zos.closeEntry()
                            }

                            writeApkEntry("base.apk", srcApk)
                            readableSplits.forEachIndexed { idx, splitFile ->
                                val rawName = sanitizeSingleName(splitFile.name)
                                val entryName = if (rawName.endsWith(".apk", ignoreCase = true)) {
                                    rawName
                                } else {
                                    "split_$idx.apk"
                                }
                                writeApkEntry(entryName, splitFile)
                            }
                        }
                    }
                    stageAndShareLocalFile(
                        fileId = fileId,
                        name = bundleName,
                        localFile = bundleFile,
                        mimeType = "application/octet-stream",
                        kind = "File"
                    )
                    refreshFromRust(
                        "Staged split APK bundle ${app.appName} (${readableSplits.size + 1} APKs, ${formatShortSize(bundleFile.length())})"
                    )
                }
            } catch (t: Throwable) {
                showToast("Could not stage ${app.appName}: ${t.message ?: "Access denied"}")
            }
        }
    }

    fun togglePauseAllTransfers() {
        val nextPaused = !_uiState.value.isAllPaused
        val cmd = if (nextPaused) {
            """{"command":"pause_all_transfers"}"""
        } else {
            """{"command":"resume_all_transfers"}"""
        }
        if (nextPaused) {
            _uiState.value.stagedItems.forEach { pausedFileIds.add(it.fileId) }
        } else {
            pausedFileIds.clear()
        }
        _uiState.update { it.copy(isAllPaused = nextPaused) }
        dispatchCommand(cmd, if (nextPaused) "Paused all active transfers" else "Resumed all transfers")
    }

    fun cancelAllActiveTransfers() {
        activeTransferJob?.cancel()
        activeTransferJob = null
        val activeIds = buildSet {
            _uiState.value.activeTransfers.forEach { add(it.transferId) }
            activeOutgoingTransferId?.let { add(it) }
        }
        activeOutgoingTransferId = null
        for (tid in activeIds) {
            controlTransfer(tid, cancelReason = "Cancelled from notification")
        }
        _uiState.update {
            it.copy(
                isTransferringNow = false,
                isAllPaused = false,
                activeTransferSpeedMbPerSec = 0,
                activeTransferRemainingText = "Transfer cancelled"
            )
        }
    }

    fun togglePauseSingleFile(fileId: String) {
        if (pausedFileIds.contains(fileId)) {
            pausedFileIds.remove(fileId)
            refreshFromRust("Resumed file")
        } else {
            pausedFileIds.add(fileId)
            refreshFromRust("Paused file")
        }
    }

    fun removeOrTrashQueueItem(item: StagedFileUiModel) {
        scope.launch {
            try {
                val srcPath = localStagedPaths[item.fileId] ?: item.localPath
                val src = File(srcPath)
                if (src.exists() && src.isFile && src.parentFile?.canonicalPath == stageDir.canonicalPath) {
                    src.delete()
                }
            } catch (_: Throwable) {
            }
            localStagedPaths.remove(item.fileId)
            pausedFileIds.remove(item.fileId)
            progressByFileId.remove(item.fileId)
            persistStagedPaths()
            val cmd = JSONObject().apply {
                put("command", "remove_staged_item")
                put("file_id", item.fileId)
            }
            withNativeHandle { h ->
                NexSendNative.nativeDispatchCommandJson(h, cmd.toString())
            }
            refreshStorageAndLocalCollections()
            refreshFromRust("Removed ${item.name} from Send Queue")
        }
    }

    // =========================================================================
    // Portable Safe Vault backed by Rust nexsend-core (NXVLT2 ChaCha20-Poly1305)
    // =========================================================================
    private fun ByteArray.toHexLower(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun deriveNativeVaultKeyHex(pin: String, saltHex: String, iterations: Int = VAULT_PBKDF2_ROUNDS): String? {
        if (!NexSendNative.isLoaded) return null
        val resp = NexSendNative.nativeVaultDeriveKeyHex(pin, saltHex, iterations)
        return runCatching {
            JSONObject(resp).optString("key_hex").takeIf { it.length == 64 }
        }.getOrNull()
    }

    private fun deriveVaultKeyBytesOrNative(pin: String, salt: ByteArray, iterations: Int = VAULT_PBKDF2_ROUNDS): String {
        deriveNativeVaultKeyHex(pin, salt.toHexLower(), iterations)?.let { return it }
        val derived = derivePbkdf2Key(pin, salt, iterations)
        return try {
            derived.toHexLower()
        } finally {
            Arrays.fill(derived, 0.toByte())
        }
    }

    private fun derivePbkdf2Key(
        pin: String,
        salt: ByteArray,
        iterations: Int = VAULT_PBKDF2_ROUNDS
    ): ByteArray {
        val chars = pin.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            Arrays.fill(chars, '\u0000')
            spec.clearPassword()
        }
    }

    private fun deriveLegacyAes256Key(pin: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256")
        val raw = "NexSend-Vault-Salt-$pin".toByteArray(Charsets.UTF_8)
        val keyBytes = digest.digest(raw)
        return try {
            SecretKeySpec(keyBytes, "AES")
        } finally {
            Arrays.fill(raw, 0.toByte())
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    fun setupOrUnlockSafeVaultAsync(pin: String, onResult: (Boolean) -> Unit = {}) {
        scope.launch {
            val ok = setupOrUnlockSafeVaultSuspend(pin)
            withContext(Dispatchers.Main) {
                onResult(ok)
            }
        }
    }

    suspend fun setupOrUnlockSafeVaultSuspend(pin: String): Boolean =
        withContext(Dispatchers.Default) {
            setupOrUnlockSafeVault(pin)
        }

    fun setupOrUnlockSafeVault(pin: String): Boolean {
        val now = System.currentTimeMillis()
        if (now < vaultLockedUntilMs) {
            val waitSec = ((vaultLockedUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
            showToast("Too many attempts — try again in ${waitSec}s")
            return false
        }
        val trimmed = pin.trim()
        if (trimmed.length < 4) {
            showToast("Enter a PIN with at least 4 characters")
            return false
        }
        if (!NexSendNative.isLoaded) {
            showToast("Native security core unavailable")
            return false
        }

        val storedSaltHex = vaultPrefs.getString("vault_salt_hex", null)
        val storedVerifier = vaultPrefs.getString("vault_verifier", null)
        val legacyHashB64 = vaultPrefs.getString("vault_pin_hash", null)
        val legacySaltB64 = vaultPrefs.getString("vault_salt", null)
        val storedRounds = vaultPrefs.getInt("vault_kdf_rounds", VAULT_PBKDF2_ROUNDS)

        if (storedSaltHex != null && storedVerifier != null) {
            val keyHex = deriveNativeVaultKeyHex(trimmed, storedSaltHex, storedRounds) ?: run {
                showToast("Failed to derive Safe Vault key")
                return false
            }
            val candidateVerifier = NexSendNative.nativeVaultComputeVerifier(keyHex)
            val matched = candidateVerifier.isNotBlank() && MessageDigest.isEqual(
                storedVerifier.toByteArray(Charsets.UTF_8),
                candidateVerifier.toByteArray(Charsets.UTF_8)
            )
            return handleVaultMatchResult(matched, trimmed, keyHex, "Safe Vault unlocked ✓")
        }

        if (legacyHashB64 != null && legacySaltB64 != null) {
            val legacySalt = android.util.Base64.decode(legacySaltB64, android.util.Base64.NO_WRAP)
            val expected = android.util.Base64.decode(legacyHashB64, android.util.Base64.NO_WRAP)
            val legacyRounds = vaultPrefs.getInt("vault_kdf_rounds", 50_000)
            val candidate = derivePbkdf2Key("VERIFIER-$trimmed", legacySalt, legacyRounds)
            val matched = try {
                MessageDigest.isEqual(expected, candidate)
            } finally {
                Arrays.fill(candidate, 0.toByte())
            }
            if (!matched) {
                return handleVaultMatchResult(false, trimmed, null, "")
            }
            val newSalt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val newSaltHex = newSalt.toHexLower()
            val keyHex = deriveNativeVaultKeyHex(trimmed, newSaltHex, VAULT_PBKDF2_ROUNDS) ?: return false
            val verifier = NexSendNative.nativeVaultComputeVerifier(keyHex)
            if (verifier.isBlank()) return false
            vaultPrefs.edit()
                .putString("vault_salt_hex", newSaltHex)
                .putString("vault_verifier", verifier)
                .putInt("vault_kdf_rounds", VAULT_PBKDF2_ROUNDS)
                .apply()
            return handleVaultMatchResult(true, trimmed, keyHex, "Safe Vault unlocked ✓")
        }

        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltHex = salt.toHexLower()
        val keyHex = deriveNativeVaultKeyHex(trimmed, saltHex, VAULT_PBKDF2_ROUNDS) ?: run {
            showToast("Failed to initialize Safe Vault key")
            return false
        }
        val verifier = NexSendNative.nativeVaultComputeVerifier(keyHex)
        if (verifier.isBlank()) {
            showToast("Failed to compute Safe Vault verifier")
            return false
        }
        vaultPrefs.edit()
            .putString("vault_salt_hex", saltHex)
            .putString("vault_verifier", verifier)
            .putInt("vault_kdf_rounds", VAULT_PBKDF2_ROUNDS)
            .apply()
        return handleVaultMatchResult(true, trimmed, keyHex, "Safe Vault PIN initialized ✓")
    }

    private fun handleVaultMatchResult(
        matched: Boolean,
        pin: String,
        keyHex: String?,
        successToast: String
    ): Boolean {
        return if (matched && !keyHex.isNullOrBlank()) {
            failedVaultAttempts.set(0L)
            vaultLockedUntilMs = 0L
            activeVaultKeyHex = keyHex
            activeVaultPin = pin
            _uiState.update {
                it.copy(
                    vaultPinInitialized = true,
                    vaultUnlocked = true,
                    statusToast = successToast
                )
            }
            true
        } else {
            val tries = failedVaultAttempts.incrementAndGet()
            if (tries >= 3L) {
                val cooldownMs = when {
                    tries >= 6L -> 30_000L
                    tries >= 4L -> 15_000L
                    else -> 5_000L
                }
                vaultLockedUntilMs = System.currentTimeMillis() + cooldownMs
            }
            showToast("Incorrect Safe Vault PIN")
            false
        }
    }

    fun lockSafeVaultSession() {
        activeVaultKeyHex = null
        activeVaultPin = null
        _uiState.update { it.copy(vaultUnlocked = false) }
    }

    private fun deleteUriBestEffort(uriString: String): Boolean {
        if (uriString.isBlank()) return false
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return try {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun removeReceivedFileIndexAndLocal(entry: RecentFileUiModel): Boolean {
        var allCleared = true
        if (entry.localPath.isNotBlank()) {
            val local = File(entry.localPath)
            if (local.exists()) {
                val deleted = runCatching { local.delete() }.getOrDefault(false)
                if (deleted) pruneEmptyIncomingParents(local.parentFile) else allCleared = false
            }
        }
        if (entry.contentUriString.isNotBlank()) {
            val deletedUri = deleteUriBestEffort(entry.contentUriString)
            if (!deletedUri) allCleared = false
        }
        try {
            if (exportedIndexFile.exists()) {
                val arr = runCatching { JSONArray(exportedIndexFile.readText()) }.getOrNull()
                if (arr != null) {
                    val kept = JSONArray()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val target = obj.optString("exportedUriOrPath")
                        val matches = (entry.contentUriString.isNotBlank() && target == entry.contentUriString) ||
                            (entry.localPath.isNotBlank() && target == entry.localPath)
                        if (!matches) kept.put(obj)
                    }
                    exportedIndexFile.writeText(kept.toString())
                }
            }
            val edit = syncPrefs.edit()
            for ((k, v) in syncPrefs.all) {
                if (k.startsWith(EXPORTED_URI_PREFIX) && v is String) {
                    if ((entry.contentUriString.isNotBlank() && v == entry.contentUriString) ||
                        (entry.localPath.isNotBlank() && v == entry.localPath)
                    ) {
                        edit.remove(k)
                    }
                }
            }
            edit.apply()
        } catch (_: Throwable) {
        }
        return allCleared
    }

    private fun resolveActiveVaultKeyHex(pin: String?): String? {
        activeVaultKeyHex?.takeIf { it.length == 64 }?.let { return it }
        val trimmed = pin?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val saltHex = vaultPrefs.getString("vault_salt_hex", null) ?: return null
        val rounds = vaultPrefs.getInt("vault_kdf_rounds", VAULT_PBKDF2_ROUNDS)
        return deriveNativeVaultKeyHex(trimmed, saltHex, rounds)
    }

    fun lockContentUrisIntoSafeVault(uris: List<Uri>, pin: String? = null) {
        val keyHex = resolveActiveVaultKeyHex(pin)
        if (keyHex == null) {
            showToast("Unlock or initialize Safe Vault PIN first")
            return
        }
        scope.launch {
            var lockedCount = 0
            var keptSourceCount = 0
            for (uri in uris) {
                val (displayName, _) = resolveUriMetadata(uri)
                val safeName = sanitizeSingleName(displayName)
                val tempFile = File(stageDir, "tmp_vault_${UUID.randomUUID()}_$safeName")
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                    }
                    if (tempFile.exists()) {
                        encryptFileToVault(safeName, tempFile, keyHex)
                        lockedCount++
                        if (!deleteUriBestEffort(uri.toString())) {
                            keptSourceCount++
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    runCatching { tempFile.delete() }
                }
            }
            refreshStorageAndLocalCollections()
            val msg = if (keptSourceCount > 0) {
                "Encrypted $lockedCount file(s) into Safe Vault ($keptSourceCount read-only source URI(s) kept by provider)"
            } else {
                "Encrypted and moved $lockedCount file(s) into Safe Vault"
            }
            refreshFromRust(msg)
        }
    }

    fun lockStagedFileIntoSafeVault(item: StagedFileUiModel, pin: String? = null) {
        val keyHex = resolveActiveVaultKeyHex(pin)
        if (keyHex == null) {
            showToast("Unlock or initialize Safe Vault PIN first")
            return
        }
        scope.launch {
            try {
                val resolvedPath = localStagedPaths[item.fileId] ?: item.localPath
                val src = File(resolvedPath)
                if (src.exists() && src.isFile) {
                    encryptFileToVault(sanitizeSingleName(item.name), src, keyHex)
                    // Isolate Vault secrets away from HTTP Web Share & staged transfer queue
                    localStagedPaths.remove(item.fileId)
                    pausedFileIds.remove(item.fileId)
                    progressByFileId.remove(item.fileId)
                    persistStagedPaths()
                    val cmd = JSONObject().apply {
                        put("command", "remove_staged_item")
                        put("file_id", item.fileId)
                    }
                    withNativeHandle { h ->
                        NexSendNative.nativeDispatchCommandJson(h, cmd.toString())
                    }
                    if (src.parentFile?.canonicalPath == stageDir.canonicalPath) {
                        runCatching { src.delete() }
                    }
                    refreshStorageAndLocalCollections()
                    refreshFromRust("Encrypted ${item.name} into Safe Vault")
                }
            } catch (_: Throwable) {
                showToast("Failed to encrypt ${item.name} into Safe Vault")
            }
        }
    }

    fun moveReceivedFileToVault(entry: RecentFileUiModel, pin: String? = null) {
        val keyHex = resolveActiveVaultKeyHex(pin)
        if (keyHex == null) {
            showToast("Unlock or initialize Safe Vault PIN first")
            return
        }
        scope.launch {
            val safeName = sanitizeSingleName(entry.name)
            val tempFile = File(stageDir, "tmp_rx_vault_${UUID.randomUUID()}_$safeName")
            try {
                val srcFile = entry.localPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isFile }
                val copied = if (srcFile != null) {
                    srcFile
                } else if (entry.contentUriString.isNotBlank()) {
                    context.contentResolver.openInputStream(Uri.parse(entry.contentUriString))?.use { inp ->
                        FileOutputStream(tempFile).use { out -> inp.copyTo(out) }
                    }
                    if (tempFile.exists()) tempFile else null
                } else {
                    null
                }
                if (copied == null) {
                    showToast("Source file unavailable for ${entry.name}")
                    return@launch
                }
                encryptFileToVault(safeName, copied, keyHex)
                val removedAll = removeReceivedFileIndexAndLocal(entry)
                refreshStorageAndLocalCollections()
                refreshFromRust(
                    if (removedAll) {
                        "Moved ${entry.name} into encrypted Safe Vault"
                    } else {
                        "Encrypted ${entry.name} to Safe Vault (OS denied deleting public copy)"
                    }
                )
            } catch (_: Throwable) {
                showToast("Failed to move ${entry.name} to Safe Vault")
            } finally {
                runCatching { tempFile.delete() }
            }
        }
    }

    fun moveReceivedFileToTrash(entry: RecentFileUiModel) {
        scope.launch {
            try {
                val safeName = sanitizeSingleName(entry.name)
                val dst = resolveUniqueFile(trashDir, safeName)
                val srcFile = entry.localPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isFile }
                if (srcFile != null) {
                    srcFile.copyTo(dst, overwrite = false)
                } else if (entry.contentUriString.isNotBlank()) {
                    context.contentResolver.openInputStream(Uri.parse(entry.contentUriString))?.use { inp ->
                        FileOutputStream(dst).use { out -> inp.copyTo(out) }
                    } ?: run {
                        showToast("Could not read ${entry.name}")
                        return@launch
                    }
                } else {
                    showToast("File no longer exists")
                    return@launch
                }
                removeReceivedFileIndexAndLocal(entry)
                refreshStorageAndLocalCollections()
                refreshFromRust("Moved ${entry.name} to Trash Bin")
            } catch (_: Throwable) {
                showToast("Failed to move ${entry.name} to Trash")
            }
        }
    }

    private fun makeVaultChunkAad(chunkIdx: Int, isFinal: Boolean): ByteArray =
        byteArrayOf(
            ((chunkIdx ushr 24) and 0xFF).toByte(),
            ((chunkIdx ushr 16) and 0xFF).toByte(),
            ((chunkIdx ushr 8) and 0xFF).toByte(),
            (chunkIdx and 0xFF).toByte(),
            if (isFinal) 1.toByte() else 0.toByte()
        )

    private fun encryptFileToVault(originalName: String, sourceFile: File, keyHex: String) {
        val vaultFile = resolveUniqueFile(vaultDir, "${sanitizeSingleName(originalName)}.nxvault")
        val resp = NexSendNative.nativeVaultEncryptFileV2(
            keyHex,
            sourceFile.absolutePath,
            vaultFile.absolutePath
        )
        val obj = runCatching { JSONObject(resp) }.getOrNull()
        if (obj == null || !obj.optBoolean("ok", false)) {
            runCatching { vaultFile.delete() }
            val err = obj?.optString("error")?.takeIf { it.isNotBlank() } ?: "Vault encryption failed"
            throw IllegalStateException(err)
        }
    }

    fun unlockFromSafeVault(vaultItem: VaultFileUiModel, pin: String? = null) {
        val effectivePin = pin?.takeIf { it.isNotBlank() } ?: activeVaultPin
        val keyHex = resolveActiveVaultKeyHex(effectivePin)
        if (keyHex == null && effectivePin == null) {
            showToast("Enter Safe Vault PIN to decrypt")
            return
        }
        scope.launch {
            val tempDecrypted = File(stageDir, "vault_restore_${UUID.randomUUID()}_${sanitizeSingleName(vaultItem.name)}")
            try {
                val vFile = File(vaultItem.encryptedPath)
                if (!vFile.exists() || vFile.length() < 6) return@launch

                val header = ByteArray(6)
                FileInputStream(vFile).use { it.read(header) }
                val magic6 = String(header, Charsets.US_ASCII)
                val magic4 = magic6.take(4)

                when {
                    magic6 == "NXVLT2" || magic6 == "NXVLT1" -> {
                        val activeKey = keyHex ?: throw IllegalStateException("Vault locked")
                        val resp = NexSendNative.nativeVaultDecryptFile(
                            activeKey,
                            vFile.absolutePath,
                            tempDecrypted.absolutePath
                        )
                        val obj = runCatching { JSONObject(resp) }.getOrNull()
                        if (obj == null || !obj.optBoolean("ok", false)) {
                            throw IllegalStateException(obj?.optString("error") ?: "Decrypt failed")
                        }
                    }
                    magic4 == "NXV3" -> decryptVaultV3(vFile, tempDecrypted, effectivePin ?: throw IllegalStateException("PIN required"))
                    magic4 == "NXV2" -> decryptVaultV2(vFile, tempDecrypted, effectivePin ?: throw IllegalStateException("PIN required"))
                    else -> {
                        val pinStr = effectivePin ?: throw IllegalStateException("PIN required")
                        val fileLen = vFile.length()
                        if (fileLen > 64L * 1024L * 1024L) {
                            throw IllegalStateException("Legacy vault file exceeds 64 MB limit")
                        }
                        val allBytes = ByteArray(fileLen.toInt())
                        DataInputStream(BufferedInputStream(FileInputStream(vFile))).use { dis ->
                            dis.readFully(allBytes)
                        }
                        val iv = allBytes.copyOfRange(0, 12)
                        val cipherBytes = allBytes.copyOfRange(12, allBytes.size)
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, deriveLegacyAes256Key(pinStr), GCMParameterSpec(128, iv))
                        tempDecrypted.writeBytes(cipher.doFinal(cipherBytes))
                    }
                }

                // Export decrypted file strictly to user's Downloads/SAF location — NEVER auto-publish to Web Share,
                // and preserve the encrypted Safe Vault copy until the user explicitly deletes it.
                val cleanName = sanitizeSingleName(vaultItem.name)
                val mime = guessMimeType(cleanName)
                val exported = when {
                    !syncPrefs.getString(KEY_CUSTOM_TREE_URI, null).isNullOrBlank() -> {
                        val tree = Uri.parse(syncPrefs.getString(KEY_CUSTOM_TREE_URI, null))
                        writeToSafTree(tree, "", cleanName, mime) { os ->
                            FileInputStream(tempDecrypted).use { it.copyTo(os) }
                        }?.toString()
                    }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                        writeToMediaStoreDownloads("", cleanName, mime) { os ->
                            FileInputStream(tempDecrypted).use { it.copyTo(os) }
                        }?.toString()
                    }
                    else -> {
                        val dst = resolveUniqueFile(legacyPublicDownloadsDir ?: rustIncomingDir, cleanName)
                        FileInputStream(tempDecrypted).use { inp ->
                            FileOutputStream(dst).use { out -> inp.copyTo(out) }
                        }
                        MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf(mime), null)
                        dst.absolutePath
                    }
                } ?: throw IllegalStateException("Could not write restored file")

                recordExportedReceivedEntry(cleanName, cleanName, tempDecrypted.length(), exported)
                syncPrefs.edit().putString("$EXPORTED_URI_PREFIX$cleanName", exported).apply()
                refreshStorageAndLocalCollections()
                refreshFromRust("Exported decrypted copy of $cleanName to ${_uiState.value.downloadDir} (kept encrypted in Vault)")
            } catch (_: Throwable) {
                refreshFromRust("Decryption failed — check your Safe Vault PIN")
            } finally {
                runCatching { tempDecrypted.delete() }
            }
        }
    }

    fun deleteFromSafeVault(vaultItem: VaultFileUiModel) {
        scope.launch {
            runCatching { File(vaultItem.encryptedPath).delete() }
            refreshStorageAndLocalCollections()
            refreshFromRust("Deleted ${vaultItem.name} from Safe Vault")
        }
    }

    private fun decryptVaultV3(vFile: File, tempDecrypted: File, pin: String) {
        DataInputStream(BufferedInputStream(FileInputStream(vFile))).use { dis ->
            dis.skipBytes(4)
            val rounds = dis.readInt().coerceIn(10_000, 1_000_000)
            val salt = ByteArray(16).also { dis.readFully(it) }
            val noncePrefix = ByteArray(8).also { dis.readFully(it) }
            val derived = derivePbkdf2Key(pin, salt, rounds)
            val keySpec = SecretKeySpec(derived, "AES")
            Arrays.fill(derived, 0.toByte())

            var chunkIdx = 0
            var sawFinal = false
            BufferedOutputStream(FileOutputStream(tempDecrypted)).use { bos ->
                while (true) {
                    val chunkLen = try {
                        dis.readInt()
                    } catch (_: EOFException) {
                        break
                    }
                    if (sawFinal) throw IllegalStateException("Unexpected trailing data after final vault chunk")
                    require(chunkLen in 16..(256 * 1024)) { "Corrupt vault chunk" }
                    val encrypted = ByteArray(chunkLen).also { dis.readFully(it) }
                    val iv = ByteArray(12)
                    System.arraycopy(noncePrefix, 0, iv, 0, 8)
                    iv[8] = ((chunkIdx ushr 24) and 0xFF).toByte()
                    iv[9] = ((chunkIdx ushr 16) and 0xFF).toByte()
                    iv[10] = ((chunkIdx ushr 8) and 0xFF).toByte()
                    iv[11] = (chunkIdx and 0xFF).toByte()

                    val plain = runCatching {
                        val c = Cipher.getInstance("AES/GCM/NoPadding")
                        c.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
                        c.updateAAD(makeVaultChunkAad(chunkIdx, false))
                        c.doFinal(encrypted)
                    }.getOrElse {
                        val c = Cipher.getInstance("AES/GCM/NoPadding")
                        c.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
                        c.updateAAD(makeVaultChunkAad(chunkIdx, true))
                        val p = c.doFinal(encrypted)
                        sawFinal = true
                        p
                    }
                    bos.write(plain)
                    chunkIdx++
                }
            }
            require(sawFinal) { "Truncated vault archive" }
        }
    }

    private fun decryptVaultV2(vFile: File, tempDecrypted: File, pin: String) {
        DataInputStream(BufferedInputStream(FileInputStream(vFile))).use { dis ->
            dis.skipBytes(4)
            val salt = ByteArray(16).also { dis.readFully(it) }
            val noncePrefix = ByteArray(8).also { dis.readFully(it) }
            val derived = derivePbkdf2Key(pin, salt, 50_000)
            val keySpec = SecretKeySpec(derived, "AES")
            Arrays.fill(derived, 0.toByte())

            var chunkIdx = 0
            BufferedOutputStream(FileOutputStream(tempDecrypted)).use { bos ->
                while (true) {
                    val chunkLen = dis.readInt()
                    if (chunkLen == 0) break
                    require(chunkLen in 17..(256 * 1024)) { "Corrupt vault chunk" }
                    val encrypted = ByteArray(chunkLen).also { dis.readFully(it) }
                    val iv = ByteArray(12)
                    System.arraycopy(noncePrefix, 0, iv, 0, 8)
                    iv[8] = ((chunkIdx ushr 24) and 0xFF).toByte()
                    iv[9] = ((chunkIdx ushr 16) and 0xFF).toByte()
                    iv[10] = ((chunkIdx ushr 8) and 0xFF).toByte()
                    iv[11] = (chunkIdx and 0xFF).toByte()
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
                    bos.write(cipher.doFinal(encrypted))
                    chunkIdx++
                }
            }
        }
    }

    fun restoreFromTrash(trashItem: TrashFileUiModel) {
        scope.launch {
            try {
                val tFile = File(trashItem.trashPath)
                val cleanName = sanitizeSingleName(trashItem.name)
                if (tFile.exists()) {
                    val exported = exportFileToConfiguredDownloads(tFile, cleanName)
                    if (!exported.isNullOrBlank()) {
                        recordExportedReceivedEntry(cleanName, cleanName, tFile.length(), exported)
                        syncPrefs.edit().putString("$EXPORTED_URI_PREFIX$cleanName", exported).apply()
                        tFile.delete()
                    } else {
                        val restored = resolveUniqueFile(rustIncomingDir, cleanName)
                        tFile.copyTo(restored, overwrite = false)
                        tFile.delete()
                    }
                }
                refreshStorageAndLocalCollections()
                refreshFromRust("Restored $cleanName to Received Files")
            } catch (_: Throwable) {
                showToast("Could not restore ${trashItem.name}")
            }
        }
    }

    fun emptyTrash() {
        scope.launch {
            val count = trashDir.listFiles()?.size ?: 0
            trashDir.listFiles()?.forEach { it.delete() }
            refreshStorageAndLocalCollections()
            refreshFromRust("Emptied Trash ($count file(s) permanently deleted)")
        }
    }

    // =========================================================================
    // Scoped-Storage Safe File Helpers / Phone Clone
    // =========================================================================
    private fun sanitizeSingleName(raw: String): String {
        val clean = raw
            .replace('\\', '_')
            .replace('/', '_')
            .replace(Regex("[*?\"<>|:\u0000]"), "_")
            .trim()
        return if (clean.isBlank() || clean == "." || clean == "..") "file.bin" else clean
    }

    private fun resolveUniqueFile(dir: File, desiredName: String): File {
        dir.mkdirs()
        val baseFile = File(dir, desiredName)
        if (!baseFile.exists()) return baseFile
        val dot = desiredName.lastIndexOf('.')
        val stem = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var idx = 1
        while (idx < 10_000) {
            val candidate = File(dir, "${stem}_$idx$ext")
            if (!candidate.exists()) return candidate
            idx++
        }
        return File(dir, "${stem}_${System.currentTimeMillis()}$ext")
    }

    fun startPhoneCloneBundle(
        includePhotos: Boolean,
        includeVideos: Boolean,
        includeAudio: Boolean,
        includeDocs: Boolean,
        includeApps: Boolean,
        includeVault: Boolean
    ) {
        scope.launch {
            val bundleName = sanitizeSingleName("PhoneClone_${Build.MODEL?.replace(" ", "_") ?: "Device"}.zip")
            val stagingBundle = resolveUniqueFile(stageDir, bundleName)
            try {
                var includedFiles = 0
                val seenEntries = HashSet<String>()
                ZipOutputStream(BufferedOutputStream(FileOutputStream(stagingBundle))).use { zos ->
                    val report = buildString {
                        appendLine("NexSend Phone Clone Backup")
                        appendLine("Device: ${_uiState.value.alias} (${_uiState.value.deviceModel})")
                        appendLine("Timestamp: ${Date()}")
                        appendLine("Installed Apps (${_uiState.value.installedApps.size}):")
                        _uiState.value.installedApps.forEach { app ->
                            appendLine("  - ${app.appName} (${app.packageName}) [${formatShortSize(app.sizeBytes)}]")
                        }
                    }
                    zos.putNextEntry(ZipEntry("00_Device_and_Apps_Manifest.txt"))
                    zos.write(report.toByteArray())
                    zos.closeEntry()
                    includedFiles++

                    val extraMedia = queryPhoneCloneExtras(includeAudio, includeDocs)
                    for (rec in (_uiState.value.recentFiles + extraMedia)) {
                        val match = (includePhotos && rec.category == "Photos") ||
                            (includeVideos && rec.category == "Videos") ||
                            (includeAudio && rec.category == "Audio") ||
                            (includeDocs && rec.category == "Documents")
                        if (match && rec.contentUriString.isNotBlank()) {
                            try {
                                val entryPath = "${rec.category}/${sanitizeSingleName(rec.name)}"
                                if (seenEntries.add(entryPath.lowercase(Locale.US))) {
                                    context.contentResolver.openInputStream(Uri.parse(rec.contentUriString))?.use { input ->
                                        zos.putNextEntry(ZipEntry(entryPath))
                                        input.copyTo(zos)
                                        zos.closeEntry()
                                        includedFiles++
                                    }
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }

                    if (includeApps) {
                        val ownApk = File(context.applicationInfo.sourceDir)
                        if (ownApk.exists()) {
                            zos.putNextEntry(ZipEntry("Apps/NexSend.apk"))
                            FileInputStream(ownApk).use { it.copyTo(zos) }
                            zos.closeEntry()
                            includedFiles++
                        }
                    }

                    if (includeVault) {
                        vaultDir.listFiles()?.forEach { vf ->
                            if (vf.isFile) {
                                zos.putNextEntry(ZipEntry("SafeVault/${vf.name}"))
                                FileInputStream(vf).use { it.copyTo(zos) }
                                zos.closeEntry()
                                includedFiles++
                            }
                        }
                    }
                }

                exportFileToConfiguredDownloads(stagingBundle, bundleName)
                val fid = nextUniqueId("clone")
                stageAndShareLocalFile(fid, bundleName, stagingBundle, "application/zip", "File")
                refreshStorageAndLocalCollections()
                refreshFromRust("Created Phone Clone ($includedFiles items • ${formatShortSize(stagingBundle.length())})")
            } catch (e: Throwable) {
                runCatching { stagingBundle.delete() }
                refreshFromRust("Phone Clone error: ${e.message}")
            }
        }
    }

    fun setPendingTargetPeer(peer: PeerUiModel?) {
        _uiState.update { it.copy(pendingTargetPeer = peer) }
    }

    fun sendStagedToPeer(peer: PeerUiModel) {
        activeTransferJob?.cancel()
        activeTransferJob = scope.launch {
            val currentStaged = _uiState.value.stagedItems
            if (currentStaged.isEmpty()) {
                _uiState.update { it.copy(pendingTargetPeer = peer) }
                showToast("Pick files to send to ${peer.displayName}")
                return@launch
            }
            val unpausedStaged = currentStaged.filterNot { it.isPaused || pausedFileIds.contains(it.fileId) }
            if (unpausedStaged.isEmpty()) {
                showToast("All queued files are paused — unpause a file first")
                return@launch
            }
            val paths = unpausedStaged.mapNotNull { item ->
                (localStagedPaths[item.fileId] ?: item.localPath)
                    .takeIf { it.isNotBlank() && File(it).exists() }
            }
            if (paths.isEmpty()) {
                showToast("No local file paths available to send")
                return@launch
            }

            val resp = withNativeHandle { h ->
                if (peer.ipPort.contains(":")) {
                    NexSendNative.nativeStartSendFilesAsync(h, peer.ipPort, paths.joinToString("\n"))
                } else {
                    """{"error":"Peer address invalid"}"""
                }
            } ?: """{"error":"Core shut down"}"""

            val startedId = runCatching { JSONObject(resp).optString("transfer_id") }
                .getOrNull()
                .orEmpty()
            if (startedId.isNotBlank()) {
                activeOutgoingTransferId = startedId
                _uiState.update {
                    it.copy(
                        pendingTargetPeer = null,
                        isAllPaused = false,
                        isTransferringNow = true,
                        activeTransferProgress = 0.05f,
                        activeTransferSpeedMbPerSec = 0,
                        activeTransferRemainingText = "Connecting to ${peer.displayName}..."
                    )
                }
                refreshFromRust("Started transfer to ${peer.displayName} (${unpausedStaged.size} item(s))")
            } else {
                activeOutgoingTransferId = null
                _uiState.update {
                    it.copy(
                        pendingTargetPeer = null,
                        isTransferringNow = false,
                        activeTransferProgress = 0.0f,
                        activeTransferSpeedMbPerSec = 0,
                        activeTransferRemainingText = "Peer unreachable on ${peer.ipPort} — use Web Link or System Share"
                    )
                }
                refreshFromRust("Could not reach ${peer.displayName} (${peer.ipPort}). Make sure NexSend is open on that device, or use Web Link!")
            }
        }
    }

    // =========================================================================
    // Android System Intents (Copy Link, Open Browser, System Share, Wi-Fi/BT Settings)
    // =========================================================================
    fun copyTextToClipboard(label: String, text: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(label, text))
            showToast("Copied: $text")
        } catch (_: Throwable) {
        }
    }

    fun openUrlInBrowser(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
            copyTextToClipboard("NexSend URL", url)
        }
    }

    fun openAndroidWifiSettings() {
        try {
            val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    fun openAndroidBluetoothSettings() {
        try {
            val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    fun respondToSasVerification(deviceId: String, confirmed: Boolean, trustDevice: Boolean) {
        _uiState.update { state ->
            state.copy(sasPrompts = state.sasPrompts.filterNot { it.deviceId == deviceId })
        }
        val cmd = JSONObject().apply {
            put("command", "respond_to_sas_verification")
            put("device_id", deviceId)
            put("confirmed", confirmed)
            put("trust_device", trustDevice)
        }
        dispatchCommand(
            cmd.toString(),
            if (!confirmed) {
                "Rejected mismatched pairing code"
            } else if (trustDevice) {
                "Verified and trusted device"
            } else {
                "Verified pairing code for this session"
            }
        )
    }

    fun respondToIncomingTransfer(transferId: String, decision: String) {
        _uiState.update { state ->
            state.copy(incomingPrompts = state.incomingPrompts.filterNot { it.transferId == transferId })
        }
        val normalizedDecision = when (decision.trim().lowercase(Locale.US)) {
            "accept" -> "Accept"
            "alwaysacceptfromdevice", "always_accept_from_device", "always" -> "AlwaysAcceptFromDevice"
            "decline" -> "Decline"
            else -> decision
        }
        val cmd = JSONObject().apply {
            put("command", "respond_to_incoming_transfer")
            put("transfer_id", transferId)
            put("decision", normalizedDecision)
        }
        dispatchCommand(
            cmd.toString(),
            if (normalizedDecision == "Decline") "Declined transfer" else "Accepted incoming transfer"
        )
    }

    fun respondToBrowserUpload(requestId: String, allow: Boolean, trustSession: Boolean = false) {
        _uiState.update { state ->
            state.copy(browserUploadApprovals = state.browserUploadApprovals.filterNot { it.requestId == requestId })
        }
        val cmd = JSONObject().apply {
            put("command", "respond_to_browser_upload")
            put("request_id", requestId)
            put("approve", allow)
            put("trust_session", trustSession)
        }
        dispatchCommand(cmd.toString(), if (allow) "Approved browser upload" else "Declined browser upload")
    }

    fun respondToBrowserVisitorAccess(requestId: String, allow: Boolean, trustSession: Boolean = true) {
        _uiState.update { state ->
            state.copy(browserVisitorApprovals = state.browserVisitorApprovals.filterNot { it.requestId == requestId })
        }
        val cmd = JSONObject().apply {
            put("command", "respond_to_browser_visitor_access")
            put("request_id", requestId)
            put("approve", allow)
            put("trust_session", trustSession)
        }
        dispatchCommand(
            cmd.toString(),
            if (allow) "Approved browser visitor — keeping Web Share server awake"
            else "Declined browser visitor"
        )
    }

    fun setBrowserShareStatus(running: Boolean) {
        val statusStr = if (running) "Running" else "Stopped"
        val cmd = JSONObject().apply {
            put("command", "set_browser_share_status")
            put("status", statusStr)
        }
        dispatchCommand(
            cmd.toString(),
            if (running) "Web Share server started" else "Web Share server stopped"
        )
    }

    fun setBrowserShareRequireVisitorApproval(requireApproval: Boolean) {
        val cmd = JSONObject().apply {
            put("command", "set_browser_share_require_visitor_approval")
            put("require_approval", requireApproval)
        }
        dispatchCommand(
            cmd.toString(),
            if (requireApproval) "Require approval on first webpage visit" else "Auto-allow webpage visitors"
        )
    }

    suspend fun connectManualPairingCode(rawInput: String): Result<String> {
        val trimmed = rawInput.trim()
        val validationError = validateManualPairingInput(trimmed)
        if (validationError != null) {
            return Result.failure(IllegalArgumentException(validationError))
        }
        val ipAndPort = parseHostAndPort(trimmed, _uiState.value.transferPort)
        val isPairingPayload = isShortPairingCode(trimmed) || trimmed.startsWith("nexsend://", ignoreCase = true)
        val cmd = if (!isPairingPayload && ipAndPort != null) {
            JSONObject().apply {
                put("command", "add_manual_peer")
                put("ip_address", ipAndPort.first)
                put("port", ipAndPort.second)
                put("alias", JSONObject.NULL)
                put("is_favorite", true)
            }
        } else {
            JSONObject().apply {
                put("command", "connect_by_manual_code")
                put("code", trimmed)
            }
        }
        val (raw, err) = dispatchCommandWithResult(cmd.toString(), toastMessage = null)
        if (err != null) {
            return Result.failure(IllegalStateException(err))
        }
        val discoveredName = runCatching {
            if (raw.isNullOrBlank()) return@runCatching null
            val arr = JSONArray(raw.trim())
            var name: String? = null
            for (idx in 0 until arr.length()) {
                val ev = arr.optJSONObject(idx) ?: continue
                val devObj = ev.optJSONObject("DeviceDiscoveredOrUpdated")?.optJSONObject("device") ?: continue
                name = devObj.optJSONObject("profile")?.optString("display_name")?.takeIf { it.isNotBlank() }
                if (name != null) break
            }
            name
        }.getOrNull()
        val successMsg = if (discoveredName != null) {
            "Connected to $discoveredName"
        } else if (ipAndPort != null) {
            "Added peer ${ipAndPort.first}:${ipAndPort.second}"
        } else {
            "Paired device added to list"
        }
        showToast(successMsg)
        return Result.success(successMsg)
    }

    fun dismissIncomingText() {
        _uiState.update { it.copy(incomingTextAlert = null) }
    }

    fun controlTransfer(transferId: String, pause: Boolean? = null, cancelReason: String? = null) {
        val actionObj = when {
            cancelReason != null -> JSONObject().put("Cancel", JSONObject().put("reason", cancelReason))
            pause == true -> JSONObject().put("Pause", JSONObject().put("file_id", JSONObject.NULL))
            else -> JSONObject().put("Resume", JSONObject().put("file_id", JSONObject.NULL))
        }
        val cmd = JSONObject().apply {
            put("command", "control_transfer")
            put("transfer_id", transferId)
            put("action", actionObj)
        }
        dispatchCommand(cmd.toString())
    }

    fun sendTextToPeer(peer: PeerUiModel, text: String) {
        if (text.isBlank()) return
        scope.launch {
            val resp = withNativeHandle { h ->
                if (peer.ipPort.contains(":")) {
                    NexSendNative.nativeStartSendTextAsync(h, peer.ipPort, text)
                } else {
                    ""
                }
            } ?: ""
            val startedId = runCatching { JSONObject(resp).optString("transfer_id") }
                .getOrNull()
                .orEmpty()
            if (startedId.isNotBlank()) {
                activeOutgoingTransferId = startedId
                refreshFromRust("Sending text note to ${peer.displayName}...")
            } else {
                refreshFromRust("Failed to send text to ${peer.displayName}")
            }
        }
    }

    fun connectScannedQrPayload(rawPayload: String) {
        val trimmed = rawPayload.trim()
        if (trimmed.isBlank()) return
        scope.launch {
            if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
                openUrlInBrowser(trimmed)
                refreshFromRust("Opened Web Share link in browser")
                return@launch
            }
            if (trimmed.startsWith("WIFI:", ignoreCase = true)) {
                joinWifiFromQrPayload(trimmed)
                return@launch
            }
            if (!isShortPairingCode(trimmed) && !trimmed.startsWith("nexsend://", ignoreCase = true)) {
                val hostAndPort = parseHostAndPort(trimmed, _uiState.value.transferPort)
                if (hostAndPort != null) {
                    val err = addManualPeerChecked(trimmed, favorite = true)
                    if (err != null) showToast(err)
                    return@launch
                }
            }
            val rawResult = dispatchCommandSuspend(
                JSONObject().apply {
                    put("command", "connect_by_manual_code")
                    put("code", trimmed)
                }.toString(),
                toastMessage = null
            )
            if (rawResult == null) {
                return@launch
            }

            val discoveredDeviceId = runCatching {
                val arr = JSONArray(rawResult.trim())
                var matchedId: String? = null
                for (idx in 0 until arr.length()) {
                    val ev = arr.optJSONObject(idx) ?: continue
                    val devObj = ev.optJSONObject("DeviceDiscoveredOrUpdated")?.optJSONObject("device")
                        ?: continue
                    matchedId = devObj.optJSONObject("profile")?.optString("device_id")?.takeIf { it.isNotBlank() }
                    if (matchedId != null) break
                }
                matchedId
            }.getOrNull()

            val matchedPeer = if (!discoveredDeviceId.isNullOrBlank()) {
                _uiState.value.nearbyPeers.firstOrNull { it.deviceId == discoveredDeviceId }
            } else if (trimmed.startsWith("nexsend://", ignoreCase = true)) {
                val parsedUri = runCatching { Uri.parse(trimmed) }.getOrNull()
                val ip = parsedUri?.getQueryParameter("ip")?.trim().orEmpty()
                val port = parsedUri?.getQueryParameter("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: _uiState.value.transferPort
                val id = parsedUri?.getQueryParameter("id")?.trim().orEmpty().ifBlank { "qr-$ip" }
                val name = parsedUri?.getQueryParameter("name")?.trim().orEmpty().ifBlank { ip }
                if (ip.isNotBlank()) {
                    _uiState.value.nearbyPeers.firstOrNull {
                        (id.isNotBlank() && it.deviceId == id) || it.ipPort == "$ip:$port"
                    } ?: PeerUiModel(
                        deviceId = id,
                        displayName = name,
                        platform = "LAN",
                        formFactor = "Desktop",
                        ipPort = "$ip:$port",
                        transportLabel = "LAN Wi-Fi",
                        isFavorite = false,
                        trustLevel = "Paired"
                    )
                } else {
                    null
                }
            } else {
                null
            }

            if (matchedPeer != null) {
                if (_uiState.value.stagedItems.isNotEmpty()) {
                    showToast("Paired with ${matchedPeer.displayName} — sending staged files")
                    sendStagedToPeer(matchedPeer)
                } else {
                    _uiState.update { it.copy(pendingTargetPeer = matchedPeer) }
                    showToast("Paired with ${matchedPeer.displayName} (${matchedPeer.ipPort})")
                }
            } else {
                showToast("Paired peer added to Nearby Devices")
            }
        }
    }

    private fun parseWifiQrField(payload: String, key: String): String {
        val marker = "$key:"
        var searchFrom = 0
        while (true) {
            val idx = payload.indexOf(marker, searchFrom, ignoreCase = true)
            if (idx < 0) return ""
            val prevOk = idx == 0 || payload[idx - 1] == ';' || (idx >= 5 && payload.substring(0, idx).equals("WIFI:", ignoreCase = true))
            if (!prevOk) {
                searchFrom = idx + 1
                continue
            }
            val out = StringBuilder()
            var i = idx + marker.length
            while (i < payload.length) {
                val ch = payload[i]
                if (ch == '\\' && i + 1 < payload.length) {
                    out.append(payload[i + 1])
                    i += 2
                    continue
                }
                if (ch == ';') break
                out.append(ch)
                i++
            }
            return out.toString()
        }
    }

    private fun joinWifiFromQrPayload(wifiQr: String) {
        val body = wifiQr.removePrefix("WIFI:").removePrefix("wifi:")
        val ssid = parseWifiQrField(body, "S")
        val pass = parseWifiQrField(body, "P")
        val isHidden = parseWifiQrField(body, "H").equals("true", ignoreCase = true)
        if (ssid.isBlank()) {
            showToast("Invalid Wi-Fi QR code (missing network name)")
            return
        }
        if (pass.isNotBlank()) {
            copyTextToClipboard("Hotspot Password", pass)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val specBuilder = WifiNetworkSpecifier.Builder()
                    .setSsid(ssid)
                    .setIsHiddenSsid(isHidden)
                if (pass.isNotBlank()) {
                    specBuilder.setWpa2Passphrase(pass)
                }
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(specBuilder.build())
                    .build()
                activeWifiRequestCallback?.let { prev ->
                    runCatching { cm?.unregisterNetworkCallback(prev) }
                }
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        runCatching { cm?.bindProcessToNetwork(network) }
                        notifyOsNetworkChanged("Connected to Wi-Fi \"$ssid\"")
                    }

                    override fun onUnavailable() {
                        showToast("Could not join Wi-Fi \"$ssid\" — check Wi-Fi Settings")
                    }
                }
                activeWifiRequestCallback = cb
                cm?.requestNetwork(request, cb)
                showToast("Accept Android prompt to connect to \"$ssid\"")
                return
            } catch (_: Throwable) {
            }
        }
        openAndroidWifiSettings()
        showToast(
            if (pass.isNotBlank()) "Join \"$ssid\" in Wi-Fi Settings (password copied)"
            else "Join \"$ssid\" in Wi-Fi Settings"
        )
    }

    fun openFileWithSystemViewer(pathOrUri: String) {
        try {
            if (pathOrUri.startsWith("content://")) {
                val contentUri = Uri.parse(pathOrUri)
                val mime = context.contentResolver.getType(contentUri) ?: "*/*"
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(viewIntent)
                return
            }
            val file = File(pathOrUri)
            if (!file.exists()) {
                showToast("File no longer exists on disk")
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val mime = guessMimeType(file.name)
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(viewIntent)
        } catch (_: Throwable) {
            showToast("Saved in ${_uiState.value.downloadDir}: ${File(pathOrUri).name}")
        }
    }

    fun shareViaSystemOrCloud(title: String) {
        try {
            val url = _uiState.value.browserShareUrl
            val stagedPaths = _uiState.value.stagedItems
                .mapNotNull { item ->
                    (localStagedPaths[item.fileId] ?: item.localPath)
                        .takeIf { p -> p.isNotBlank() && File(p).exists() }
                }
            val uris = ArrayList<Uri>()
            for (path in stagedPaths) {
                runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(path))
                }.getOrNull()?.let { uris.add(it) }
            }

            val sendIntent = if (uris.size > 1) {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    putExtra(Intent.EXTRA_SUBJECT, "NexSend — $title")
                    putExtra(Intent.EXTRA_TEXT, "Download on Wi-Fi: $url")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = "*/*"
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                    putExtra(Intent.EXTRA_SUBJECT, "NexSend — $title")
                    putExtra(Intent.EXTRA_TEXT, "Download on Wi-Fi: $url")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "NexSend — $title")
                    putExtra(Intent.EXTRA_TEXT, "Open NexSend Web Portal on Wi-Fi:\n$url")
                }
            }
            sendIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val chooser = Intent.createChooser(sendIntent, title).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (_: Throwable) {
            copyTextToClipboard("NexSend Link", _uiState.value.browserShareUrl)
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(statusToast = null) }
    }

    private fun loadInstalledApps() {
        try {
            val pm = context.packageManager
            val allApps = pm.getInstalledApplications(0)
            val userApps = allApps
                .filter { info ->
                    val isUserApp = (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 ||
                        info.packageName == context.packageName
                    isUserApp && pm.getLaunchIntentForPackage(info.packageName) != null
                }
                .mapNotNull { info ->
                    val src = info.sourceDir ?: return@mapNotNull null
                    val f = File(src)
                    if (!f.exists()) return@mapNotNull null
                    val splitPaths = (info.splitPublicSourceDirs ?: info.splitSourceDirs)
                        ?.filter { path ->
                            path != src && File(path).let { sf -> sf.exists() && sf.canRead() }
                        }
                        ?: emptyList()
                    val totalSizeBytes = f.length() + splitPaths.sumOf { File(it).length() }
                    val label = try {
                        pm.getApplicationLabel(info).toString()
                    } catch (_: Throwable) {
                        info.packageName
                    }
                    InstalledAppUiModel(
                        appName = label,
                        packageName = info.packageName,
                        apkPath = src,
                        sizeBytes = totalSizeBytes,
                        splitApkPaths = splitPaths
                    )
                }
                .sortedBy { it.appName.lowercase() }
            _uiState.update { it.copy(installedApps = userApps) }
        } catch (_: Throwable) {
        }
    }

    private fun queryPhoneCloneExtras(
        includeAudio: Boolean,
        includeDocs: Boolean
    ): List<RecentFileUiModel> {
        val extras = mutableListOf<RecentFileUiModel>()
        var idx = 1000
        if (includeAudio) {
            try {
                val proj = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.SIZE
                )
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    null,
                    null,
                    "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                    var count = 0
                    while (cursor.moveToNext() && count < 100) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "Audio_$id.mp3"
                        val size = cursor.getLong(sizeCol)
                        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                        extras.add(RecentFileUiModel("aud-$id", name, "Audio", size, "", uri.toString(), idx++))
                        count++
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (includeDocs) {
            try {
                val filesUri = MediaStore.Files.getContentUri("external")
                val proj = arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.SIZE
                )
                val sel = "${MediaStore.Files.FileColumns.MIME_TYPE} IN (?,?,?,?,?,?)"
                val args = arrayOf(
                    "application/pdf",
                    "text/plain",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/zip",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                )
                context.contentResolver.query(
                    filesUri,
                    proj,
                    sel,
                    args,
                    "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                    var count = 0
                    while (cursor.moveToNext() && count < 100) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "Document_$id"
                        val size = cursor.getLong(sizeCol)
                        val uri = ContentUris.withAppendedId(filesUri, id)
                        extras.add(RecentFileUiModel("doc-$id", name, "Documents", size, "", uri.toString(), idx++))
                        count++
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return extras
    }

    private fun queryMediaStoreRecents(): List<RecentFileUiModel> {
        val list = mutableListOf<RecentFileUiModel>()
        var idx = 0

        try {
            val proj = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE
            )
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                var count = 0
                while (cursor.moveToNext() && count < 8) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "Photo_$id.jpg"
                    val size = cursor.getLong(sizeCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(RecentFileUiModel("img-$id", name, "Photos", size, "", uri.toString(), idx++))
                    count++
                }
            }
        } catch (_: Throwable) {
        }

        try {
            val proj = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE
            )
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                proj,
                null,
                null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                var count = 0
                while (cursor.moveToNext() && count < 6) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "Video_$id.mp4"
                    val size = cursor.getLong(sizeCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(RecentFileUiModel("vid-$id", name, "Videos", size, "", uri.toString(), idx++))
                    count++
                }
            }
        } catch (_: Throwable) {
        }

        val incoming = mutableListOf<Pair<String, File>>()
        collectIncomingFilesRecursive(rustIncomingDir, "", incoming)
        for ((rel, f) in incoming.take(6)) {
            val exportedUri = syncPrefs.getString("$EXPORTED_URI_PREFIX$rel", null).orEmpty()
            list.add(
                RecentFileUiModel(
                    id = "dl-$rel",
                    name = f.name,
                    category = "Downloads",
                    sizeBytes = f.length(),
                    localPath = f.absolutePath,
                    contentUriString = if (exportedUri.startsWith("content://")) exportedUri else "",
                    accentIndex = idx++
                )
            )
        }

        return list
    }

    private fun refreshStorageAndLocalCollections() {
        try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalBytes = stat.totalBytes
            val freeBytes = stat.availableBytes
            val usedBytes = (totalBytes - freeBytes).coerceAtLeast(0L)
            val totalGb = (totalBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(32)
            val usedGb = (usedBytes / (1024L * 1024L * 1024L)).toInt().coerceIn(1, totalGb)
            val freeGb = (freeBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(0)
            val usedFrac = (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0.10f, 0.95f)

            val timeFmt = SimpleDateFormat("h:mm a", Locale.US)

            val vaultList = vaultDir.listFiles()
                ?.filter { it.isFile && !it.name.contains(".tmp.") }
                ?.map { f ->
                    VaultFileUiModel(
                        id = f.name,
                        name = f.name.removeSuffix(".nxvault"),
                        sizeBytes = f.length().coerceAtLeast(1L),
                        encryptedPath = f.absolutePath,
                        lockedAtFormatted = timeFmt.format(Date(f.lastModified()))
                    )
                }.orEmpty()

            val trashList = trashDir.listFiles()?.map { f ->
                TrashFileUiModel(
                    id = f.name,
                    name = f.name,
                    sizeBytes = f.length().coerceAtLeast(1L),
                    trashPath = f.absolutePath,
                    deletedAtFormatted = timeFmt.format(Date(f.lastModified()))
                )
            }.orEmpty()

            val receivedList = mutableListOf<RecentFileUiModel>()
            val seenTargets = HashSet<String>()

            if (exportedIndexFile.exists()) {
                val arr = runCatching { JSONArray(exportedIndexFile.readText()) }.getOrNull()
                if (arr != null) {
                    val kept = JSONArray()
                    var pruned = false
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val target = obj.optString("exportedUriOrPath")
                        val rel = obj.optString("relPath")
                        val name = obj.optString("name").ifBlank { "File" }
                        val sizeBytes = obj.optLong("sizeBytes", 0L)
                        if (isExportedTargetAccessible(target)) {
                            kept.put(obj)
                            if (seenTargets.add(target)) {
                                receivedList.add(
                                    RecentFileUiModel(
                                        id = "rx-$rel-${receivedList.size}",
                                        name = name,
                                        category = "Received",
                                        sizeBytes = sizeBytes,
                                        localPath = if (target.startsWith("content://")) "" else target,
                                        contentUriString = if (target.startsWith("content://")) target else "",
                                        accentIndex = receivedList.size
                                    )
                                )
                            }
                        } else {
                            pruned = true
                        }
                    }
                    if (pruned) {
                        runCatching { exportedIndexFile.writeText(kept.toString()) }
                    }
                }
            }

            val incomingAll = mutableListOf<Pair<String, File>>()
            collectIncomingFilesRecursive(rustIncomingDir, "", incomingAll)
            for ((rel, f) in incomingAll) {
                val exportedUri = syncPrefs.getString("$EXPORTED_URI_PREFIX$rel", null).orEmpty()
                val dedupKey = exportedUri.ifBlank { f.absolutePath }
                if (seenTargets.add(dedupKey)) {
                    receivedList.add(
                        RecentFileUiModel(
                            id = "rx-$rel",
                            name = f.name,
                            category = "Received",
                            sizeBytes = f.length(),
                            localPath = f.absolutePath,
                            contentUriString = if (exportedUri.startsWith("content://")) exportedUri else "",
                            accentIndex = receivedList.size
                        )
                    )
                }
            }

            val recents = queryMediaStoreRecents()

            _uiState.update {
                it.copy(
                    storageTotalGb = totalGb,
                    storageUsedGb = usedGb,
                    storageFreeGb = freeGb,
                    storagePrimaryFraction = usedFrac.coerceIn(0.02f, 0.99f),
                    storageSecondaryFraction = 0.0f,
                    vaultItems = vaultList,
                    trashItems = trashList,
                    recentFiles = recents,
                    receivedFiles = receivedList.reversed()
                )
            }
        } catch (_: Throwable) {
        }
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
        val raw = withNativeHandle { h -> NexSendNative.nativeGetSnapshotJson(h) } ?: return
        try {
            val root = JSONObject(raw)
            val profile = root.optJSONObject("local_profile")
            val settings = root.optJSONObject("settings")
            val browser = root.optJSONObject("browser_share")
            val room = root.optJSONObject("active_room")
            val hotspot = root.optJSONObject("active_hotspot")

            val trustedArr = root.optJSONArray("trusted_devices") ?: JSONArray()
            val trustedList = mutableListOf<TrustedDeviceUiModel>()
            for (i in 0 until trustedArr.length()) {
                val tObj = trustedArr.getJSONObject(i)
                val prof = tObj.getJSONObject("profile")
                trustedList.add(
                    TrustedDeviceUiModel(
                        deviceId = prof.optString("device_id"),
                        displayName = prof.optString("display_name", "Peer"),
                        deviceModel = prof.optString("device_model", "Device"),
                        platform = prof.optString("platform", "Desktop"),
                        trustLevel = tObj.optString("trust_level", "Unknown"),
                        isFavorite = tObj.optBoolean("is_favorite", false),
                        lastSeenUnixMs = tObj.optLong("last_seen_unix_ms", 0L)
                    )
                )
            }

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
            val liveIds = HashSet<String>()
            for (i in 0 until stagedArr.length()) {
                val sObj = stagedArr.getJSONObject(i)
                val fid = sObj.optString("file_id")
                liveIds.add(fid)
                staged.add(
                    StagedFileUiModel(
                        fileId = fid,
                        name = sObj.optString("relative_path"),
                        sizeBytes = sObj.optLong("size_bytes", 0L),
                        kind = sObj.optString("content_kind", "File"),
                        localPath = localStagedPaths[fid] ?: "",
                        progressFraction = progressByFileId[fid] ?: 1.0f,
                        isPaused = pausedFileIds.contains(fid)
                    )
                )
            }
            if (localStagedPaths.keys.retainAll(liveIds)) {
                persistStagedPaths()
            }

            val timeFmt = SimpleDateFormat("h:mm a", Locale.US)
            val histArr = root.optJSONArray("history") ?: JSONArray()
            val hist = mutableListOf<HistoryUiModel>()
            for (i in 0 until histArr.length()) {
                val hObj = histArr.getJSONObject(i)
                val names = hObj.optJSONArray("file_names")
                val firstFile = if (names != null && names.length() > 0) names.getString(0) else "Transfer Bundle"
                val pathsArr = hObj.optJSONArray("saved_paths")
                val savedPathsList = mutableListOf<String>()
                if (pathsArr != null) {
                    for (pIdx in 0 until pathsArr.length()) savedPathsList.add(pathsArr.getString(pIdx))
                }
                val ts = hObj.optLong("timestamp_unix_ms", System.currentTimeMillis())
                val timeStr = timeFmt.format(Date(if (ts > 1_000_000_000_000L) ts else System.currentTimeMillis()))
                hist.add(
                    HistoryUiModel(
                        transferId = hObj.optString("transfer_id"),
                        fileName = firstFile,
                        peerName = hObj.optString("peer_display_name"),
                        direction = hObj.optString("direction"),
                        totalBytes = hObj.optLong("total_bytes", 0L),
                        kind = hObj.optString("primary_kind", "File"),
                        status = hObj.optString("status", "Completed"),
                        timestampMs = ts,
                        formattedTime = timeStr,
                        savedPaths = savedPathsList
                    )
                )
            }

            val activeArr = root.optJSONArray("active_transfers") ?: JSONArray()
            val activeList = mutableListOf<ActiveTransferUiModel>()
            for (i in 0 until activeArr.length()) {
                val tObj = activeArr.getJSONObject(i)
                val statusAny = tObj.opt("status")
                val statusStr = when (statusAny) {
                    is String -> statusAny
                    is JSONObject -> statusAny.optJSONObject("Failed")?.optString("user_reason") ?: "Failed"
                    else -> "Active"
                }
                val totalBytes = tObj.optLong("total_bytes", 0L)
                val doneBytes = if (tObj.has("bytes_transferred")) {
                    tObj.optLong("bytes_transferred", 0L)
                } else {
                    tObj.optLong("total_bytes_transferred", 0L)
                }
                val pct = if (totalBytes > 0L) {
                    (doneBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                } else {
                    (tObj.optDouble("percent_complete", 0.0).toFloat() / 100f).coerceIn(0f, 1f)
                }
                val speedBps = if (tObj.has("smoothed_bytes_per_sec")) {
                    tObj.optDouble("smoothed_bytes_per_sec", 0.0).toLong()
                } else {
                    tObj.optLong("speed_bytes_per_sec", 0L)
                }
                val etaSeconds = when {
                    !tObj.isNull("estimated_remaining_secs") -> tObj.optLong("estimated_remaining_secs")
                    !tObj.isNull("eta_seconds") -> tObj.optLong("eta_seconds")
                    else -> null
                }
                val itemsArr = tObj.optJSONArray("items")
                val totalFiles = tObj.optInt("total_files", itemsArr?.length() ?: 1).coerceAtLeast(1)
                activeList.add(
                    ActiveTransferUiModel(
                        transferId = tObj.optString("transfer_id"),
                        peerName = tObj.optString("peer_display_name", "Peer"),
                        direction = tObj.optString("direction", "Sending"),
                        statusLabel = statusStr,
                        isPaused = statusStr.contains("Paused", ignoreCase = true),
                        percentComplete = pct,
                        speedMbPerSec = (speedBps / (1024L * 1024L)).toInt().coerceAtLeast(0),
                        etaSeconds = etaSeconds,
                        itemCount = totalFiles
                    )
                )
            }

            val ips = detectLocalIpv4Addresses()
            val mainIp = ips.firstOrNull() ?: primaryIp
            val webPort = settings?.optInt("browser_share_port", 53320) ?: 53320
            val locObj = root.optJSONObject("localized_bundle")
            val locCode = locObj?.optString("locale_code")
                ?.takeIf { it.isNotBlank() }
                ?: settings?.optString("locale_code", "en")
                ?: "en"
            val locRtl = locObj?.optBoolean("is_rtl", locCode == "ar") ?: (locCode == "ar")
            val locMap = mutableMapOf<String, String>()
            val stringsJson = locObj?.optJSONObject("strings")
            if (stringsJson != null) {
                val keys = stringsJson.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    locMap[k] = stringsJson.optString(k)
                }
            }

            val rawPairingUri = root.optString("local_pairing_uri").ifBlank {
                withNativeHandle { h -> runCatching { NexSendNative.nativeGetPairingUri(h) }.getOrNull().orEmpty() }.orEmpty()
            }
            val parsedRoomMembers = mutableListOf<RoomMemberUiModel>()
            val roomMembersObj = room?.optJSONObject("members")
            if (roomMembersObj != null) {
                val mKeys = roomMembersObj.keys()
                while (mKeys.hasNext()) {
                    val k = mKeys.next()
                    val mObj = roomMembersObj.optJSONObject(k)
                    parsedRoomMembers.add(
                        RoomMemberUiModel(
                            deviceId = mObj?.optString("device_id").orEmpty().ifBlank { k },
                            displayName = mObj?.optString("display_name").orEmpty().ifBlank { "Member" },
                            platform = mObj?.optString("platform").orEmpty().ifBlank { "Device" }
                        )
                    )
                }
            }
            val parsedRoomItems = mutableListOf<RoomDroppedItemUiModel>()
            val roomItemsArr = room?.optJSONArray("dropped_items")
            if (roomItemsArr != null) {
                for (i in 0 until roomItemsArr.length()) {
                    val dObj = roomItemsArr.getJSONObject(i)
                    parsedRoomItems.add(
                        RoomDroppedItemUiModel(
                            itemId = dObj.optString("item_id"),
                            senderName = dObj.optString("sender_name", "Peer"),
                            title = dObj.optString("title", "Shared Item"),
                            sizeBytes = dObj.optLong("size_bytes", 0L)
                        )
                    )
                }
            }

            val parsedPendingVisitors = mutableListOf<BrowserVisitorApprovalUiModel>()
            val visitorsArr = browser?.optJSONArray("pending_visitors")
            if (visitorsArr != null) {
                for (i in 0 until visitorsArr.length()) {
                    val vObj = visitorsArr.optJSONObject(i) ?: continue
                    if (!vObj.isNull("approved")) continue
                    val reqId = vObj.optString("request_id")
                    if (reqId.isBlank()) continue
                    val label = vObj.optString("visitor_label", "LAN Browser").ifBlank { "LAN Browser" }
                    parsedPendingVisitors.add(
                        BrowserVisitorApprovalUiModel(
                            requestId = reqId,
                            visitorLabel = label
                        )
                    )
                }
            }

            _uiState.update { prev ->
                val mergedVisitorApprovals = (prev.browserVisitorApprovals + parsedPendingVisitors)
                    .distinctBy { it.requestId }
                    .let { combined ->
                        if (browser != null && visitorsArr != null) {
                            val activeIds = parsedPendingVisitors.mapTo(HashSet()) { it.requestId }
                            combined.filter { it.requestId in activeIds }
                        } else {
                            combined
                        }
                    }
                prev.copy(
                    alias = profile?.optString("display_name") ?: prev.alias,
                    deviceId = profile?.optString("device_id") ?: prev.deviceId,
                    fingerprintHex = profile?.optString("public_key_hex")?.take(16)?.uppercase()
                        ?: prev.fingerprintHex,
                    publicKeyHex = profile?.optString("public_key_hex").orEmpty().ifBlank { prev.publicKeyHex },
                    localPairingUri = rawPairingUri.ifBlank { prev.localPairingUri },
                    serverRunning = root.optBoolean("server_running", true),
                    localIps = ips,
                    discoveryPort = settings?.optInt("discovery_port", 53318) ?: 53318,
                    transferPort = settings?.optInt("transfer_port", 53319) ?: 53319,
                    browserSharePort = webPort,
                    multicastAddress = settings?.optString("multicast_address", "224.0.0.167") ?: "224.0.0.167",
                    encryptionEnabled = true,
                    encryptFilesBeforeSend = true,
                    secureShareAes256 = true,
                    speedBoostEnabled = settings?.optBoolean("speed_boost_enabled", true) ?: true,
                    autoCloseWhenDone = settings?.optBoolean("auto_close_when_done", true) ?: true,
                    largeFileLinkExpiry = settings?.optString("large_file_link_expiry", "Never") ?: "Never",
                    largeFileLinkPasswordEnabled = settings?.optBoolean("large_file_link_password_enabled", false) ?: false,
                    largeFileLinkPassword = settings?.optString("large_file_link_password", "") ?: "",
                    browserShareRequireApproval = settings?.optBoolean("browser_share_require_upload_approval", true) ?: true,
                    ignoreVpn = settings?.optBoolean("ignore_virtual_vpn_interfaces", true) ?: true,
                    visibilityMode = root.optString("effective_visibility", "Everyone"),
                    timerRemainingSecs = if (root.isNull("visibility_timer_remaining_secs")) null
                    else root.optInt("visibility_timer_remaining_secs"),
                    quickSaveMode = settings?.optString("quick_save_mode", "Off") ?: "Off",
                    conflictResolutionPolicy = settings?.optString("conflict_resolution_policy", "Rename") ?: "Rename",
                    sendMode = settings?.optString("send_mode", "SingleRecipient") ?: "SingleRecipient",
                    themeMode = settings?.optString("theme", "System") ?: "System",
                    localeCode = "en",
                    isRtl = false,
                    localizedStrings = emptyMap(),
                    browserShareRunning = browser?.optString("status", "Running") == "Running",
                    browserShareUrl = browser?.optString("url", "http://$mainIp:$webPort") ?: "http://$mainIp:$webPort",
                    browserShareCode = browser?.optString("short_access_code", "482-910") ?: "482-910",
                    browserSharePin = if (browser == null || browser.isNull("pin_code")) "" else browser.optString("pin_code", ""),
                    browserShareHasApprovedVisitor = browser?.optBoolean("has_approved_visitor", false) ?: false,
                    browserShareRequireVisitorApproval = browser?.optBoolean("require_visitor_approval", true) ?: true,
                    browserVisitorApprovals = mergedVisitorApprovals,
                    browserLinkExpired = browser?.optBoolean("link_expired", false) ?: false,
                    activeRoomCode = room?.optString("room_code"),
                    roomMemberCount = roomMembersObj?.length() ?: 1,
                    roomMembers = parsedRoomMembers,
                    roomDroppedItems = parsedRoomItems,
                    hotspotActive = hotspot != null,
                    hotspotSsid = hotspot?.optString("ssid", "NexSend-Direct") ?: "NexSend-Direct",
                    hotspotPass = hotspot?.optString("passphrase", "88442211") ?: "88442211",
                    nearbyPeers = peers,
                    trustedDevices = trustedList,
                    stagedItems = staged,
                    activeTransfers = activeList,
                    historyItems = hist,
                    statusToast = toastOverride ?: prev.statusToast
                )
            }
        } catch (_: Throwable) {
        }
    }

    fun setPeerTrust(deviceId: String, trustLevel: String) {
        val cmd = JSONObject().apply {
            put("command", "set_peer_trust")
            put("device_id", deviceId)
            put("trust_level", trustLevel)
        }
        val label = when (trustLevel) {
            "Blocked" -> "Blocked peer"
            "Trusted" -> "Trusted peer"
            else -> "Reset peer trust"
        }
        dispatchCommand(cmd.toString(), label)
    }

    fun setPeerFavorite(deviceId: String, favorite: Boolean) {
        val cmd = JSONObject().apply {
            put("command", "set_peer_favorite")
            put("device_id", deviceId)
            put("is_favorite", favorite)
        }
        dispatchCommand(cmd.toString(), if (favorite) "Pinned peer to favorites" else "Removed from favorites")
    }

    fun clearTransferHistory() {
        dispatchCommand("""{"command":"clear_history"}""", "Cleared transfer history")
    }

    fun dropRoomItem(title: String, sizeBytes: Long) {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return
        val cmd = JSONObject().apply {
            put("command", "drop_room_item")
            put("title", cleanTitle)
            put("size_bytes", sizeBytes.coerceAtLeast(0L))
        }
        dispatchCommand(cmd.toString(), "Shared \"$cleanTitle\" to Group Room")
    }

    fun addManualPeerChecked(rawInput: String, alias: String? = null, favorite: Boolean = true): String? {
        val trimmed = rawInput.trim()
        val validationErr = validateManualPairingInput(trimmed)
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            connectScannedQrPayload(trimmed)
            return null
        }
        if (validationErr != null) {
            return validationErr
        }
        if (trimmed.startsWith("nexsend://", ignoreCase = true) || isShortPairingCode(trimmed)) {
            connectScannedQrPayload(trimmed)
            return null
        }

        val (host, parsedPort) = parseHostAndPort(trimmed, _uiState.value.transferPort)
            ?: return "Enter a valid IPv4/IPv6 address, 6-digit pairing code (e.g. 482-910), or nexsend:// link."

        val cmd = JSONObject().apply {
            put("command", "add_manual_peer")
            put("ip_address", host)
            put("port", parsedPort)
            put("alias", alias?.trim()?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            put("is_favorite", favorite)
        }
        dispatchCommand(cmd.toString(), "Added manual peer $host:$parsedPort")
        return null
    }

    fun runDiagnostics() {
        scope.launch {
            _uiState.update { it.copy(isRunningDiagnostics = true) }
            val ifaces = detectLocalInterfaceDescriptorsJson()
            val hasUpLan = (0 until ifaces.length()).any { idx ->
                val obj = ifaces.optJSONObject(idx) ?: return@any false
                obj.optBoolean("is_up", false) &&
                    !obj.optBoolean("is_loopback", false) &&
                    !obj.optBoolean("is_vpn_or_tunnel", false)
            }
            val probe = JSONObject().apply {
                put("platform", "Android")
                put("interfaces", ifaces)
                put("multicast_receiving", hasUpLan)
                put("udp_broadcast_receiving", hasUpLan)
                put("tcp_listener_reachable", _uiState.value.serverRunning)
                put("android_multicast_lock_held", _uiState.value.powerLocksActive || hasUpLan)
                put("firewall_rule_installed", true)
            }
            val cmd = JSONObject().apply {
                put("command", "run_diagnostics")
                put("probe", probe)
            }
            dispatchCommandSuspend(cmd.toString(), "Diagnostics complete")
            _uiState.update { it.copy(isRunningDiagnostics = false) }
        }
    }

    fun clearDiagnosticReport() {
        _uiState.update {
            it.copy(
                diagnosticOverallHealthy = null,
                diagnosticFindings = emptyList(),
                diagnosticScrubbedLog = ""
            )
        }
    }

    fun close() {
        if (!isClosed.compareAndSet(false, true)) return
        activeTransferJob?.cancel()
        activeVaultKeyHex = null
        activeVaultPin = null
        activeWifiRequestCallback?.let { cb ->
            runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            }
        }
        activeWifiRequestCallback = null
        scope.cancel()
        synchronized(nativeLock) {
            val h = nativeHandleRef.getAndSet(0L)
            if (h != 0L) {
                runCatching { hardwareCallbacks.setMulticastLock(false) }
                runCatching { hardwareCallbacks.stopLocalHotspot() }
                runCatching { NexSendNative.nativeShutdown(h) }
                runCatching { NexSendNative.nativeDestroy(h) }
            }
        }
    }

    companion object {
        private const val VAULT_PBKDF2_ROUNDS = 100_000
        private const val KEY_CUSTOM_TREE_URI = "custom_download_tree_uri"
        private const val KEY_CUSTOM_TREE_LABEL = "custom_download_tree_label"
        private const val SYNC_PREF_PREFIX = "synced_"
        private const val EXPORTED_URI_PREFIX = "exported_uri_"

        fun isShortPairingCode(rawInput: String): Boolean {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty() || trimmed.contains("://") || trimmed.contains(':') || trimmed.contains('.')) {
                return false
            }
            val normalized = trimmed.replace("-", "").replace(" ", "")
            return normalized.length == 6 && normalized.all { it.isDigit() }
        }

        fun parseHostAndPort(input: String, defaultPort: Int = 53319): Pair<String, Int>? {
            val s = input.trim()
            if (s.startsWith("[")) {
                val closeIdx = s.indexOf(']')
                if (closeIdx <= 1) return null
                val host = s.substring(1, closeIdx)
                val rest = s.substring(closeIdx + 1)
                val port = if (rest.startsWith(":")) {
                    rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                } else if (rest.isEmpty()) {
                    defaultPort
                } else {
                    return null
                }
                return if (host.contains(':')) host to port else null
            }

            val lastColon = s.lastIndexOf(':')
            val firstColon = s.indexOf(':')
            val (host, port) = if (lastColon > 0 && lastColon == firstColon) {
                val h = s.substring(0, lastColon).trim()
                val p = s.substring(lastColon + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                h to p
            } else {
                s to defaultPort
            }

            val ipv4Regex = Regex("""^((25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(25[0-5]|2[0-4]\d|1?\d?\d)$""")
            val validIpv6 = host.contains(':') && !host.contains(' ')
            return if (ipv4Regex.matches(host) || validIpv6) host to port else null
        }

        fun validateManualPairingInput(rawInput: String): String? {
            val trimmed = rawInput.trim()
            if (trimmed.isBlank()) {
                return "Enter a 6-digit pairing code (e.g. 482-910), nexsend:// link, or IP address."
            }
            if (isShortPairingCode(trimmed)) {
                return null
            }
            if (trimmed.startsWith("nexsend://", ignoreCase = true)) {
                val afterScheme = trimmed.substringAfter("://").trim()
                if (afterScheme.isEmpty() || trimmed.contains(' ')) {
                    return "Invalid nexsend:// pairing link format."
                }
                return null
            }
            if (parseHostAndPort(trimmed) != null) {
                return null
            }
            return "Enter a valid 6-digit pairing code (e.g. 482-910), LAN IP[:port], or nexsend:// link."
        }

        fun isSupportedQrPayload(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            val lower = trimmed.lowercase(Locale.US)
            return lower.startsWith("nexsend://") ||
                lower.startsWith("wifi:") ||
                lower.startsWith("http://") ||
                lower.startsWith("https://") ||
                isShortPairingCode(trimmed) ||
                parseHostAndPort(trimmed) != null
        }

        fun formatShortSize(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            if (bytes < 1048576L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            if (bytes < 1073741824L) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
            return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
        }

        fun detectLocalIpv4Addresses(): List<String> {
            val result = mutableListOf<String>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return listOf("127.0.0.1")
                for (nif in interfaces) {
                    if (!nif.isUp || nif.isLoopback) continue
                    val name = nif.name.lowercase(Locale.US)
                    if (name.startsWith("dummy") ||
                        name.startsWith("rmnet") ||
                        name.startsWith("tun") ||
                        name.startsWith("tap") ||
                        name.startsWith("ppp") ||
                        name.startsWith("wg") ||
                        name.startsWith("tailscale") ||
                        name.startsWith("veth") ||
                        name.startsWith("docker") ||
                        name.startsWith("br-")
                    ) {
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
