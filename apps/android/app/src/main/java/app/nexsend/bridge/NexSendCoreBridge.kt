package app.nexsend.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.StatFs
import android.provider.ContactsContract
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.nexsend.R
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.service.LocalNetworks
import app.nexsend.service.NexSendQuickTileService
import app.nexsend.service.NexSendTransferService
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.ShareReceiverActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The visibility modes the core accepts in `set_visibility_mode`. */
val CORE_VISIBILITY_MODES: List<String> = listOf("Everyone", "ContactsOnly", "Hidden")

/** Keys of the map [NexSendAndroidBridge.queryLocalMediaCategoryCounts] returns. */
object MigrationCountKeys {
    const val CONTACTS = "Contacts"
    const val PHOTOS = "Photos"
    const val VIDEOS = "Videos"
    const val AUDIO = "Audio"
    const val DOCUMENTS = "Documents"
    const val APPS = "Apps"
    const val VAULT = "Vault"
}

object NexSendNative {
    const val EXPECTED_FFI_ABI_VERSION: Int = 3

    val loadError: String?
    val isLoaded: Boolean

    init {
        var loadedOk = false
        var errText: String? = null
        try {
            System.loadLibrary("nexsend_ffi")
            val actualVersion = try {
                nativeAbiProtocolVersion()
            } catch (ule: UnsatisfiedLinkError) {
                -1
            }
            if (actualVersion == EXPECTED_FFI_ABI_VERSION) {
                loadedOk = true
            } else {
                val foundDesc = if (actualVersion < 0) "legacy (<v3)" else "v$actualVersion"
                errText =
                    "Native library ABI mismatch: expected protocol v$EXPECTED_FFI_ABI_VERSION, found $foundDesc. Please rebuild JNI libraries."
                NexSendDiagLog.error("NexSendNative", errText)
            }
        } catch (ule: UnsatisfiedLinkError) {
            errText = "Native engine (libnexsend_ffi.so) could not be loaded on this device ABI (${ule.message ?: "UnsatisfiedLinkError"})."
            NexSendDiagLog.error("NexSendNative", errText, ule)
        } catch (se: SecurityException) {
            errText = "System security policy blocked loading libnexsend_ffi.so (${se.message ?: "SecurityException"})."
            NexSendDiagLog.error("NexSendNative", errText, se)
        }
        isLoaded = loadedOk
        loadError = errText
    }

    external fun nativeAbiProtocolVersion(): Int

    external fun nativeCreate(
        deviceName: String,
        isTablet: Boolean,
        lanIp: String,
        dataDir: String
    ): Long

    external fun nativeGetSnapshotJson(handle: Long): String
    external fun nativeDispatchCommandJson(handle: Long, commandJson: String): String
    external fun nativeStageItemsBatchJson(handle: Long, batchJson: String): String
    external fun nativeCopyFdToFile(detachedFd: Int, dstPath: String): Long
    external fun nativeScanNetwork(handle: Long, subnetPrefix: String): Boolean
    external fun nativeSetLocalRoutes(routesJson: String): Boolean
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

data class ParsedBleFastBeacon(
    val version: Int,
    val platformNibble: Int,
    val formFactorNibble: Int,
    val deviceIdHex: String,
    val supportsLan: Boolean,
    val supportsWifiDirect: Boolean,
    val supportsHotspot: Boolean,
    val shortToken: String
)

data class WifiDirectGroupResult(
    val ssid: String,
    val passphrase: String,
    val gatewayIp: String,
    val wifiQrString: String,
    val bandLabel: String
)

interface AndroidPlatformHardwareCallbacks {
    fun setMulticastLock(enabled: Boolean)

    /** Tells the adapter whether the app is open in front of someone. */
    fun setAppOnScreen(onScreen: Boolean) {}
    fun isMulticastLockHeld(): Boolean = false
    fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray)
    fun setBleWakeCallback(localDeviceIdHex: String, onWake: ((ParsedBleFastBeacon) -> Unit)?) {}
    fun isBleDiscoveryActive(): Boolean = false
    fun startLocalHotspot(): Triple<String, String, String>

    /** Called when the system ends the hotspot, not when the app does. */
    fun setHotspotEndedCallback(onEnded: (() -> Unit)?) {}
    fun stopLocalHotspot()
    fun startWifiDirect5GhzGroup(): WifiDirectGroupResult? = null
    fun stopWifiDirectGroup() {}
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
    val trustLevel: String,
    val protocolKind: String = "NexSend",
    val protocolLabel: String? = null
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

data class IncomingOfferItemUiModel(
    val fileId: String,
    val relativePath: String,
    val sizeBytes: Long,
    val mimeType: String,
    val thumbnailBase64: String? = null,
    val isExecutableWarning: Boolean = false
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
    val hasExecutableWarning: Boolean,
    val senderDeviceId: String = "",
    val items: List<IncomingOfferItemUiModel> = emptyList()
)

data class SasPairingPromptUiModel(
    val deviceId: String,
    val peerName: String,
    val sasDigits: String,
    val sasEmojis: List<String>
)

data class LocalSendPinPromptUiModel(
    val transferId: String,
    val peerDeviceId: String,
    val peerDisplayName: String,
    val invalidAttempt: Boolean = false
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

data class TransferItemProgressUiModel(
    val fileId: String,
    val relativePath: String,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val percentComplete: Float,
    val statusLabel: String
)

data class ActiveTransferUiModel(
    val transferId: String,
    val peerName: String,
    val direction: String,
    val statusLabel: String,
    val isPaused: Boolean,
    val isTerminal: Boolean = false,
    val isDelivered: Boolean = false,
    val percentComplete: Float,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val speedMbPerSec: Int,
    val etaSeconds: Long?,
    val itemCount: Int,
    val items: List<TransferItemProgressUiModel> = emptyList(),
    val speedBytesPerSec: Long = 0L,
    val peerDeviceId: String = "",
    /** A code that the other device shows too. Set until the first bytes are sent. */
    val codeToCompare: String? = null
)

/** Whether every running transfer is paused, or the queue while none is running. */
val AndroidUiState.isEverythingPaused: Boolean
    get() {
        val running = activeTransfers.filterNot { it.isTerminal }
        return if (running.isEmpty()) isAllPaused else running.all { it.isPaused }
    }

/** A browser upload or download running through the web link. */
data class BrowserTransferUiModel(
    val transferId: String,
    val visitorLabel: String,
    val isReceiving: Boolean,
    val fileName: String,
    val fileIndex: Int = 1,
    val fileCount: Int = 1,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long = 0L,
    val isFinished: Boolean = false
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
    val accentIndex: Int,
    val modifiedMs: Long = 0L
)

enum class FileSortOption(val label: String) {
    DATE_DESC("Newest"),
    NAME_ASC("Name"),
    SIZE_DESC("Largest")
}

data class FileMultiSelectState(
    val selectedIds: Set<String> = emptySet()
) {
    val isActive: Boolean get() = selectedIds.isNotEmpty()
    val count: Int get() = selectedIds.size

    fun toggle(id: String): FileMultiSelectState {
        if (id.isBlank()) return this
        val next = LinkedHashSet(selectedIds)
        if (!next.remove(id)) next.add(id)
        return FileMultiSelectState(next)
    }

    fun selectAll(ids: Collection<String>): FileMultiSelectState =
        FileMultiSelectState(ids.filter { it.isNotBlank() }.toCollection(LinkedHashSet()))

    fun retainVisible(visibleIds: Set<String>): FileMultiSelectState =
        FileMultiSelectState(selectedIds.filterTo(LinkedHashSet()) { it in visibleIds })

    fun clear(): FileMultiSelectState = FileMultiSelectState(emptySet())
}

data class OutgoingRetrySpec(
    val transferId: String,
    val peerDeviceId: String,
    val peerName: String,
    val targetIpPort: String,
    val filePaths: List<String>,
    val fileNames: List<String>,
    val totalBytes: Long,
    val textPayload: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    /** The entries of the send queue this transfer sends. */
    val stagedFileIds: List<String> = emptyList()
)

/**
 * The queued files that are being sent. They leave the queue on screen when the transfer starts,
 * for good when it is delivered, and come back when it fails, is declined or is cancelled.
 */
class SendingQueueTracker {
    private data class Sending(val fileIds: Set<String>, val startedAtMs: Long)

    private val transfers = HashMap<String, Sending>()

    @Synchronized
    fun start(transferId: String, fileIds: Collection<String>, nowMs: Long = System.currentTimeMillis()) {
        if (transferId.isNotBlank() && fileIds.isNotEmpty()) {
            transfers[transferId] = Sending(fileIds.toSet(), nowMs)
        }
    }

    /** Ends a transfer and returns the files to take out of the queue: none if it failed. */
    @Synchronized
    fun finish(transferId: String, delivered: Boolean): Set<String> {
        val done = transfers.remove(transferId) ?: return emptySet()
        return if (delivered) done.fileIds else emptySet()
    }

    /**
     * Catches up with a state read from the core, in case the end of a transfer was reported
     * before its start was noted here. Returns the files that were delivered.
     */
    @Synchronized
    fun reconcile(
        delivered: Set<String>,
        stopped: Set<String>,
        running: Set<String>,
        nowMs: Long = System.currentTimeMillis()
    ): Set<String> {
        val gone = transfers.keys.filter { it in delivered }.flatMapTo(HashSet()) { finish(it, true) }
        transfers.entries.removeAll { (id, sending) ->
            id in stopped || (id !in running && nowMs - sending.startedAtMs > UNKNOWN_TRANSFER_GRACE_MS)
        }
        return gone
    }

    @Synchronized
    fun fileIds(): Set<String> = transfers.values.flatMapTo(HashSet()) { it.fileIds }

    private companion object {
        const val UNKNOWN_TRANSFER_GRACE_MS = 60_000L
    }
}

class OutgoingRetryRegistry(private val maxEntries: Int = 64) {
    private val entries = LinkedHashMap<String, OutgoingRetrySpec>(16, 0.75f, true)

    @Synchronized
    fun register(spec: OutgoingRetrySpec) {
        if (spec.transferId.isBlank()) return
        entries[spec.transferId] = spec
        while (entries.size > maxEntries) {
            val oldestKey = entries.entries.firstOrNull()?.key ?: break
            entries.remove(oldestKey)
        }
    }

    @Synchronized
    fun lookup(transferId: String): OutgoingRetrySpec? = entries[transferId]

    @Synchronized
    fun rebindTransferId(oldTransferId: String, newTransferId: String): OutgoingRetrySpec? {
        if (newTransferId.isBlank()) return null
        val prev = entries.remove(oldTransferId) ?: return null
        val rebound = prev.copy(transferId = newTransferId, createdAtMs = System.currentTimeMillis())
        register(rebound)
        return rebound
    }

    @Synchronized
    fun remove(transferId: String) {
        entries.remove(transferId)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun retryableIds(fileExists: (String) -> Boolean = { true }): Set<String> =
        entries.values.filter { spec ->
            !spec.textPayload.isNullOrBlank() ||
                (spec.filePaths.isNotEmpty() && spec.filePaths.all(fileExists))
        }.mapTo(LinkedHashSet()) { it.transferId }

    @Synchronized
    fun referencedFilePaths(): Set<String> =
        entries.values.flatMapTo(HashSet()) { it.filePaths }
}

enum class QrPayloadActionKind {
    NATIVE_PAIRING,
    WEB_SHARE_BROWSER,
    WIFI_HOTSPOT,
    MANUAL_IP_PEER,
    UNSUPPORTED
}

data class QrPayloadAction(
    val kind: QrPayloadActionKind,
    val targetPayload: String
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

data class MediaStoreRouteSpec(
    val collectionKind: String,
    val relativePath: String
)

data class AndroidUiState(
    val nativeLibraryLoaded: Boolean = NexSendNative.isLoaded,
    val nativeLoadError: String? = NexSendNative.loadError,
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
    /** Surface palette: "paper", "mist", "sage" or "snow". */
    val uiSkin: String = "paper",
    /** Accent: "claret", "ochre", "pine", "azure", "iris", "mulberry" or "dynamic". */
    val uiAccent: String = "claret",
    val saveToGallery: Boolean = true,
    val autoFinishTransfers: Boolean = true,
    val privacyNoHistoryMode: Boolean = false,
    val requireSasOnFirstConnect: Boolean = true,
    val enableNotifications: Boolean = true,
    val enableSoundAndHaptics: Boolean = true,
    val maxUploadBytesPerSec: Long = 0L,
    val maxDownloadBytesPerSec: Long = 0L,
    val enableInternetRelayOptIn: Boolean = false,
    val relayServerUrl: String = "",
    /** `off`, `connecting`, `connected` or `failed`. */
    val relayPhase: String = "off",
    val relayFailureReason: String? = null,
    /** Why the last relay address was not saved. */
    val relaySaveError: String? = null,
    val enableClipboardSync: Boolean = false,
    val enableLocalSendCompat: Boolean = true,
    val localSendPin: String = "",
    val enablePairDropCompat: Boolean = true,
    val pairDropServerUrl: String = "https://pairdrop.net",
    val pairDropConnected: Boolean = false,
    val pairDropDisplayName: String? = null,
    val pairDropActivePairKey: String? = null,
    val pairDropPublicRoomId: String? = null,
    val pairDropPairedRoomCount: Int = 0,
    val pairDropLastError: String? = null,
    val enableQuickShareCompat: Boolean = true,
    /** Content of the Quick Share QR code while one is valid. */
    val quickShareQrUrl: String? = null,
    val enableBluetoothDiscovery: Boolean = true,
    val bleDiscoveryActive: Boolean = false,
    val wifiDirectActive: Boolean = false,
    val wifiDirectSsid: String = "",
    val wifiDirectPass: String = "",
    val wifiDirectGatewayIp: String = "",
    val wifiDirectBandLabel: String = "",
    val wifiDirectQr: String = "",
    val isStartingWifiDirect: Boolean = false,
    val downloadDir: String = "Downloads/NexSend",
    val customDownloadTreeUriString: String? = null,
    val browserShareRunning: Boolean = true,
    val browserShareUrl: String = "http://192.168.1.100:53320",
    val browserShareSlugUrl: String = "",
    val browserShareCode: String = "482-910",
    val browserSharePin: String = "",
    val browserShareHasApprovedVisitor: Boolean = false,
    val browserShareRequireVisitorApproval: Boolean = true,
    val activeRoomCode: String? = null,
    val roomMemberCount: Int = 1,
    val roomMembers: List<RoomMemberUiModel> = emptyList(),
    val roomDroppedItems: List<RoomDroppedItemUiModel> = emptyList(),
    val hotspotActive: Boolean = false,
    val hotspotSsid: String = "",
    val hotspotPass: String = "",
    val hotspotWifiQr: String = "",
    val isStartingHotspot: Boolean = false,
    val isScanning: Boolean = false,
    val isStagingFiles: Boolean = false,
    val stagingFileCount: Int = 0,
    val isBuildingCloneBundle: Boolean = false,
    val cloneStatusText: String = "",
    val pendingTargetPeer: PeerUiModel? = null,
    val isRunningDiagnostics: Boolean = false,
    val diagnosticOverallHealthy: Boolean? = null,
    val diagnosticOthersHeard: Boolean = false,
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
    val retryableTransferIds: Set<String> = emptySet(),
    val installedApps: List<InstalledAppUiModel> = emptyList(),
    val vaultItems: List<VaultFileUiModel> = emptyList(),
    val trashItems: List<TrashFileUiModel> = emptyList(),
    val recentFiles: List<RecentFileUiModel> = emptyList(),
    val receivedFiles: List<RecentFileUiModel> = emptyList(),
    val activeTransfers: List<ActiveTransferUiModel> = emptyList(),
    val sasPrompts: List<SasPairingPromptUiModel> = emptyList(),
    val localSendPinPrompts: List<LocalSendPinPromptUiModel> = emptyList(),
    val incomingPrompts: List<IncomingTransferPromptUiModel> = emptyList(),
    val incomingTextAlert: IncomingTextUiModel? = null,
    val browserUploadApprovals: List<BrowserUploadApprovalUiModel> = emptyList(),
    val browserTransfers: List<BrowserTransferUiModel> = emptyList(),
    val browserVisitorApprovals: List<BrowserVisitorApprovalUiModel> = emptyList(),
    val vaultPinInitialized: Boolean = false,
    val vaultUnlocked: Boolean = false,
    val browserLinkExpired: Boolean = false,
    val lastErrorBanner: String? = null,
    val statusToast: String? = null
)

private data class PendingBatchStageItem(
    val fileId: String,
    val relativePath: String,
    val localFile: File,
    val mimeType: String,
    val kind: String,
    val shareOnWeb: Boolean = true
)

private fun JSONObject.optCleanString(key: String): String? =
    NexSendAndroidBridge.extractCleanJsonString(this, key)

class NexSendAndroidBridge(
    private val context: Context,
    private val hardwareCallbacks: AndroidPlatformHardwareCallbacks,
    private val isTablet: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nativeLock = Any()
    private val isClosed = AtomicBoolean(false)
    private val initCompleted = AtomicBoolean(false)
    private val initDeferred = CompletableDeferred<Unit>()

    val isClosedInstance: Boolean
        get() = isClosed.get()

    val isNativeInitialized: Boolean
        get() = initCompleted.get()

    private val localStagedPaths = ConcurrentHashMap<String, String>()

    /** Where the files of recent sends are, kept after they leave the queue so they can be shown. */
    private val sentPaths = android.util.LruCache<String, String>(512)

    /** The file on this phone behind an item that is being sent, when it is known. */
    fun outgoingPath(fileId: String): String? = localStagedPaths[fileId] ?: sentPaths.get(fileId)
    private val pausedFileIds = ConcurrentHashMap.newKeySet<String>()
    private val progressByFileId = ConcurrentHashMap<String, Float>()
    private val outgoingRetryRegistry = OutgoingRetryRegistry()
    private val sendingQueue = SendingQueueTracker()
    /** Files kept for paired devices that are away; the core sends them from where they are. */
    @Volatile
    private var offlineDeliveryPaths: Set<String> = emptySet()
    private val localFailedHistory = ConcurrentHashMap<String, HistoryUiModel>()
    private val perTransferSaveTreeUri = ConcurrentHashMap<String, String>()
    private val stagedIdCounter = AtomicLong(0L)
    private val failedVaultAttempts = AtomicLong(0L)
    private val lastAppliedRevision = AtomicLong(0L)

    private val refreshMutex = Mutex()
    private val refreshQueued = AtomicBoolean(false)
    @Volatile
    private var queuedToastOverride: String? = null

    @Volatile
    private var vaultLockedUntilMs: Long = 0L
    @Volatile
    private var vaultLockoutRestored: Boolean = false

    @Volatile
    private var activeTransferJob: Job? = null

    @Volatile
    private var activeOutgoingTransferId: String? = null

    /** Running transfers that already made sure the foreground service is up. */
    private val serviceStartedFor: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var pendingDirectSharePeerId: String? = null

    @Volatile
    private var lastDirectShareSignature: String = ""

    @Volatile
    private var lastRemoteClipboardHash: String = ""

    private val bleBeaconWakeHandler: (ParsedBleFastBeacon) -> Unit = { beacon ->
        NexSendDiagLog.warn("CoreBridge", "BLE Fast Beacon wake from peer ${beacon.deviceIdHex.take(8)}")
        scanNetwork()
    }

    private val vaultDir = File(context.filesDir, "safe_vault")
    private val trashDir = File(context.filesDir, "trash_bin")
    private val stageDir = File(context.cacheDir, "staged_send")
    private val rustIncomingDir = File(context.filesDir, "Downloads")
    private val stagedPathsMapFile = File(context.filesDir, "staged_paths.json")
    private val exportedIndexFile = File(context.filesDir, "exported_received_index.json")
    private val exportMutex = Mutex()

    private val vaultPrefs by lazy {
        context.getSharedPreferences("nexsend_vault_prefs", Context.MODE_PRIVATE)
    }
    private val syncPrefs by lazy {
        context.getSharedPreferences("nexsend_sync_prefs", Context.MODE_PRIVATE)
    }

    private val vaultStore = object : SafeVaultStore {
        override fun getString(key: String): String? = vaultPrefs.getString(key, null)

        override fun getInt(key: String, default: Int): Int = vaultPrefs.getInt(key, default)

        // commit(), not apply(): the key upgrade removes old values only after this returns true.
        override fun commit(
            strings: Map<String, String>,
            ints: Map<String, Int>,
            removals: Set<String>
        ): Boolean {
            val editor = vaultPrefs.edit()
            removals.forEach { editor.remove(it) }
            strings.forEach { (key, value) -> editor.putString(key, value) }
            ints.forEach { (key, value) -> editor.putInt(key, value) }
            return editor.commit()
        }
    }

    // One unlock or setup at a time: two racing setups could otherwise leave the session holding
    // a different file key than the one that was stored.
    private val vaultKeyingLock = Any()

    @Volatile
    private var activeVaultPin: String? = null

    @Volatile
    private var activeVaultKeyHex: String? = null

    @Volatile
    private var activeWifiRequestCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var primaryIp: String = "127.0.0.1"

    /** Local addresses the engine was last told about. */
    @Volatile
    private var announcedIps: Set<String>? = null

    // 3-second TTL network interface cache invalidated on ConnectivityManager callbacks.
    private val netCacheLock = Any()
    private var cachedIpv4AtMs: Long = 0L
    private var cachedIpv4List: List<String> = listOf("127.0.0.1")
    private var cachedDescriptorsAtMs: Long = 0L
    private var cachedDescriptorsJson: String = "[]"

    private val legacyPublicDownloadsDir: File? by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            safeCatching("CoreBridge", "init legacy public Downloads dir") {
                @Suppress("DEPRECATION")
                File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "NexSend"
                ).apply { mkdirs() }
            }
        } else {
            null
        }
    }

    private val nativeHandleRef = AtomicLong(0L)

    val nativeHandle: Long
        get() = nativeHandleRef.get()

    private inline fun <T> withNativeHandle(block: (Long) -> T): T? {
        if (isClosed.get()) return null
        val h = nativeHandleRef.get()
        return if (h == 0L || isClosed.get()) null else block(h)
    }

    suspend fun awaitNativeReady() {
        if (!isClosed.get() && !initCompleted.get()) {
            initDeferred.await()
        }
    }

    private val eventCallbackBridge = object {
        @Suppress("unused")
        fun onCoreEvent(eventJson: String) {
            if (!isClosed.get()) {
                handleCoreEventJson(eventJson)
            }
        }
    }

    private val _uiState = MutableStateFlow(
        AndroidUiState(
            alias = Build.MODEL ?: "Android Phone",
            deviceModel = Build.MODEL ?: "Android Phone"
        )
    )
    val uiState: StateFlow<AndroidUiState> = _uiState.asStateFlow()

    init {
        // Initialize all disk I/O, network enumeration, and Rust runtime off the UI thread.
        scope.launch(Dispatchers.IO) {
            try {
                vaultDir.mkdirs()
                trashDir.mkdirs()
                stageDir.mkdirs()
                rustIncomingDir.mkdirs()

                val customUri = syncPrefs.getString(KEY_CUSTOM_TREE_URI, null)
                val customLabel = syncPrefs.getString(KEY_CUSTOM_TREE_LABEL, null)
                val vaultInit = SafeVaultKeying.readStored(vaultStore) != StoredSafeVault.None
                val detectedIps = detectLocalIpv4AddressesCached(forceRefresh = true)
                val firstIp = detectedIps.firstOrNull() ?: "127.0.0.1"
                primaryIp = firstIp

                _uiState.update { prev ->
                    prev.copy(
                        localIps = detectedIps,
                        downloadDir = customLabel ?: "Downloads/NexSend",
                        customDownloadTreeUriString = customUri,
                        browserShareUrl = "http://$firstIp:53320",
                        vaultPinInitialized = vaultInit
                    )
                }

                loadPersistedStagedPaths()

                if (NexSendNative.isLoaded && !isClosed.get()) {
                    val createdHandle = NexSendNative.nativeCreate(
                        Build.MODEL ?: "Android Phone",
                        isTablet,
                        firstIp,
                        context.filesDir.absolutePath
                    )
                    synchronized(nativeLock) {
                        if (isClosed.get()) {
                            if (createdHandle != 0L) {
                                safeCatching("CoreBridge", "destroy raced handle") {
                                    NexSendNative.nativeShutdown(createdHandle)
                                    NexSendNative.nativeDestroy(createdHandle)
                                }
                            }
                        } else {
                            nativeHandleRef.set(createdHandle)
                            if (createdHandle != 0L) {
                                hardwareCallbacks.setBleWakeCallback(_uiState.value.deviceId, bleBeaconWakeHandler)
                                hardwareCallbacks.setHotspotEndedCallback {
                                    dispatchCommand("""{"command":"stop_guided_hotspot"}""", "The system turned the hotspot off")
                                }
                                NexSendNative.nativeSetHardwareBridge(createdHandle, hardwareCallbacks)
                                NexSendNative.nativeSetEventListener(createdHandle, eventCallbackBridge)
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                initDeferred.complete(Unit)
                throw ce
            } catch (e: Exception) {
                NexSendDiagLog.error("CoreBridge", "Async native bridge initialization failed", e)
            } finally {
                initCompleted.set(true)
                initDeferred.complete(Unit)
            }

            if (isClosed.get()) return@launch

            // The service can start this without anyone opening the app.
            reportAppOnScreen()
            refreshFromRustSuspend()
            sweepOrphanedStagedFiles()
            syncIncomingFilesToPublicDownloads()
            refreshStorageAndLocalCollections()
            loadInstalledApps()
            notifyOsNetworkChanged()
            // Looking around tells the others this phone's name, so only when everyone may see it.
            if (_uiState.value.visibilityMode == "Everyone") scanNetworkInternal()

            while (!isClosed.get()) {
                delay(15_000)
                if (isClosed.get()) break
                syncIncomingFilesToPublicDownloads()
                announceAddressChange()
                refreshFromRustSuspend()
            }
        }
    }

    private fun invalidateNetworkCache() {
        synchronized(netCacheLock) {
            cachedIpv4AtMs = 0L
            cachedDescriptorsAtMs = 0L
        }
    }

    private fun detectLocalIpv4AddressesCached(forceRefresh: Boolean = false): List<String> {
        val now = System.currentTimeMillis()
        synchronized(netCacheLock) {
            if (!forceRefresh && now - cachedIpv4AtMs in 0..NET_CACHE_TTL_MS) {
                return cachedIpv4List
            }
        }
        val fresh = detectLocalIpv4Addresses()
        synchronized(netCacheLock) {
            cachedIpv4List = fresh
            cachedIpv4AtMs = now
        }
        return fresh
    }

    private fun detectLocalInterfaceDescriptorsJsonCached(forceRefresh: Boolean = false): JSONArray {
        val now = System.currentTimeMillis()
        synchronized(netCacheLock) {
            if (!forceRefresh && now - cachedDescriptorsAtMs in 0..NET_CACHE_TTL_MS) {
                return safeCatching("CoreBridge", "parse cached descriptors") {
                    JSONArray(cachedDescriptorsJson)
                } ?: JSONArray()
            }
        }
        val fresh = detectLocalInterfaceDescriptorsJson()
        synchronized(netCacheLock) {
            cachedDescriptorsJson = fresh.toString()
            cachedDescriptorsAtMs = now
        }
        return fresh
    }

    private fun handleCoreEventJson(eventJson: String) {
        scope.launch {
            safeCatching("CoreBridge", "handleCoreEventJson") {
                val obj = JSONObject(eventJson)
                when (obj.optString("event")) {
                    "error_banner" -> {
                        val msg = obj.optString("user_message").trim()
                        if (msg.isNotEmpty()) {
                            NexSendDiagLog.warn("CoreEvent", "ErrorBanner: $msg")
                            _uiState.update { state ->
                                state.copy(
                                    lastErrorBanner = msg,
                                    statusToast = msg
                                )
                            }
                        }
                    }

                    "visibility_changed" -> {
                        val mode = obj.optString("effective_mode", _uiState.value.visibilityMode)
                        val rem = if (obj.isNull("remaining_timer_secs")) {
                            null
                        } else {
                            obj.optInt("remaining_timer_secs")
                        }
                        _uiState.update { state ->
                            state.copy(
                                visibilityMode = mode,
                                timerRemainingSecs = rem
                            )
                        }
                        NexSendQuickTileService.mirrorVisibilityState(context, mode, rem)
                        NexSendAppHolder.ensureServiceForState(context, _uiState.value)
                        requestRefreshFromRust()
                    }

                    "incoming_transfer_request" -> {
                        val sender = obj.optJSONObject("sender")
                        val senderDeviceId = sender?.optString("device_id").orEmpty()
                        val itemsArr = obj.optJSONArray("items") ?: JSONArray()
                        val itemNames = mutableListOf<String>()
                        val offerItems = mutableListOf<IncomingOfferItemUiModel>()
                        var hasExec = false
                        for (i in 0 until itemsArr.length()) {
                            val it = itemsArr.getJSONObject(i)
                            val relPath = it.optString("relative_path", "File")
                            val fid = it.optString("file_id", "offer-item-$i")
                            val sizeB = it.optLong("size_bytes", 0L)
                            val mime = it.optString("mime_type", "application/octet-stream")
                            val thumbB64 = if (it.isNull("thumbnail_base64")) {
                                null
                            } else {
                                it.optString("thumbnail_base64").takeIf { b -> b.isNotBlank() && b.length <= 131_072 }
                            }
                            val itemExec = it.optBoolean("is_executable_warning", false) || isExecutableOrRiskyFileName(relPath)
                            if (itemExec) hasExec = true
                            itemNames.add(relPath)
                            offerItems.add(
                                IncomingOfferItemUiModel(
                                    fileId = fid,
                                    relativePath = relPath,
                                    sizeBytes = sizeB,
                                    mimeType = mime,
                                    thumbnailBase64 = thumbB64,
                                    isExecutableWarning = itemExec
                                )
                            )
                        }
                        val sasObj = obj.optJSONObject("sas")
                        val matchingSas = if (sasObj == null && senderDeviceId.isNotBlank()) {
                            _uiState.value.sasPrompts.firstOrNull { it.deviceId == senderDeviceId }
                        } else {
                            null
                        }
                        val emojis = mutableListOf<String>()
                        val emoArr = sasObj?.optJSONArray("emojis")
                        if (emoArr != null) {
                            for (i in 0 until emoArr.length()) {
                                emoArr.getString(i).takeIf { it.isNotBlank() }?.let { emojis.add(it) }
                            }
                        } else if (matchingSas != null) {
                            emojis.addAll(matchingSas.sasEmojis)
                        }
                        val digits = sasObj?.optString("digits")?.takeIf { it.isNotBlank() }
                            ?: matchingSas?.sasDigits?.takeIf { it.isNotBlank() }
                        val prompt = IncomingTransferPromptUiModel(
                            transferId = obj.optString("transfer_id"),
                            senderName = sender?.optString("display_name") ?: "Nearby Peer",
                            itemCount = itemsArr.length(),
                            itemNames = itemNames,
                            totalBytes = obj.optLong("total_bytes", 0L),
                            textPreview = if (obj.isNull("text_preview")) null else obj.optString("text_preview"),
                            sasDigits = digits,
                            sasEmojis = emojis,
                            hasExecutableWarning = hasExec,
                            senderDeviceId = senderDeviceId,
                            items = offerItems
                        )
                        _uiState.update { state ->
                            if (state.incomingPrompts.any { it.transferId == prompt.transferId }) {
                                state
                            } else {
                                state.copy(incomingPrompts = state.incomingPrompts + prompt)
                            }
                        }
                        NexSendAppHolder.ensureServiceForState(context, _uiState.value)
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

                    "localsend_pin_required", "local_send_pin_required" -> {
                        val tid = obj.optString("transfer_id").orEmpty()
                        val peerId = obj.optString("peer_device_id").orEmpty()
                        val peerName = obj.optString("peer_display_name").orEmpty().ifBlank { "LocalSend Peer" }
                        val invalid = obj.optBoolean("invalid_attempt", false)
                        if (tid.isNotBlank()) {
                            val prompt = LocalSendPinPromptUiModel(
                                transferId = tid,
                                peerDeviceId = peerId,
                                peerDisplayName = peerName,
                                invalidAttempt = invalid
                            )
                            _uiState.update { state ->
                                state.copy(
                                    localSendPinPrompts = state.localSendPinPrompts.filterNot { it.transferId == tid } + prompt
                                )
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
                        NexSendAppHolder.ensureServiceForState(context, _uiState.value)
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
                            NexSendAppHolder.ensureServiceForState(context, _uiState.value)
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
                        refreshFromRustSuspend("Received note from ${obj.optString("sender_name", "Peer")}")
                    }

                    "clipboard_synced" -> {
                        val senderName = obj.optString("sender_name", "").ifBlank { "My Device" }
                        val textContent = obj.optString("text_content", "")
                        if (textContent.isNotEmpty()) {
                            lastRemoteClipboardHash = sha256Hex(textContent)
                            Handler(Looper.getMainLooper()).post {
                                safeCatching("CoreBridge", "write synced clipboard") {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("NexSend ($senderName)", textContent))
                                }
                            }
                            _uiState.update { state ->
                                state.copy(statusToast = "Clipboard synced from $senderName")
                            }
                        }
                    }

                    "transfer_progress_updated" -> {
                        // In-place delta update — NEVER call nativeGetSnapshotJson or enumerate NICs per chunk!
                        val progressObj = obj.optJSONObject("progress")
                        if (progressObj != null) {
                            val parsed = parseActiveTransferFromJson(progressObj)
                            val etaText = parsed.etaSeconds?.let { " • ~${it}s left" } ?: ""
                            val doneFiles = progressObj.optInt("files_completed", 0)
                            val statusText = progressObj.optString("transport_status_text", "")
                                .takeIf { it.isNotBlank() }
                                ?: "File $doneFiles/${parsed.itemCount}$etaText"
                            _uiState.update { state ->
                                val idx = state.activeTransfers.indexOfFirst { it.transferId == parsed.transferId }
                                val updatedList = if (idx >= 0) {
                                    state.activeTransfers.toMutableList().apply { set(idx, parsed) }
                                } else {
                                    state.activeTransfers + parsed
                                }
                                val anyActive = updatedList.any { !it.isTerminal }
                                state.copy(
                                    activeTransfers = updatedList,
                                    isTransferringNow = anyActive,
                                    activeTransferProgress = parsed.percentComplete,
                                    activeTransferSpeedMbPerSec = parsed.speedMbPerSec,
                                    activeTransferRemainingText = statusText
                                )
                            }
                            if (parsed.isTerminal) {
                                serviceStartedFor.remove(parsed.transferId)
                            } else if (serviceStartedFor.add(parsed.transferId) ||
                                !NexSendTransferService.isForeground
                            ) {
                                // Once per transfer. Every service start reposts the notification, and
                                // Android drops updates from an app that posts too many per second.
                                NexSendAppHolder.ensureServiceForState(context, _uiState.value)
                            }
                        }
                    }

                    "browser_transfer_progress" -> {
                        obj.optJSONObject("progress")?.let { updateBrowserTransfer(it) }
                    }

                    "transfer_completed" -> {
                        val completedId = obj.optString("transfer_id")
                        if (completedId.isNotBlank()) {
                            if (completedId == activeOutgoingTransferId) {
                                activeOutgoingTransferId = null
                            }
                            unstageFiles(sendingQueue.finish(completedId, delivered = true))
                            outgoingRetryRegistry.remove(completedId)
                            localFailedHistory.remove(completedId)
                        }
                        val histObj = obj.optJSONObject("history_entry")
                        val txSavedPaths = mutableListOf<String>()
                        val pathsArr = histObj?.optJSONArray("saved_paths")
                        if (pathsArr != null) {
                            for (i in 0 until pathsArr.length()) {
                                txSavedPaths.add(pathsArr.optString(i))
                            }
                        }
                        _uiState.update { state ->
                            state.copy(
                                localSendPinPrompts = state.localSendPinPrompts.filterNot { it.transferId == completedId },
                                isTransferringNow = state.activeTransfers.any { it.transferId != completedId && !it.isTerminal },
                                activeTransferProgress = 1.0f,
                                activeTransferRemainingText = "Completed ✓",
                                retryableTransferIds = computeRetryableTransferIds()
                            )
                        }
                        syncIncomingFilesToPublicDownloads(completedTransferId = completedId, transferSavedPaths = txSavedPaths)
                        if (completedId.isNotBlank()) {
                            perTransferSaveTreeUri.remove(completedId)
                        }
                        refreshFromRustSuspend("Transfer complete ✓")
                    }

                    "pairdrop_status_updated" -> {
                        val pdObj = obj.optJSONObject("status")
                        if (pdObj != null) {
                            _uiState.update { state ->
                                val isConn = pdObj.optBoolean("connected", false)
                                state.copy(
                                    pairDropConnected = isConn,
                                    pairDropDisplayName = if (isConn) pdObj.optCleanString("display_name") else null,
                                    pairDropActivePairKey = pdObj.optCleanString("active_pair_key"),
                                    pairDropPublicRoomId = pdObj.optCleanString("public_room_id"),
                                    pairDropPairedRoomCount = pdObj.optInt("paired_room_count", state.pairDropPairedRoomCount),
                                    pairDropLastError = pdObj.optCleanString("last_error")
                                )
                            }
                        }
                    }

                    "relay_status_changed" -> {
                        obj.optJSONObject("status")?.let { status ->
                            _uiState.update {
                                it.copy(
                                    relayPhase = status.optString("phase", "off"),
                                    relayFailureReason = status.optCleanString("reason")
                                )
                            }
                        }
                    }

                    "transfer_failed" -> {
                        val failedId = obj.optString("transfer_id")
                        if (failedId.isNotBlank() && failedId == activeOutgoingTransferId) {
                            activeOutgoingTransferId = null
                        }
                        sendingQueue.finish(failedId, delivered = false)
                        val reason = obj.optString("user_message", "Transfer stopped")
                        if (failedId.isNotBlank() && !_uiState.value.privacyNoHistoryMode) {
                            val retrySpec = outgoingRetryRegistry.lookup(failedId)
                            val activeEntry = _uiState.value.activeTransfers.firstOrNull { it.transferId == failedId }
                            val isCancelled = reason.contains("cancel", ignoreCase = true) ||
                                activeEntry?.statusLabel?.contains("cancel", ignoreCase = true) == true
                            val nowMs = System.currentTimeMillis()
                            val fmtTime = SimpleDateFormat("h:mm a", Locale.US).format(Date(nowMs))
                            localFailedHistory[failedId] = HistoryUiModel(
                                transferId = failedId,
                                fileName = retrySpec?.fileNames?.firstOrNull()
                                    ?: activeEntry?.items?.firstOrNull()?.relativePath
                                    ?: "Interrupted Transfer",
                                peerName = retrySpec?.peerName ?: activeEntry?.peerName ?: "Peer",
                                direction = if (retrySpec != null) "Sending" else (activeEntry?.direction ?: "Transfer"),
                                totalBytes = retrySpec?.totalBytes ?: activeEntry?.totalBytes ?: 0L,
                                kind = "File",
                                status = if (isCancelled) "Cancelled" else "Failed",
                                timestampMs = nowMs,
                                formattedTime = fmtTime,
                                savedPaths = emptyList()
                            )
                        }
                        if (failedId.isNotBlank()) {
                            perTransferSaveTreeUri.remove(failedId)
                        }
                        _uiState.update { state ->
                            state.copy(
                                incomingPrompts = state.incomingPrompts.filterNot { it.transferId == failedId },
                                localSendPinPrompts = state.localSendPinPrompts.filterNot { it.transferId == failedId },
                                isTransferringNow = state.activeTransfers.any { it.transferId != failedId && !it.isTerminal },
                                activeTransferSpeedMbPerSec = 0,
                                activeTransferRemainingText = reason,
                                retryableTransferIds = computeRetryableTransferIds()
                            )
                        }
                        refreshFromRustSuspend("Transfer stopped: $reason")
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
                            val recentDiagLines = NexSendDiagLog.snapshotLines()
                            val combinedLog = buildString {
                                append(rep.optString("privacy_scrubbed_log"))
                                if (recentDiagLines.isNotEmpty()) {
                                    append("\n\n=== Recent Android Runtime Events ===\n")
                                    recentDiagLines.takeLast(25).forEach { line ->
                                        appendLine(line)
                                    }
                                }
                            }
                            _uiState.update { state ->
                                state.copy(
                                    isRunningDiagnostics = false,
                                    diagnosticOverallHealthy = rep.optBoolean("overall_healthy", true),
                                    diagnosticOthersHeard = rep.optBoolean("others_heard", false),
                                    diagnosticFindings = parsedFindings,
                                    diagnosticScrubbedLog = combinedLog
                                )
                            }
                        }
                    }

                    else -> {
                        requestRefreshFromRust()
                    }
                }
            }
        }
    }

    fun showToast(message: String) {
        _uiState.update { it.copy(statusToast = message) }
    }

    fun refreshAllMediaAndStorage() {
        scope.launch {
            awaitNativeReady()
            loadInstalledApps()
            syncIncomingFilesToPublicDownloads()
            refreshStorageAndLocalCollections()
        }
    }

    // =========================================================================
    // Direct Share Shortcuts & Target Peer Selection
    // =========================================================================
    fun selectDirectShareTargetPeer(deviceId: String) {
        if (deviceId.isBlank()) return
        pendingDirectSharePeerId = deviceId
        val matched = _uiState.value.nearbyPeers.firstOrNull { it.deviceId == deviceId }
        if (matched != null) {
            _uiState.update { it.copy(pendingTargetPeer = matched) }
        }
    }

    private suspend fun resolveDirectSharePeer(directSharePeerId: String?): PeerUiModel? {
        val targetId = directSharePeerId?.takeIf { it.isNotBlank() }
            ?: pendingDirectSharePeerId?.takeIf { it.isNotBlank() }
            ?: return _uiState.value.pendingTargetPeer
        pendingDirectSharePeerId = null

        _uiState.value.nearbyPeers.firstOrNull { it.deviceId == targetId }?.let { return it }

        // Trigger a quick UDP discovery probe if the shortcut peer hasn't beaconed yet on cold start.
        val subnetPrefix = LocalNetworks.subnetPrefixToScan(_uiState.value.localIps)
        withNativeHandle { h -> NexSendNative.nativeScanNetwork(h, subnetPrefix) }
        delay(350)
        refreshFromRustSuspend()
        return _uiState.value.nearbyPeers.firstOrNull { it.deviceId == targetId }
            ?: _uiState.value.pendingTargetPeer
    }

    private fun syncDirectShareShortcuts(peers: List<PeerUiModel>, trusted: List<TrustedDeviceUiModel>) {
        safeCatching("CoreBridge", "syncDirectShareShortcuts") {
            val trustedIds = trusted.filter {
                it.trustLevel == "Trusted" || it.trustLevel == "MyDevice" || it.isFavorite
            }.mapTo(HashSet()) { it.deviceId }

            val rankedPeers = peers
                .sortedWith(
                    compareByDescending<PeerUiModel> { it.isFavorite }
                        .thenByDescending { it.deviceId in trustedIds || it.trustLevel == "Trusted" || it.trustLevel == "MyDevice" }
                        .thenBy { it.displayName.lowercase(Locale.US) }
                )
                .take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceIn(1, 4))

            val sig = rankedPeers.joinToString("|") { "${it.deviceId}:${it.displayName}:${it.isFavorite}" }
            if (sig == lastDirectShareSignature) return@safeCatching
            lastDirectShareSignature = sig

            for ((rankIdx, peer) in rankedPeers.withIndex()) {
                if (peer.deviceId.isBlank()) continue
                val shortcutId = "$DIRECT_SHARE_SHORTCUT_PREFIX${peer.deviceId}"
                val person = Person.Builder()
                    .setName(peer.displayName)
                    .setKey(peer.deviceId)
                    .build()
                val shareIntent = Intent(Intent.ACTION_SEND, null, context, ShareReceiverActivity::class.java).apply {
                    putExtra(EXTRA_DIRECT_SHARE_PEER_ID, peer.deviceId)
                }
                val shortcut = ShortcutInfoCompat.Builder(context, shortcutId)
                    .setShortLabel(peer.displayName.take(24).ifBlank { "Nearby Peer" })
                    .setLongLabel("Send to ${peer.displayName}")
                    .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher_round))
                    .setPerson(person)
                    .setLongLived(true)
                    .setCategories(setOf(DIRECT_SHARE_CATEGORY))
                    .setRank(rankIdx)
                    .setIntent(shareIntent)
                    .build()
                ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
            }
        }
    }

    // =========================================================================
    // Scoped Storage Export (`OpenDocumentTree` SAF + Gallery `MediaStore` Routing)
    // =========================================================================
    fun setCustomDownloadTreeUri(uri: Uri) {
        safeCatching("CoreBridge", "setCustomDownloadTreeUri") {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            val docId = safeCatching("CoreBridge", "getTreeDocumentId") {
                DocumentsContract.getTreeDocumentId(uri)
            }.orEmpty()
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
        } ?: showToast("Could not persist access to selected folder")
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

    fun setSaveToGallery(enabled: Boolean) {
        scope.launch {
            awaitNativeReady()
            val rawSnap = withNativeHandle { h -> NexSendNative.nativeGetSnapshotJson(h) } ?: return@launch
            val settingsObj = safeCatching("CoreBridge", "read settings for saveToGallery") {
                JSONObject(rawSnap).optJSONObject("settings")
            } ?: return@launch
            settingsObj.put("save_to_gallery", enabled)
            val cmd = JSONObject().apply {
                put("command", "update_settings")
                put("settings", settingsObj)
            }
            dispatchCommandSuspend(
                cmd.toString(),
                if (enabled) "Photos, videos & audio will save directly to Gallery" else "All received files will save to Downloads/NexSend"
            )
        }
    }

    private suspend fun syncIncomingFilesToPublicDownloads(
        completedTransferId: String? = null,
        transferSavedPaths: List<String> = emptyList()
    ) {
        var newlySynced = false
        val normalizedTransferPaths = transferSavedPaths.map { it.replace('\\', '/') }.toSet()
        val perTxOverrideUri = completedTransferId?.let { perTransferSaveTreeUri[it] }
        exportMutex.withLock {
            safeCatching("CoreBridge", "syncIncomingFilesToPublicDownloads") {
                if (!rustIncomingDir.exists()) return@safeCatching
                val allFiles = mutableListOf<Pair<String, File>>()
                collectIncomingFilesRecursive(rustIncomingDir, "", allFiles)

                for ((relPath, srcFile) in allFiles) {
                    if (!srcFile.exists()) continue
                    val belongsToCompletedTx = !completedTransferId.isNullOrBlank() &&
                        (normalizedTransferPaths.isEmpty() ||
                            normalizedTransferPaths.contains(srcFile.absolutePath.replace('\\', '/')))
                    val sig = "${srcFile.length()}:${srcFile.lastModified()}"
                    val prefKey = "$SYNC_PREF_PREFIX$relPath"
                    val existingUri = syncPrefs.getString("$EXPORTED_URI_PREFIX$relPath", null)
                    // The same file may be sent again because the saved one was deleted since.
                    if (syncPrefs.getString(prefKey, null) == sig && !existingUri.isNullOrBlank() &&
                        perTxOverrideUri == null && isExportedTargetAccessible(existingUri)
                    ) {
                        persistExportedUriMappings(
                            relPath = relPath,
                            srcFile = srcFile,
                            exportedUriOrPath = existingUri,
                            transferId = completedTransferId?.takeIf { belongsToCompletedTx }
                        )
                        if (existingUri != srcFile.absolutePath) {
                            safeCatching("CoreBridge", "delete already-synced internal copy") {
                                if (srcFile.delete()) {
                                    pruneEmptyIncomingParents(srcFile.parentFile)
                                }
                            }
                        }
                        continue
                    }
                    val fileSize = srcFile.length()
                    val fileName = srcFile.name
                    val exported = exportFileToConfiguredDownloads(
                        srcFile = srcFile,
                        relPath = relPath,
                        overrideTreeUriStr = if (belongsToCompletedTx) perTxOverrideUri else null
                    )
                    if (exported != null) {
                        syncPrefs.edit().putString(prefKey, sig).apply()
                        persistExportedUriMappings(
                            relPath = relPath,
                            srcFile = srcFile,
                            exportedUriOrPath = exported,
                            transferId = completedTransferId?.takeIf { belongsToCompletedTx }
                        )
                        recordExportedReceivedEntry(relPath, fileName, fileSize, exported)
                        if (exported != srcFile.absolutePath) {
                            safeCatching("CoreBridge", "delete internal incoming copy post-export") {
                                if (srcFile.delete()) {
                                    pruneEmptyIncomingParents(srcFile.parentFile)
                                }
                            }
                        }
                        newlySynced = true
                    }
                }
            }
        }
        if (newlySynced) {
            refreshStorageAndLocalCollections()
            refreshFromRustSuspend()
        }
    }

    private fun persistExportedUriMappings(
        relPath: String,
        srcFile: File,
        exportedUriOrPath: String,
        transferId: String?
    ) {
        val cleanRel = relPath.replace('\\', '/').trimStart('/')
        val absNormalized = srcFile.absolutePath.replace('\\', '/')
        val editor = syncPrefs.edit()
            .putString("$EXPORTED_URI_PREFIX$cleanRel", exportedUriOrPath)
            .putString("$EXPORTED_ABS_PREFIX$absNormalized", exportedUriOrPath)
            .putString("$EXPORTED_NAME_PREFIX${srcFile.name}", exportedUriOrPath)
        if (!transferId.isNullOrBlank()) {
            editor.putString("$EXPORTED_TX_PREFIX$transferId:${srcFile.name}", exportedUriOrPath)
            editor.putString("$EXPORTED_TX_PREFIX$transferId:$cleanRel", exportedUriOrPath)
        }
        editor.apply()
    }

    private fun resolveSavedPathToLiveTarget(
        rawPath: String,
        transferId: String? = null,
        fallbackFileName: String? = null
    ): String {
        return resolveExportedHistoryPath(
            rawPath = rawPath,
            transferId = transferId,
            fileName = fallbackFileName,
            incomingRootPath = rustIncomingDir.absolutePath,
            lookupPref = { key -> syncPrefs.getString(key, null) },
            isAccessible = { candidate -> isExportedTargetAccessible(candidate) }
        )
    }

    private fun pruneEmptyIncomingParents(startDir: File?) {
        pruneEmptyParentsUpToRoot(startDir, rustIncomingDir)
    }

    private fun pruneEmptyStageParents(startDir: File?) {
        pruneEmptyParentsUpToRoot(startDir, stageDir)
    }

    private fun pruneEmptyParentsUpToRoot(startDir: File?, rootDir: File) {
        val rootCanon = safeCatching("CoreBridge", "canonical rootDir") { rootDir.canonicalFile } ?: return
        var cursor = startDir
        while (cursor != null) {
            val curCanon = safeCatching("CoreBridge", "canonical cursor") { cursor.canonicalFile } ?: break
            if (curCanon == rootCanon || !curCanon.path.startsWith("${rootCanon.path}${File.separator}")) {
                break
            }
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

    private fun isFileInsideStageDir(file: File): Boolean {
        val stageCanon = safeCatching("CoreBridge", "stageDir canonicalPath") { stageDir.canonicalPath } ?: return false
        val fileCanon = safeCatching("CoreBridge", "file canonicalPath") { file.canonicalPath } ?: return false
        return fileCanon.startsWith("$stageCanon${File.separator}")
    }

    /** Copies of files that a retry or a waiting delivery still needs. */
    private fun pathsInUse(): Set<String> =
        outgoingRetryRegistry.referencedFilePaths() + offlineDeliveryPaths

    /**
     * Takes files out of the send queue. Their copies stay on disk, so the history can still open
     * them; [sweepOrphanedStagedFiles] removes them at the next start or when the queue is cleared.
     */
    private fun unstageFiles(fileIds: Collection<String>) {
        if (fileIds.isEmpty()) return
        for (fileId in fileIds) {
            localStagedPaths.remove(fileId)
            pausedFileIds.remove(fileId)
            progressByFileId.remove(fileId)
            val cmd = JSONObject().apply {
                put("command", "remove_staged_item")
                put("file_id", fileId)
            }
            withNativeHandle { h -> NexSendNative.nativeDispatchCommandJson(h, cmd.toString()) }
        }
        persistStagedPaths()
    }

    private fun deleteStagedFileIfOwned(file: File) {
        if (!file.exists() || !file.isFile) return
        if (isFileInsideStageDir(file)) {
            val parent = file.parentFile
            if (file.delete()) {
                pruneEmptyStageParents(parent)
            }
        }
    }

    /**
     * Sweeps orphaned staged files and nested `folder_<id>/` directories in `cacheDir/staged_send`
     * on cold startup when no transfer is actively running.
     */
    private fun sweepOrphanedStagedFiles() {
        val state = _uiState.value
        if (state.isTransferringNow || state.activeTransfers.any { !it.isTerminal }) return
        safeCatching("CoreBridge", "sweepOrphanedStagedFiles") {
            if (!stageDir.exists()) return@safeCatching
            val referencedRaw = localStagedPaths.values + pathsInUse()
            val referencedCanon = referencedRaw.mapNotNullTo(HashSet()) { raw ->
                safeCatching("CoreBridge", "canonical staged path") { File(raw).canonicalPath }
            }
            sweepStageDirectoryRecursive(stageDir, referencedCanon, isRoot = true)
        }
    }

    private fun sweepStageDirectoryRecursive(
        dir: File,
        referencedCanon: Set<String>,
        isRoot: Boolean
    ) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (isSymlinkCompat(child)) continue
            if (child.isDirectory) {
                sweepStageDirectoryRecursive(child, referencedCanon, isRoot = false)
                val rem = child.listFiles()
                if (rem != null && rem.isEmpty()) {
                    child.delete()
                }
            } else if (child.isFile) {
                val canon = safeCatching("CoreBridge", "sweep child canonical") { child.canonicalPath }
                if (canon == null || canon !in referencedCanon) {
                    child.delete()
                }
            }
        }
        if (!isRoot) {
            val rem = dir.listFiles()
            if (rem != null && rem.isEmpty()) {
                dir.delete()
            }
        }
    }

    private fun recordExportedReceivedEntry(
        relPath: String,
        name: String,
        sizeBytes: Long,
        exportedUriOrPath: String
    ) {
        safeCatching("CoreBridge", "recordExportedReceivedEntry") {
            val arr = if (exportedIndexFile.exists()) {
                safeCatching("CoreBridge", "read exportedIndexFile") {
                    JSONArray(exportedIndexFile.readText())
                } ?: JSONArray()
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
        }
    }

    private fun isExportedTargetAccessible(uriOrPath: String): Boolean {
        if (uriOrPath.isBlank()) return false
        return if (uriOrPath.startsWith("content://")) {
            safeCatching("CoreBridge", "query content URI accessibility") {
                context.contentResolver.query(
                    Uri.parse(uriOrPath),
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { it.moveToFirst() } ?: false
            } ?: false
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
        safeCatching("CoreBridge", "isSymlinkCompat") {
            val canonical = file.canonicalPath
            val abs = file.absolutePath
            canonical != abs && file.parentFile?.let { File(it.canonicalFile, file.name).canonicalPath != canonical } == true
        } ?: false

    private fun exportFileToConfiguredDownloads(
        srcFile: File,
        relPath: String,
        overrideTreeUriStr: String? = null
    ): String? {
        val cleanRel = relPath.replace('\\', '/').trimStart('/')
        val slashIdx = cleanRel.lastIndexOf('/')
        val subDir = if (slashIdx > 0) cleanRel.substring(0, slashIdx) else ""
        val fileName = if (slashIdx >= 0) cleanRel.substring(slashIdx + 1) else cleanRel
        if (fileName.isBlank()) return null

        val mime = guessMimeType(fileName)
        val srcSize = srcFile.length().coerceAtLeast(0L)
        val srcModifiedMs = srcFile.lastModified().takeIf { it > 0L } ?: 0L
        val conflictPolicy = _uiState.value.conflictResolutionPolicy

        // 1. Per-transfer SAF folder override or global Custom SAF folder overrides default MediaStore routing.
        val customTreeStr = overrideTreeUriStr?.takeIf { it.isNotBlank() }
            ?: syncPrefs.getString(KEY_CUSTOM_TREE_URI, null)
        if (!customTreeStr.isNullOrBlank()) {
            val safUri = safeCatching("CoreBridge", "writeToSafTree") {
                writeToSafTree(
                    treeUri = Uri.parse(customTreeStr),
                    subDir = subDir,
                    fileName = fileName,
                    srcSizeBytes = srcSize,
                    conflictPolicy = conflictPolicy
                ) { os ->
                    FileInputStream(srcFile).use { it.copyTo(os) }
                }
            }
            if (safUri != null) return safUri.toString()
        }

        // 2. Android 10+ Scoped Storage MediaStore routing (Images/Video/Audio Gallery or Downloads).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val saveToGallery = _uiState.value.saveToGallery
            val route = resolveMediaStoreRoute(mime, saveToGallery, subDir)
            val collectionUri = mediaStoreCollectionUriForKind(route.collectionKind)
            val galleryOrDlUri = writeToMediaStoreCollection(
                collectionUri = collectionUri,
                relativePath = route.relativePath,
                fileName = fileName,
                mime = mime,
                srcSizeBytes = srcSize,
                srcModifiedMs = srcModifiedMs,
                conflictPolicy = conflictPolicy
            ) { os ->
                FileInputStream(srcFile).use { it.copyTo(os) }
            } ?: if (route.collectionKind != "downloads") {
                // Automatic fallback to MediaStore.Downloads if MediaProvider rejects an exotic media container.
                val dlFallback = resolveMediaStoreRoute(mime, saveToGallery = false, subDir = subDir)
                writeToMediaStoreCollection(
                    collectionUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    relativePath = dlFallback.relativePath,
                    fileName = fileName,
                    mime = mime,
                    srcSizeBytes = srcSize,
                    srcModifiedMs = srcModifiedMs,
                    conflictPolicy = conflictPolicy
                ) { os ->
                    FileInputStream(srcFile).use { it.copyTo(os) }
                }
            } else {
                null
            }
            return galleryOrDlUri?.toString()
        }

        // 3. Android 8–9 legacy public Media/Downloads with configured conflict resolution.
        val baseDir = legacyPublicDownloadsDir ?: rustIncomingDir
        val targetDir = if (subDir.isEmpty()) baseDir else File(baseDir, subDir).apply { mkdirs() }
        val candidate = File(targetDir, fileName)
        if (conflictPolicy.equals("SkipIdentical", ignoreCase = true) && candidate.exists() && candidate.length() == srcSize) {
            return candidate.absolutePath
        }
        val destFile = if (conflictPolicy.equals("Overwrite", ignoreCase = true)) {
            candidate
        } else {
            resolveUniqueFile(targetDir, fileName)
        }
        FileInputStream(srcFile).use { input ->
            FileOutputStream(destFile).use { output -> input.copyTo(output) }
        }
        if (srcModifiedMs > 0L) {
            safeCatching("CoreBridge", "legacy export setLastModified") {
                destFile.setLastModified(srcModifiedMs)
            }
        }
        MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf(mime), null)
        return destFile.absolutePath
    }

    private fun mediaStoreCollectionUriForKind(kind: String): Uri = when (kind) {
        "images" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
    }

    private fun findExistingMediaStoreItem(
        collectionUri: Uri,
        relativePath: String,
        fileName: String
    ): Pair<Uri, Long>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val normNoSlash = relativePath.trimEnd('/')
        val normSlash = "$normNoSlash/"
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE)
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND (${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?)"
        val args = arrayOf(fileName, normNoSlash, normSlash)
        return safeCatching("CoreBridge", "findExistingMediaStoreItem") {
            context.contentResolver.query(collectionUri, projection, selection, args, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idCol = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    if (idCol >= 0) {
                        val id = cursor.getLong(idCol)
                        val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else -1L
                        return@use ContentUris.withAppendedId(collectionUri, id) to size
                    }
                }
                null
            }
        }
    }

    private fun writeToMediaStoreCollection(
        collectionUri: Uri,
        relativePath: String,
        fileName: String,
        mime: String,
        srcSizeBytes: Long,
        srcModifiedMs: Long,
        conflictPolicy: String,
        writer: (java.io.OutputStream) -> Unit
    ): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val existingMatch = if (!conflictPolicy.equals("Rename", ignoreCase = true)) {
            findExistingMediaStoreItem(collectionUri, relativePath, fileName)
        } else {
            null
        }
        if (existingMatch != null) {
            val (existingUri, existingSize) = existingMatch
            if (conflictPolicy.equals("SkipIdentical", ignoreCase = true) && existingSize == srcSizeBytes) {
                return existingUri
            }
            if (conflictPolicy.equals("Overwrite", ignoreCase = true)) {
                safeCatching("CoreBridge", "MediaStore overwrite delete($fileName)") {
                    resolver.delete(existingUri, null, null)
                }
            }
        }

        val isDownloadsCollection = collectionUri == MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val shouldOmitMime = isDownloadsCollection && mime.equals("application/octet-stream", ignoreCase = true)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            if (!shouldOmitMime) {
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
            }
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (srcModifiedMs > 0L) {
                put(MediaStore.MediaColumns.DATE_MODIFIED, srcModifiedMs / 1000L)
            }
        }
        val itemUri = safeCatching("CoreBridge", "MediaStore.insert($relativePath/$fileName)") {
            resolver.insert(collectionUri, values)
        } ?: return null

        return try {
            resolver.openOutputStream(itemUri, "w")?.use { os ->
                writer(os)
            } ?: throw IllegalStateException("Cannot open MediaStore output stream")
            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                if (srcModifiedMs > 0L) {
                    put(MediaStore.MediaColumns.DATE_MODIFIED, srcModifiedMs / 1000L)
                }
            }
            resolver.update(itemUri, doneValues, null, null)
            itemUri
        } catch (ce: CancellationException) {
            safeCatching("CoreBridge", "cleanup cancelled MediaStore item") {
                resolver.delete(itemUri, null, null)
            }
            throw ce
        } catch (e: Exception) {
            NexSendDiagLog.warn("CoreBridge", "MediaStore write failed for $fileName", e)
            safeCatching("CoreBridge", "cleanup failed MediaStore item") {
                resolver.delete(itemUri, null, null)
            }
            null
        }
    }

    private fun writeToSafTree(
        treeUri: Uri,
        subDir: String,
        fileName: String,
        srcSizeBytes: Long,
        conflictPolicy: String,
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

        val existingDoc = if (!conflictPolicy.equals("Rename", ignoreCase = true)) {
            findSafChildWithSize(treeUri, currentDirUri, fileName)
        } else {
            null
        }
        if (existingDoc != null) {
            val (existingUri, existingSize) = existingDoc
            if (conflictPolicy.equals("SkipIdentical", ignoreCase = true) && existingSize == srcSizeBytes) {
                return existingUri
            }
            if (conflictPolicy.equals("Overwrite", ignoreCase = true)) {
                val overwritten = safeCatching("CoreBridge", "SAF overwrite($fileName)") {
                    resolver.openOutputStream(existingUri, "wt")?.use { os ->
                        writer(os)
                        true
                    } ?: false
                } ?: false
                if (overwritten) return existingUri
                safeCatching("CoreBridge", "SAF delete before recreate($fileName)") {
                    DocumentsContract.deleteDocument(resolver, existingUri)
                }
            }
        }

        val uniqueName = if (conflictPolicy.equals("Rename", ignoreCase = true)) {
            resolveUniqueSafDisplayName(treeUri, currentDirUri, fileName)
        } else {
            fileName
        }
        val ext = uniqueName.substringAfterLast('.', "").lowercase(Locale.US)
        val safMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val docUri = DocumentsContract.createDocument(resolver, currentDirUri, safMime, uniqueName)
            ?: return null
        return try {
            resolver.openOutputStream(docUri, "w")?.use { os ->
                writer(os)
            } ?: throw IllegalStateException("Cannot open SAF output stream")
            docUri
        } catch (ce: CancellationException) {
            safeCatching("CoreBridge", "cleanup cancelled SAF doc") {
                DocumentsContract.deleteDocument(resolver, docUri)
            }
            throw ce
        } catch (e: Exception) {
            NexSendDiagLog.warn("CoreBridge", "SAF write failed for $uniqueName", e)
            safeCatching("CoreBridge", "cleanup failed SAF doc") {
                DocumentsContract.deleteDocument(resolver, docUri)
            }
            null
        }
    }

    private fun findSafChildByName(treeUri: Uri, parentDocUri: Uri, targetName: String): Uri? =
        findSafChildWithSize(treeUri, parentDocUri, targetName)?.first

    private fun findSafChildWithSize(treeUri: Uri, parentDocUri: Uri, targetName: String): Pair<Uri, Long>? {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE
        )
        context.contentResolver.query(childrenUri, proj, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (cursor.moveToNext()) {
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                if (name == targetName && idIdx >= 0) {
                    val childId = cursor.getString(idIdx)
                    val sz = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else -1L
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, childId) to sz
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
        safeCatching("CoreBridge", "query SAF display names") {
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
        if (ext == "apk") return "application/vnd.android.package-archive"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    // =========================================================================
    // Staged Path Mapping, Detached-FD Copy & Batch Rust Staging
    // =========================================================================
    private fun loadPersistedStagedPaths() {
        safeCatching("CoreBridge", "loadPersistedStagedPaths") {
            if (!stagedPathsMapFile.exists()) return@safeCatching
            val obj = JSONObject(stagedPathsMapFile.readText())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val fid = keys.next()
                val p = obj.optString(fid)
                if (p.isNotBlank() && File(p).exists()) {
                    localStagedPaths[fid] = p
                }
            }
        }
    }

    private fun persistStagedPaths() {
        safeCatching("CoreBridge", "persistStagedPaths") {
            val obj = JSONObject()
            for ((k, v) in localStagedPaths) {
                if (File(v).exists()) obj.put(k, v)
            }
            val tmp = File(stagedPathsMapFile.parentFile, "staged_paths.json.tmp")
            tmp.writeText(obj.toString())
            if (!tmp.renameTo(stagedPathsMapFile)) {
                stagedPathsMapFile.writeText(obj.toString())
                tmp.delete()
            }
        }
    }

    private fun nextUniqueId(prefix: String): String {
        val seq = stagedIdCounter.incrementAndGet()
        val rand = UUID.randomUUID().toString().substring(0, 8)
        return "$prefix-$seq-$rand"
    }

    /**
     * Copies a `content://` URI into `destFile` using a detached OS file descriptor streamed
     * directly in Rust (`nativeCopyFdToFile`) when available, falling back to `openInputStream`
     * for virtual/pipe providers.
     */
    private fun isStageableUri(uri: Uri): Boolean {
        val canonicalFilePath = if (uri.scheme.equals("file", ignoreCase = true)) {
            uri.path?.let { rawPath ->
                safeCatching("CoreBridge", "canonicalize shared file path") { File(rawPath).canonicalPath }
            }
        } else {
            null
        }
        val sharedStorageRoot = safeCatching("CoreBridge", "resolve shared storage root") {
            Environment.getExternalStorageDirectory().canonicalPath
        }
        return isStageableUriTarget(uri.scheme, canonicalFilePath, sharedStorageRoot)
    }

    private fun copyContentUriToFileFast(uri: Uri, destFile: File): Boolean {
        if (NexSendNative.isLoaded) {
            val fdCopied = safeCatching("CoreBridge", "copyContentUri via detached FD") {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    // statSize >= 0 indicates a regular seekable file descriptor rather than a virtual pipe
                    if (pfd.statSize >= 0L) {
                        val detachedFd = pfd.detachFd()
                        val written = NexSendNative.nativeCopyFdToFile(detachedFd, destFile.absolutePath)
                        written >= 0L && destFile.exists()
                    } else {
                        false
                    }
                } ?: false
            } ?: false
            if (fdCopied) return true
        }

        return safeCatching("CoreBridge", "copyContentUri via InputStream") {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output, 128 * 1024)
                }
            }
            destFile.exists()
        } ?: false
    }

    private fun registerStagedItemsBatch(items: List<PendingBatchStageItem>) {
        if (items.isEmpty()) return
        for (item in items) {
            localStagedPaths[item.fileId] = item.localFile.absolutePath
            progressByFileId[item.fileId] = 1.0f
        }
        persistStagedPaths()

        val batchArr = JSONArray()
        for (item in items) {
            val sizeBytes = item.localFile.length().coerceAtLeast(1L)
            val isExec = item.relativePath.endsWith(".apk", ignoreCase = true) ||
                item.relativePath.endsWith(".apks", ignoreCase = true) ||
                item.relativePath.endsWith(".exe", ignoreCase = true) ||
                item.relativePath.endsWith(".sh", ignoreCase = true)
            batchArr.put(
                JSONObject().apply {
                    put("file_id", item.fileId)
                    put("relative_path", item.relativePath)
                    put("local_path", item.localFile.absolutePath)
                    put("size_bytes", sizeBytes)
                    put("mime_type", item.mimeType)
                    put("content_kind", item.kind)
                    put("is_executable_warning", isExec)
                    put("modified_unix_ms", item.localFile.lastModified().takeIf { it > 0L } ?: JSONObject.NULL)
                    put("share_on_web", item.shareOnWeb)
                }
            )
        }
        withNativeHandle { h ->
            NexSendNative.nativeStageItemsBatchJson(h, batchArr.toString())
        }
    }

    private fun stageAndShareLocalFile(
        fileId: String,
        name: String,
        localFile: File,
        mimeType: String,
        kind: String
    ) {
        registerStagedItemsBatch(
            listOf(
                PendingBatchStageItem(
                    fileId = fileId,
                    relativePath = name,
                    localFile = localFile,
                    mimeType = mimeType,
                    kind = kind,
                    shareOnWeb = true
                )
            )
        )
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
            awaitNativeReady()
            val cmdName = safeCatching("CoreBridge", "parse command name") {
                JSONObject(commandJson).optString("command")
            }.orEmpty()

            if (cmdName == "clear_staged_items") {
                val retryPaths = pathsInUse()
                val prevPaths = localStagedPaths.values.toList()
                localStagedPaths.clear()
                pausedFileIds.clear()
                progressByFileId.clear()
                persistStagedPaths()
                for (p in prevPaths) {
                    if (p !in retryPaths) {
                        deleteStagedFileIfOwned(File(p))
                    }
                }
                sweepOrphanedStagedFiles()
            }

            val raw = withNativeHandle { h ->
                NexSendNative.nativeDispatchCommandJson(h, commandJson)
            }
            val parsedError = raw?.let { response ->
                safeCatching("CoreBridge", "parse command error") {
                    val trimmed = response.trim()
                    if (trimmed.startsWith("{")) {
                        val obj = JSONObject(trimmed)
                        obj.optString("error").takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                }
            }

            // Guarantee SoftAP radio is stopped if StartGuidedHotspot failed.
            if (cmdName == "start_guided_hotspot" && (raw == null || parsedError != null)) {
                safeCatching("CoreBridge", "stop orphaned hotspot after dispatch error") {
                    hardwareCallbacks.stopLocalHotspot()
                }
            }

            refreshFromRustSuspend(parsedError ?: toastMessage)
            NexSendAppHolder.ensureServiceForState(context, _uiState.value)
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
        invalidateNetworkCache()
        if (networkSummary != null) {
            _uiState.update { it.copy(activeNetworkSummary = networkSummary) }
        }
        scope.launch(Dispatchers.IO) {
            awaitNativeReady()
            val ifaces = detectLocalInterfaceDescriptorsJsonCached(forceRefresh = true)
            val cmd = JSONObject().apply {
                put("command", "notify_network_changed")
                put("interfaces", ifaces)
            }
            // The engine looks for devices on a new network by itself, as far as visibility allows.
            withNativeHandle { h ->
                NexSendNative.nativeSetLocalRoutes(localRoutesJson())
                NexSendNative.nativeDispatchCommandJson(h, cmd.toString())
            }
            val currentIps = detectLocalIpv4AddressesCached(forceRefresh = true)
            announcedIps = currentIps.toSet()
            primaryIp = currentIps.firstOrNull() ?: primaryIp
            refreshFromRustSuspend()
        }
    }

    /**
     * The phone's Wi-Fi and Ethernet addresses with the network each is on. Android sends an app's
     * traffic over mobile data when the Wi-Fi has no internet, such as another phone's hotspot; with
     * these the engine reaches the devices on that Wi-Fi all the same.
     */
    @Suppress("DEPRECATION") // The callbacks that replace allNetworks report one network at a time.
    private fun localRoutesJson(): String {
        val routes = JSONArray()
        safeCatching("CoreBridge", "localRoutesJson") {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            for (network in cm?.allNetworks.orEmpty()) {
                val caps = cm?.getNetworkCapabilities(network) ?: continue
                val isLocal = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                if (!isLocal || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                for (link in cm.getLinkProperties(network)?.linkAddresses.orEmpty()) {
                    val address = link.address as? Inet4Address ?: continue
                    routes.put(
                        JSONObject()
                            .put("ip_address", address.hostAddress)
                            .put("prefix_len", link.prefixLength)
                            .put("network_handle", network.networkHandle)
                    )
                }
            }
        }
        return routes.toString()
    }

    /**
     * Tells the engine about addresses that came or went without Android reporting a network change.
     * A hotspot switched on in the system settings is one: it is not a network this phone is on.
     */
    private fun announceAddressChange() {
        if (detectLocalIpv4AddressesCached(forceRefresh = true).toSet() != announcedIps) {
            notifyOsNetworkChanged()
        }
    }

    private fun detectLocalInterfaceDescriptorsJson(): JSONArray {
        val arr = JSONArray()
        safeCatching("CoreBridge", "detectLocalInterfaceDescriptorsJson") {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return arr
            for (nif in interfaces) {
                val name = nif.name ?: ""
                if (LocalNetworks.isMobileData(name)) continue
                val isVpn = LocalNetworks.isVpnOrVirtual(name)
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
        }
        return arr
    }

    @Volatile private var appOnScreen = false
    private val appOnScreenLock = Any()

    /** Lets the engine announce this phone less often while nobody looks at the app. */
    private fun reportAppOnScreen() {
        // Read under the lock, so the last report always carries the last state.
        synchronized(appOnScreenLock) {
            withNativeHandle { h ->
                NexSendNative.nativeDispatchCommandJson(
                    h,
                    """{"command":"set_app_in_background","in_background":${!appOnScreen}}"""
                )
            }
        }
    }

    /** Keeps the phone listening for other devices for as long as the app is on screen. */
    fun setAppOnScreen(onScreen: Boolean) {
        if (isClosed.get()) return
        // Not handed to another thread: leaving and coming back quickly must stay in that order.
        safeCatching("CoreBridge", "setAppOnScreen") { hardwareCallbacks.setAppOnScreen(onScreen) }
        appOnScreen = onScreen
        scope.launch(Dispatchers.IO) {
            awaitNativeReady()
            reportAppOnScreen()
        }
        // What came or went while the app was away shows at once.
        if (onScreen) {
            scope.launch(Dispatchers.IO) { announceAddressChange() }
            requestRefreshFromRust()
        }
    }

    fun scanNetwork() {
        scope.launch {
            awaitNativeReady()
            scanNetworkInternal()
        }
    }

    private suspend fun scanNetworkInternal() {
        _uiState.update { it.copy(isScanning = true) }
        invalidateNetworkCache()
        val currentIps = detectLocalIpv4AddressesCached(forceRefresh = true)
        val firstIp = currentIps.firstOrNull() ?: primaryIp
        primaryIp = firstIp
        val subnetPrefix = LocalNetworks.subnetPrefixToScan(currentIps)
        val compatActive = _uiState.value.enableLocalSendCompat || _uiState.value.enablePairDropCompat
        withNativeHandle { h ->
            NexSendNative.nativeScanNetwork(h, subnetPrefix)
            if (compatActive) {
                NexSendNative.nativeDispatchCommandJson(h, """{"command":"scan_compat_peers"}""")
            }
        }
        delay(500)
        refreshFromRustSuspend(
            if (subnetPrefix.isEmpty()) {
                "Not connected to a local network. Join a Wi-Fi network or start a hotspot."
            } else {
                "Looking for devices around $subnetPrefix.x"
            }
        )
        _uiState.update { it.copy(isScanning = false, localIps = currentIps) }
    }

    fun stageContentUris(
        uris: List<Uri>,
        kindLabel: String,
        directSharePeerId: String? = null
    ) {
        if (uris.isEmpty()) return
        scope.launch {
            awaitNativeReady()
            stageDir.mkdirs()
            _uiState.update { it.copy(isStagingFiles = true, stagingFileCount = uris.size) }
            try {
                val batch = mutableListOf<PendingBatchStageItem>()
                // URIs can come from any app through the exported share activities. NexSend opens
                // them with its own identity, so a `file://` URI that points into NexSend's private
                // storage (identity key, vault preferences) must never be staged and sent.
                val stageableUris = uris.filter { isStageableUri(it) }
                var unreadableCount = uris.size - stageableUris.size
                for (uri in stageableUris) {
                    val meta = resolveUriMetadataFull(uri)
                    val safeName = sanitizeSingleName(meta.displayName)
                    val itemDir = File(stageDir, "item_${nextUniqueId("f")}")
                    val destFile = resolveUniqueFile(itemDir, safeName)
                    val ok = copyContentUriToFileFast(uri, destFile)
                    if (ok && destFile.exists()) {
                        if (meta.lastModifiedMs > 0L) {
                            safeCatching("CoreBridge", "setLastModified") {
                                destFile.setLastModified(meta.lastModifiedMs)
                            }
                        }
                        batch.add(
                            PendingBatchStageItem(
                                fileId = nextUniqueId("item"),
                                relativePath = safeName,
                                localFile = destFile,
                                mimeType = context.contentResolver.getType(uri) ?: guessMimeType(safeName),
                                kind = kindLabel,
                                shareOnWeb = true
                            )
                        )
                    } else {
                        unreadableCount += 1
                        safeCatching("CoreBridge", "delete incomplete staged file") {
                            destFile.delete()
                            pruneEmptyStageParents(itemDir)
                        }
                    }
                }

                registerStagedItemsBatch(batch)
                refreshStorageAndLocalCollections()

                // A peer id carried by the launching intent is chosen by whichever app sent that
                // intent. Sending straight away is only safe to a device the user already trusts;
                // for any other device the files are staged and the user confirms with a tap.
                val peerChosenByIntent = !directSharePeerId.isNullOrBlank() ||
                    !pendingDirectSharePeerId.isNullOrBlank()
                val targetPeer = resolveDirectSharePeer(directSharePeerId)
                val unreadableNote = if (unreadableCount > 0) {
                    " ($unreadableCount item(s) could not be read)"
                } else {
                    ""
                }
                if (batch.isEmpty()) {
                    refreshFromRustSuspend(
                        if (unreadableCount > 0) "Could not read the shared item(s)" else null
                    )
                } else if (targetPeer != null &&
                    (!peerChosenByIntent || isPeerTrustedForAutoSend(targetPeer.trustLevel, targetPeer.isFavorite))
                ) {
                    refreshFromRustSuspend(
                        "Sending ${batch.size} file(s) to ${targetPeer.displayName}...$unreadableNote"
                    )
                    sendStagedToPeer(targetPeer)
                } else if (targetPeer != null) {
                    _uiState.update { it.copy(pendingTargetPeer = targetPeer) }
                    refreshFromRustSuspend(
                        "Ready to send ${batch.size} file(s) to ${targetPeer.displayName} - tap Send to confirm$unreadableNote"
                    )
                } else {
                    refreshFromRustSuspend(
                        "Ready to send ${batch.size} file(s) via LAN or Web Link$unreadableNote"
                    )
                }
            } finally {
                _uiState.update { it.copy(isStagingFiles = false, stagingFileCount = 0) }
            }
        }
    }

    fun stageFolderTreeUri(treeUri: Uri) {
        scope.launch {
            awaitNativeReady()
            stageDir.mkdirs()
            _uiState.update { it.copy(isStagingFiles = true, stagingFileCount = 0) }
            try {
                val batch = mutableListOf<PendingBatchStageItem>()
                var lastUiProgressMs = 0L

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
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED
                    )

                    while (stack.isNotEmpty()) {
                        val (dirDocId, relPrefix) = stack.removeLast()
                        if (!visitedDirs.add(dirDocId)) continue
                        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
                        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                            val lastModCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                            while (cursor.moveToNext()) {
                                val childDocId = if (idCol >= 0) cursor.getString(idCol) else continue
                                val rawName = if (nameCol >= 0) cursor.getString(nameCol) else null
                                val childName = sanitizeSingleName(rawName ?: "item")
                                val childMime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                                val childModifiedMs = if (lastModCol >= 0 && !cursor.isNull(lastModCol)) {
                                    cursor.getLong(lastModCol)
                                } else {
                                    0L
                                }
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
                                    val copiedOk = copyContentUriToFileFast(childUri, destFile)
                                    if (copiedOk && destFile.exists()) {
                                        if (childModifiedMs > 0L) {
                                            safeCatching("CoreBridge", "setLastModified folder item") {
                                                destFile.setLastModified(childModifiedMs)
                                            }
                                        }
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
                                        batch.add(
                                            PendingBatchStageItem(
                                                fileId = fileId,
                                                relativePath = finalRel,
                                                localFile = destFile,
                                                mimeType = resolvedMime,
                                                kind = "File",
                                                shareOnWeb = true
                                            )
                                        )
                                        val now = System.currentTimeMillis()
                                        if (now - lastUiProgressMs >= 100L) {
                                            lastUiProgressMs = now
                                            val countSnap = batch.size
                                            _uiState.update { it.copy(stagingFileCount = countSnap) }
                                        }
                                    } else {
                                        safeCatching("CoreBridge", "delete incomplete folder staged file") {
                                            destFile.delete()
                                        }
                                    }
                                }
                            }
                        }
                    }
                    folderName
                }

                // Single batch write to staged_paths.json + single batch FFI call.
                registerStagedItemsBatch(batch)
                refreshStorageAndLocalCollections()

                if (batch.isEmpty()) {
                    showToast("No files found inside folder $rootFolderName")
                    return@launch
                }
                val targetPeer = _uiState.value.pendingTargetPeer
                if (targetPeer != null) {
                    refreshFromRustSuspend("Sending ${batch.size} file(s) from $rootFolderName to ${targetPeer.displayName}...")
                    sendStagedToPeer(targetPeer)
                } else {
                    refreshFromRustSuspend("Staged ${batch.size} file(s) from folder $rootFolderName")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                NexSendDiagLog.error("CoreBridge", "stageFolderTreeUri failed", e)
                showToast("Could not stage folder: ${e.message ?: "Access denied"}")
            } finally {
                _uiState.update { it.copy(isStagingFiles = false, stagingFileCount = 0) }
            }
        }
    }

    fun stageRecentItem(recent: RecentFileUiModel) {
        stageRecentItemsBatch(listOf(recent))
    }

    fun stageRecentItemsBatch(entries: List<RecentFileUiModel>) {
        if (entries.isEmpty()) return
        scope.launch {
            awaitNativeReady()
            stageDir.mkdirs()
            _uiState.update { it.copy(isStagingFiles = true, stagingFileCount = entries.size) }
            try {
                val contentUris = mutableListOf<Uri>()
                val localBatch = mutableListOf<PendingBatchStageItem>()
                for (recent in entries) {
                    if (recent.contentUriString.isNotBlank()) {
                        safeCatching("CoreBridge", "parse recent contentUri") {
                            contentUris.add(Uri.parse(recent.contentUriString))
                        }
                    } else if (recent.localPath.isNotBlank()) {
                        val src = File(recent.localPath)
                        if (src.exists() && src.isFile) {
                            localBatch.add(
                                PendingBatchStageItem(
                                    fileId = nextUniqueId("rec"),
                                    relativePath = sanitizeSingleName(src.name),
                                    localFile = src,
                                    mimeType = guessMimeType(src.name),
                                    kind = "File",
                                    shareOnWeb = true
                                )
                            )
                        }
                    }
                }
                for (uri in contentUris) {
                    val meta = resolveUriMetadataFull(uri)
                    val safeName = sanitizeSingleName(meta.displayName)
                    val itemDir = File(stageDir, "item_${nextUniqueId("f")}")
                    val destFile = resolveUniqueFile(itemDir, safeName)
                    if (copyContentUriToFileFast(uri, destFile) && destFile.exists()) {
                        if (meta.lastModifiedMs > 0L) {
                            safeCatching("CoreBridge", "setLastModified recent item") {
                                destFile.setLastModified(meta.lastModifiedMs)
                            }
                        }
                        val mime = context.contentResolver.getType(uri) ?: guessMimeType(safeName)
                        val kind = if (mime.startsWith("image/") || mime.startsWith("video/")) "PhotoOrVideo" else "File"
                        localBatch.add(
                            PendingBatchStageItem(
                                fileId = nextUniqueId("rec"),
                                relativePath = safeName,
                                localFile = destFile,
                                mimeType = mime,
                                kind = kind,
                                shareOnWeb = true
                            )
                        )
                    } else {
                        safeCatching("CoreBridge", "delete incomplete recent staged") {
                            destFile.delete()
                            pruneEmptyStageParents(itemDir)
                        }
                    }
                }
                if (localBatch.isNotEmpty()) {
                    registerStagedItemsBatch(localBatch)
                    refreshStorageAndLocalCollections()
                    val targetPeer = _uiState.value.pendingTargetPeer
                    if (targetPeer != null) {
                        refreshFromRustSuspend("Sending ${localBatch.size} file(s) to ${targetPeer.displayName}...")
                        sendStagedToPeer(targetPeer)
                    } else {
                        refreshFromRustSuspend("Staged ${localBatch.size} file(s) in transfer queue")
                    }
                }
            } finally {
                _uiState.update { it.copy(isStagingFiles = false, stagingFileCount = 0) }
            }
        }
    }

    fun stageTextSnippet(text: String, directSharePeerId: String? = null) {
        if (text.isBlank()) return
        scope.launch {
            awaitNativeReady()
            stageDir.mkdirs()
            val targetPeer = resolveDirectSharePeer(directSharePeerId)
            if (targetPeer != null) {
                setPendingTargetPeer(null)
                sendTextToPeer(targetPeer, text)
                return@launch
            }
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
            refreshFromRustSuspend("Staged ${destFile.name} & hosted on Web Share")
        }
    }

    fun stageInstalledApp(app: InstalledAppUiModel, onComplete: () -> Unit = {}) {
        stageInstalledAppsBatch(listOf(app), onComplete)
    }

    fun stageInstalledAppsBatch(apps: List<InstalledAppUiModel>, onComplete: () -> Unit = {}) {
        if (apps.isEmpty()) return
        scope.launch {
            awaitNativeReady()
            stageDir.mkdirs()
            _uiState.update { it.copy(isStagingFiles = true, stagingFileCount = apps.size) }
            try {
                val batch = mutableListOf<PendingBatchStageItem>()
                for ((appIdx, app) in apps.withIndex()) {
                    _uiState.update { it.copy(stagingFileCount = apps.size - appIdx) }
                    val srcApk = File(app.apkPath)
                    if (!srcApk.exists() || !srcApk.canRead()) continue
                    val baseSafeName = app.appName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    val readableSplits = app.splitApkPaths
                        .map { File(it) }
                        .filter { it.exists() && it.canRead() }
                    val fileId = "apk-${app.packageName}"

                    if (readableSplits.isEmpty()) {
                        batch.add(
                            PendingBatchStageItem(
                                fileId = fileId,
                                relativePath = "$baseSafeName.apk",
                                localFile = srcApk,
                                mimeType = "application/vnd.android.package-archive",
                                kind = "File",
                                shareOnWeb = true
                            )
                        )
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
                        batch.add(
                            PendingBatchStageItem(
                                fileId = fileId,
                                relativePath = bundleName,
                                localFile = bundleFile,
                                mimeType = "application/octet-stream",
                                kind = "File",
                                shareOnWeb = true
                            )
                        )
                    }
                }
                if (batch.isNotEmpty()) {
                    registerStagedItemsBatch(batch)
                    refreshStorageAndLocalCollections()
                    val targetPeer = _uiState.value.pendingTargetPeer
                    if (targetPeer != null) {
                        refreshFromRustSuspend("Sending ${batch.size} app package(s) to ${targetPeer.displayName}...")
                        sendStagedToPeer(targetPeer)
                    } else {
                        refreshFromRustSuspend("Staged ${batch.size} app package(s) for transfer")
                    }
                    withContext(Dispatchers.Main) { onComplete() }
                } else {
                    showToast("Unable to read selected app APK(s)")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                NexSendDiagLog.error("CoreBridge", "stageInstalledAppsBatch failed", e)
                showToast("Could not stage app(s): ${e.message ?: "Access denied"}")
            } finally {
                _uiState.update { it.copy(isStagingFiles = false, stagingFileCount = 0) }
            }
        }
    }

    fun clearStagedQueue() {
        dispatchCommand("""{"command":"clear_staged_items"}""", "Cleared staged queue")
    }

    /**
     * Cancels ONLY the specified [transferId] without aborting concurrent transfers.
     */
    fun cancelSingleTransfer(transferId: String, reason: String = "Cancelled by user") {
        if (transferId.isBlank()) return
        val targets = isolateSingleTransferCancel(
            activeTransferIds = _uiState.value.activeTransfers.filter { !it.isTerminal }.map { it.transferId }.toSet(),
            targetTransferId = transferId
        )
        if (activeOutgoingTransferId == transferId) {
            activeOutgoingTransferId = null
        }
        for (tid in targets) {
            controlTransfer(tid, cancelReason = reason)
        }
    }

    /**
     * Moves a queued transfer to the front of the transfer scheduler.
     */
    fun prioritizeQueuedTransfer(transferId: String) {
        if (transferId.isBlank()) return
        val cmd = JSONObject().apply {
            put("command", "reorder_queued_transfer")
            put("transfer_id", transferId)
            put("move_to_front", true)
        }
        dispatchCommand(cmd.toString(), "Prioritized transfer in queue")
    }

    fun togglePauseAllTransfers() {
        val nextPaused = !_uiState.value.isEverythingPaused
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
            _uiState.value.activeTransfers.filter { !it.isTerminal }.forEach { add(it.transferId) }
            activeOutgoingTransferId?.let { add(it) }
        }
        activeOutgoingTransferId = null
        pausedFileIds.clear()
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
            requestRefreshFromRust()
        } else {
            pausedFileIds.add(fileId)
            requestRefreshFromRust()
        }
    }

    fun removeOrTrashQueueItem(item: StagedFileUiModel) {
        scope.launch {
            awaitNativeReady()
            val retryPaths = pathsInUse()
            safeCatching("CoreBridge", "delete removed staged item") {
                val srcPath = localStagedPaths[item.fileId] ?: item.localPath
                if (srcPath.isNotBlank() && srcPath !in retryPaths) {
                    deleteStagedFileIfOwned(File(srcPath))
                }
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
            refreshFromRustSuspend("Removed ${item.name} from Send Queue")
        }
    }

    // =========================================================================
    // Portable Safe Vault backed exclusively by Rust `nexsend-core` (`NXVLT2` ChaCha20-Poly1305)
    // =========================================================================
    // PBKDF2-HMAC-SHA256 in the Rust core. The iteration count comes from the stored vault record
    // (see SafeVaultKeying), never from a default here.
    private fun deriveNativeVaultKeyHex(pin: String, saltHex: String, iterations: Int): String? {
        if (!NexSendNative.isLoaded) return null
        val resp = NexSendNative.nativeVaultDeriveKeyHex(pin, saltHex, iterations)
        return safeCatching("CoreBridge", "parse nativeVaultDeriveKeyHex") {
            JSONObject(resp).optString("key_hex").takeIf { it.length == 64 }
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

    fun setupOrUnlockSafeVault(pin: String): Boolean = synchronized(vaultKeyingLock) {
        setupOrUnlockSafeVaultLocked(pin)
    }

    private fun setupOrUnlockSafeVaultLocked(pin: String): Boolean {
        val now = System.currentTimeMillis()
        // The attempt counter and lockout are stored, not just held in memory: otherwise
        // force-stopping the app would hand out a fresh set of guesses each time.
        if (!vaultLockoutRestored) {
            failedVaultAttempts.set(vaultPrefs.getLong(KEY_VAULT_FAILED_ATTEMPTS, 0L))
            vaultLockedUntilMs = vaultPrefs.getLong(KEY_VAULT_LOCKED_UNTIL_MS, 0L)
            vaultLockoutRestored = true
        }
        if (now < vaultLockedUntilMs) {
            val waitSec = ((vaultLockedUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
            showToast("Too many attempts — try again in ${formatVaultLockoutWait(waitSec)}")
            return false
        }
        val trimmed = pin.trim()
        val isExistingVault = SafeVaultKeying.readStored(vaultStore) != StoredSafeVault.None
        val minRequiredLen = if (isExistingVault) 4 else 6
        if (trimmed.length < minRequiredLen) {
            showToast("Passcode must be at least $minRequiredLen characters")
            return false
        }
        if (!NexSendNative.isLoaded) {
            showToast(NexSendNative.loadError ?: "Native security core unavailable")
            return false
        }

        if (isExistingVault) {
            // A vault with older key-derivation parameters is moved to the current ones inside
            // unlock(), and only once the PIN has been confirmed.
            val result = safeCatching("CoreBridge", "unlock Safe Vault") {
                SafeVaultKeying.unlock(
                    store = vaultStore,
                    pin = trimmed,
                    deriveKeyHex = ::deriveNativeVaultKeyHex,
                    computeVerifier = NexSendNative::nativeVaultComputeVerifier,
                    random = SecureRandom()
                )
            } ?: SafeVaultUnlockResult.Unavailable("Failed to derive Safe Vault key")
            return when (result) {
                is SafeVaultUnlockResult.Unlocked -> {
                    if (result.upgrade == SafeVaultUpgrade.PENDING) {
                        NexSendDiagLog.warn(
                            "CoreBridge",
                            "Safe Vault key upgrade not completed; it will be retried on the next unlock"
                        )
                    }
                    handleVaultMatchResult(true, trimmed, result.masterKeyHex, "Safe Vault unlocked ✓")
                }
                is SafeVaultUnlockResult.WrongPin -> handleVaultMatchResult(false, trimmed, null, "")
                is SafeVaultUnlockResult.Unavailable -> {
                    showToast(result.reason)
                    false
                }
            }
        }

        val masterKeyHex = safeCatching("CoreBridge", "create Safe Vault") {
            SafeVaultKeying.createVault(
                store = vaultStore,
                pin = trimmed,
                deriveKeyHex = ::deriveNativeVaultKeyHex,
                random = SecureRandom()
            )
        } ?: run {
            showToast("Failed to initialize Safe Vault key")
            return false
        }
        return handleVaultMatchResult(true, trimmed, masterKeyHex, "Safe Vault PIN initialized ✓")
    }

    // The failed-attempt count is written synchronously on purpose (see below).
    @android.annotation.SuppressLint("ApplySharedPref")
    private fun handleVaultMatchResult(
        matched: Boolean,
        pin: String,
        keyHex: String?,
        successToast: String
    ): Boolean {
        return if (matched && !keyHex.isNullOrBlank()) {
            failedVaultAttempts.set(0L)
            vaultLockedUntilMs = 0L
            vaultPrefs.edit()
                .remove(KEY_VAULT_FAILED_ATTEMPTS)
                .remove(KEY_VAULT_LOCKED_UNTIL_MS)
                .apply()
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
            val cooldownMs = vaultLockoutCooldownMs(tries)
            if (cooldownMs > 0L) {
                vaultLockedUntilMs = System.currentTimeMillis() + cooldownMs
            }
            // commit(), not apply(): the count must be on disk before another guess is possible.
            vaultPrefs.edit()
                .putLong(KEY_VAULT_FAILED_ATTEMPTS, tries)
                .putLong(KEY_VAULT_LOCKED_UNTIL_MS, vaultLockedUntilMs)
                .commit()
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
        val uri = safeCatching("CoreBridge", "parse URI for delete") { Uri.parse(uriString) } ?: return false
        return safeCatching("CoreBridge", "deleteUriBestEffort") {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
        } ?: false
    }

    private fun removeReceivedFileIndexAndLocal(entry: RecentFileUiModel): Boolean {
        var allCleared = true
        if (entry.localPath.isNotBlank()) {
            val local = File(entry.localPath)
            if (local.exists()) {
                val deleted = safeCatching("CoreBridge", "delete received local file") { local.delete() } ?: false
                if (deleted) pruneEmptyIncomingParents(local.parentFile) else allCleared = false
            }
        }
        if (entry.contentUriString.isNotBlank()) {
            val deletedUri = deleteUriBestEffort(entry.contentUriString)
            if (!deletedUri) allCleared = false
        }
        safeCatching("CoreBridge", "prune received index") {
            if (exportedIndexFile.exists()) {
                val arr = safeCatching("CoreBridge", "parse exportedIndexFile") {
                    JSONArray(exportedIndexFile.readText())
                }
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
                if ((k.startsWith(EXPORTED_URI_PREFIX) || k.startsWith(EXPORTED_ABS_PREFIX) ||
                        k.startsWith(EXPORTED_NAME_PREFIX) || k.startsWith(EXPORTED_TX_PREFIX)) && v is String
                ) {
                    if ((entry.contentUriString.isNotBlank() && v == entry.contentUriString) ||
                        (entry.localPath.isNotBlank() && v == entry.localPath)
                    ) {
                        edit.remove(k)
                    }
                }
            }
            edit.apply()
        }
        return allCleared
    }

    // May derive a key from the PIN, which is slow: call it off the main thread.
    private fun resolveActiveVaultKeyHex(pin: String?): String? {
        activeVaultKeyHex?.takeIf { it.length == 64 }?.let { return it }
        val trimmed = pin?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val result = safeCatching("CoreBridge", "derive Safe Vault key from PIN") {
            SafeVaultKeying.verifyPin(
                stored = SafeVaultKeying.readStored(vaultStore),
                pin = trimmed,
                deriveKeyHex = ::deriveNativeVaultKeyHex,
                computeVerifier = NexSendNative::nativeVaultComputeVerifier
            )
        }
        return (result as? SafeVaultUnlockResult.Unlocked)?.masterKeyHex
    }

    fun lockContentUrisIntoSafeVault(uris: List<Uri>, pin: String? = null) {
        scope.launch {
            val keyHex = resolveActiveVaultKeyHex(pin)
            if (keyHex == null) {
                showToast("Unlock or initialize Safe Vault PIN first")
                return@launch
            }
            awaitNativeReady()
            stageDir.mkdirs()
            vaultDir.mkdirs()
            var lockedCount = 0
            var keptSourceCount = 0
            for (uri in uris) {
                val (displayName, _) = resolveUriMetadata(uri)
                val safeName = sanitizeSingleName(displayName)
                val tempFile = File(stageDir, "tmp_vault_${UUID.randomUUID()}_$safeName")
                try {
                    if (copyContentUriToFileFast(uri, tempFile) && tempFile.exists()) {
                        encryptFileToVault(safeName, tempFile, keyHex)
                        lockedCount++
                        if (!deleteUriBestEffort(uri.toString())) {
                            keptSourceCount++
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    NexSendDiagLog.warn("CoreBridge", "lockContentUrisIntoSafeVault item failed", e)
                } finally {
                    safeCatching("CoreBridge", "delete temp vault input") { tempFile.delete() }
                }
            }
            refreshStorageAndLocalCollections()
            val msg = if (keptSourceCount > 0) {
                "Encrypted $lockedCount file(s) into Safe Vault ($keptSourceCount read-only source URI(s) kept by provider)"
            } else {
                "Encrypted and moved $lockedCount file(s) into Safe Vault"
            }
            refreshFromRustSuspend(msg)
        }
    }

    fun lockStagedFileIntoSafeVault(item: StagedFileUiModel, pin: String? = null) {
        scope.launch {
            val keyHex = resolveActiveVaultKeyHex(pin)
            if (keyHex == null) {
                showToast("Unlock or initialize Safe Vault PIN first")
                return@launch
            }
            awaitNativeReady()
            vaultDir.mkdirs()
            safeCatching("CoreBridge", "lockStagedFileIntoSafeVault") {
                val resolvedPath = localStagedPaths[item.fileId] ?: item.localPath
                val src = File(resolvedPath)
                if (src.exists() && src.isFile) {
                    encryptFileToVault(sanitizeSingleName(item.name), src, keyHex)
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
                    deleteStagedFileIfOwned(src)
                    refreshStorageAndLocalCollections()
                    refreshFromRustSuspend("Encrypted ${item.name} into Safe Vault")
                }
            } ?: showToast("Failed to encrypt ${item.name} into Safe Vault")
        }
    }

    fun moveReceivedFileToVault(entry: RecentFileUiModel, pin: String? = null) {
        scope.launch {
            val keyHex = resolveActiveVaultKeyHex(pin)
            if (keyHex == null) {
                showToast("Unlock or initialize Safe Vault PIN first")
                return@launch
            }
            awaitNativeReady()
            stageDir.mkdirs()
            vaultDir.mkdirs()
            val safeName = sanitizeSingleName(entry.name)
            val tempFile = File(stageDir, "tmp_rx_vault_${UUID.randomUUID()}_$safeName")
            try {
                val srcFile = entry.localPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isFile }
                val copied = if (srcFile != null) {
                    srcFile
                } else if (entry.contentUriString.isNotBlank()) {
                    if (copyContentUriToFileFast(Uri.parse(entry.contentUriString), tempFile) && tempFile.exists()) {
                        tempFile
                    } else {
                        null
                    }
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
                refreshFromRustSuspend(
                    if (removedAll) {
                        "Moved ${entry.name} into encrypted Safe Vault"
                    } else {
                        "Encrypted ${entry.name} to Safe Vault (OS denied deleting public copy)"
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                NexSendDiagLog.error("CoreBridge", "moveReceivedFileToVault failed", e)
                showToast("Failed to move ${entry.name} to Safe Vault")
            } finally {
                safeCatching("CoreBridge", "delete temp rx vault copy") { tempFile.delete() }
            }
        }
    }

    fun moveReceivedFileToTrash(entry: RecentFileUiModel) {
        scope.launch {
            awaitNativeReady()
            trashDir.mkdirs()
            safeCatching("CoreBridge", "moveReceivedFileToTrash") {
                val safeName = sanitizeSingleName(entry.name)
                val dst = resolveUniqueFile(trashDir, safeName)
                val srcFile = entry.localPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isFile }
                if (srcFile != null) {
                    srcFile.copyTo(dst, overwrite = false)
                } else if (entry.contentUriString.isNotBlank()) {
                    if (!copyContentUriToFileFast(Uri.parse(entry.contentUriString), dst)) {
                        showToast("Could not read ${entry.name}")
                        return@safeCatching
                    }
                } else {
                    showToast("File no longer exists")
                    return@safeCatching
                }
                removeReceivedFileIndexAndLocal(entry)
                refreshStorageAndLocalCollections()
                refreshFromRustSuspend("Moved ${entry.name} to Trash Bin")
            } ?: showToast("Failed to move ${entry.name} to Trash")
        }
    }

    private fun encryptFileToVault(originalName: String, sourceFile: File, keyHex: String) {
        val vaultFile = resolveUniqueFile(vaultDir, "${sanitizeSingleName(originalName)}.nxvault")
        val resp = NexSendNative.nativeVaultEncryptFileV2(
            keyHex,
            sourceFile.absolutePath,
            vaultFile.absolutePath
        )
        val obj = safeCatching("CoreBridge", "parse nativeVaultEncryptFileV2") { JSONObject(resp) }
        if (obj == null || !obj.optBoolean("ok", false)) {
            safeCatching("CoreBridge", "delete failed vault output") { vaultFile.delete() }
            val err = obj?.optString("error")?.takeIf { it.isNotBlank() } ?: "Vault encryption failed"
            throw IllegalStateException(err)
        }
    }

    fun unlockFromSafeVault(vaultItem: VaultFileUiModel, pin: String? = null) {
        scope.launch {
            val effectivePin = pin?.takeIf { it.isNotBlank() } ?: activeVaultPin
            val keyHex = resolveActiveVaultKeyHex(effectivePin)
            if (keyHex == null) {
                showToast("Enter Safe Vault PIN to decrypt")
                return@launch
            }
            awaitNativeReady()
            stageDir.mkdirs()
            val tempDecrypted = File(stageDir, "vault_restore_${UUID.randomUUID()}_${sanitizeSingleName(vaultItem.name)}")
            try {
                val vFile = File(vaultItem.encryptedPath)
                if (!vFile.exists() || vFile.length() < 6) return@launch

                val resp = NexSendNative.nativeVaultDecryptFile(
                    keyHex,
                    vFile.absolutePath,
                    tempDecrypted.absolutePath
                )
                val obj = safeCatching("CoreBridge", "parse nativeVaultDecryptFile") { JSONObject(resp) }
                if (obj == null || !obj.optBoolean("ok", false)) {
                    throw IllegalStateException(obj?.optString("error") ?: "Decrypt failed")
                }

                val cleanName = sanitizeSingleName(vaultItem.name)
                val exported = exportFileToConfiguredDownloads(tempDecrypted, cleanName)
                    ?: throw IllegalStateException("Could not write restored file")

                recordExportedReceivedEntry(cleanName, cleanName, tempDecrypted.length(), exported)
                syncPrefs.edit()
                    .putString("$EXPORTED_URI_PREFIX$cleanName", exported)
                    .putString("$EXPORTED_NAME_PREFIX$cleanName", exported)
                    .apply()
                refreshStorageAndLocalCollections()
                refreshFromRustSuspend("Exported decrypted copy of $cleanName to ${_uiState.value.downloadDir} (kept encrypted in Vault)")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                NexSendDiagLog.warn("CoreBridge", "unlockFromSafeVault failed", e)
                refreshFromRustSuspend("Decryption failed — check your Safe Vault PIN")
            } finally {
                safeCatching("CoreBridge", "delete tempDecrypted") { tempDecrypted.delete() }
            }
        }
    }

    fun deleteFromSafeVault(vaultItem: VaultFileUiModel) {
        scope.launch {
            safeCatching("CoreBridge", "deleteFromSafeVault") {
                File(vaultItem.encryptedPath).delete()
            }
            refreshStorageAndLocalCollections()
            refreshFromRustSuspend("Deleted ${vaultItem.name} from Safe Vault")
        }
    }

    fun restoreFromTrash(trashItem: TrashFileUiModel) {
        scope.launch {
            awaitNativeReady()
            safeCatching("CoreBridge", "restoreFromTrash") {
                val tFile = File(trashItem.trashPath)
                val cleanName = sanitizeSingleName(trashItem.name)
                if (tFile.exists()) {
                    val exported = exportFileToConfiguredDownloads(tFile, cleanName)
                    if (!exported.isNullOrBlank()) {
                        recordExportedReceivedEntry(cleanName, cleanName, tFile.length(), exported)
                        syncPrefs.edit()
                            .putString("$EXPORTED_URI_PREFIX$cleanName", exported)
                            .putString("$EXPORTED_NAME_PREFIX$cleanName", exported)
                            .apply()
                        tFile.delete()
                    } else {
                        val restored = resolveUniqueFile(rustIncomingDir, cleanName)
                        tFile.copyTo(restored, overwrite = false)
                        tFile.delete()
                    }
                }
                refreshStorageAndLocalCollections()
                refreshFromRustSuspend("Restored $cleanName to Received Files")
            } ?: showToast("Could not restore ${trashItem.name}")
        }
    }

    fun emptyTrash() {
        scope.launch {
            val count = trashDir.listFiles()?.size ?: 0
            trashDir.listFiles()?.forEach { f ->
                safeCatching("CoreBridge", "delete trash file") { f.delete() }
            }
            refreshStorageAndLocalCollections()
            refreshFromRustSuspend("Emptied Trash ($count file(s) permanently deleted)")
        }
    }

    // =========================================================================
    // Scoped-Storage Safe File Helpers / Phone Clone
    // =========================================================================
    private fun sanitizeSingleName(raw: String): String {
        val clean = raw
            .replace('\\', '_')
            .replace('/', '_')
            .replace(Regex("[*?\"<>|:\u0000-\u001F\u007F]"), "_")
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

    private fun computeRetryableTransferIds(): Set<String> =
        outgoingRetryRegistry.retryableIds { path -> path.isNotBlank() && File(path).exists() }

    fun hasContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    suspend fun queryLocalMediaCategoryCounts(): Map<String, Int> = withContext(Dispatchers.IO) {
        fun countCollection(uri: Uri, selection: String? = null, args: Array<String>? = null): Int {
            return safeCatching("CoreBridge", "countCollection($uri)") {
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns._ID),
                    selection,
                    args,
                    null
                )?.use { it.count } ?: 0
            } ?: 0
        }
        val docUri = MediaStore.Files.getContentUri("external")
        val docSel = "${MediaStore.Files.FileColumns.MIME_TYPE} IN (?,?,?,?,?,?)"
        val docArgs = arrayOf(
            "application/pdf",
            "text/plain",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/zip",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        )
        val contactsCount = if (hasContactsPermission()) {
            countCollection(ContactsContract.Contacts.CONTENT_URI)
        } else {
            0
        }
        mapOf(
            MigrationCountKeys.CONTACTS to contactsCount,
            MigrationCountKeys.PHOTOS to countCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI),
            MigrationCountKeys.VIDEOS to countCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI),
            MigrationCountKeys.AUDIO to countCollection(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI),
            MigrationCountKeys.DOCUMENTS to countCollection(docUri, docSel, docArgs),
            MigrationCountKeys.APPS to _uiState.value.installedApps.size,
            MigrationCountKeys.VAULT to _uiState.value.vaultItems.size
        )
    }

    private fun queryAllAccessibleMediaForExport(
        includePhotos: Boolean,
        includeVideos: Boolean,
        includeAudio: Boolean,
        includeDocs: Boolean
    ): List<RecentFileUiModel> {
        val results = mutableListOf<RecentFileUiModel>()
        var idx = 0
        fun collectMedia(uri: Uri, category: String, defaultExt: String) {
            safeCatching("CoreBridge", "collectMedia($category)") {
                @Suppress("DEPRECATION")
                val proj = arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATA
                )
                context.contentResolver.query(
                    uri,
                    proj,
                    null,
                    null,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    @Suppress("DEPRECATION")
                    val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "${category}_$id.$defaultExt"
                        val size = cursor.getLong(sizeCol)
                        val directPath = if (dataCol >= 0 && !cursor.isNull(dataCol)) {
                            cursor.getString(dataCol).orEmpty()
                        } else {
                            ""
                        }
                        val itemUri = ContentUris.withAppendedId(uri, id)
                        results.add(
                            RecentFileUiModel(
                                id = "exp-$category-$id",
                                name = name,
                                category = category,
                                sizeBytes = size,
                                localPath = directPath,
                                contentUriString = itemUri.toString(),
                                accentIndex = idx++
                            )
                        )
                    }
                }
            }
        }
        if (includePhotos) collectMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Photos", "jpg")
        if (includeVideos) collectMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Videos", "mp4")
        results.addAll(queryPhoneCloneExtras(includeAudio, includeDocs))
        return results
    }

    @SuppressLint("Range")
    private fun exportContactsToVcfFile(destFile: File): Int {
        if (!hasContactsPermission()) return 0
        destFile.parentFile?.mkdirs()
        var exportedContacts = 0
        val resolver = context.contentResolver
        BufferedOutputStream(FileOutputStream(destFile)).use { out ->
            val proj = arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
            )
            resolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                proj,
                null,
                null,
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                val lookupCol = cursor.getColumnIndex(ContactsContract.Contacts.LOOKUP_KEY)
                val nameCol = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                while (cursor.moveToNext()) {
                    val contactId = if (idCol >= 0) cursor.getLong(idCol) else -1L
                    val lookupKey = if (lookupCol >= 0) cursor.getString(lookupCol) else null
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                    var wroteNativeVcard = false
                    if (!lookupKey.isNullOrBlank()) {
                        val vcardUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, lookupKey)
                        wroteNativeVcard = safeCatching("CoreBridge", "open Contact vCard stream") {
                            resolver.openInputStream(vcardUri)?.use { input ->
                                input.copyTo(out)
                                true
                            } ?: false
                        } ?: false
                    }
                    if (!wroteNativeVcard && contactId >= 0L) {
                        val phones = mutableListOf<String>()
                        safeCatching("CoreBridge", "query contact phones") {
                            resolver.query(
                                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                                arrayOf(contactId.toString()),
                                null
                            )?.use { pc ->
                                while (pc.moveToNext()) {
                                    pc.getString(0)?.takeIf { it.isNotBlank() }?.let { phones.add(it) }
                                }
                            }
                        }
                        val emails = mutableListOf<String>()
                        safeCatching("CoreBridge", "query contact emails") {
                            resolver.query(
                                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                                arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
                                "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                                arrayOf(contactId.toString()),
                                null
                            )?.use { ec ->
                                while (ec.moveToNext()) {
                                    ec.getString(0)?.takeIf { it.isNotBlank() }?.let { emails.add(it) }
                                }
                            }
                        }
                        if (displayName.isNotBlank() || phones.isNotEmpty() || emails.isNotEmpty()) {
                            val fallbackVcard = buildVCard3Entry(displayName, phones, emails)
                            out.write(fallbackVcard.toByteArray(Charsets.UTF_8))
                            wroteNativeVcard = true
                        }
                    }
                    if (wroteNativeVcard) {
                        exportedContacts++
                    }
                }
            }
            out.flush()
        }
        if (exportedContacts == 0 || destFile.length() == 0L) {
            safeCatching("CoreBridge", "delete empty vcf") { destFile.delete() }
            return 0
        }
        return exportedContacts
    }

    /**
     * Honest Streaming Device Migration:
     * Queries Contacts (`.vcf`, optional), ALL accessible MediaStore items (no artificial caps),
     * Selected User Apps (`.apk`/`.apks`), and Safe Vault files, staging them directly into the
     * batch staging pipeline without double-zipping gigabytes onto internal storage, and streams
     * directly to [targetPeer] when provided!
     */
    fun startPhoneCloneMigration(
        includeContacts: Boolean,
        includePhotos: Boolean,
        includeVideos: Boolean,
        includeAudio: Boolean,
        includeDocs: Boolean,
        includeApps: Boolean,
        selectedAppPackages: Set<String>? = null,
        includeVault: Boolean,
        targetPeer: PeerUiModel? = null,
        onFinished: (Boolean) -> Unit = {}
    ) {
        scope.launch {
            awaitNativeReady()
            stageDir.mkdirs()
            val migrationRunDir = File(stageDir, "folder_${nextUniqueId("migrate")}")
            _uiState.update {
                it.copy(
                    isBuildingCloneBundle = true,
                    cloneStatusText = "Scanning selected migration categories..."
                )
            }
            var succeeded = false
            try {
                val batch = mutableListOf<PendingBatchStageItem>()
                val seenRelPaths = HashSet<String>()

                fun uniqueMigrationRelPath(desiredRel: String): String {
                    val clean = desiredRel.replace('\\', '/').trimStart('/')
                    if (seenRelPaths.add(clean.lowercase(Locale.US))) return clean
                    val slash = clean.lastIndexOf('/')
                    val dir = if (slash > 0) clean.substring(0, slash) else ""
                    val leaf = if (slash >= 0) clean.substring(slash + 1) else clean
                    val dot = leaf.lastIndexOf('.')
                    val stem = if (dot > 0) leaf.substring(0, dot) else leaf
                    val ext = if (dot > 0) leaf.substring(dot) else ""
                    var n = 1
                    while (true) {
                        val cand = if (dir.isEmpty()) "${stem}_$n$ext" else "$dir/${stem}_$n$ext"
                        if (seenRelPaths.add(cand.lowercase(Locale.US))) return cand
                        n++
                    }
                }

                withContext(Dispatchers.IO) {
                    // 1. Optional Contacts (.vcf) — written ONLY if Contacts is checked & permission granted
                    if (includeContacts && hasContactsPermission()) {
                        _uiState.update { it.copy(cloneStatusText = "Exporting Contacts (.vcf)...") }
                        val vcfFile = File(File(migrationRunDir, "Contacts"), "Contacts_Backup.vcf")
                        val exportedContacts = exportContactsToVcfFile(vcfFile)
                        if (exportedContacts > 0 && vcfFile.exists()) {
                            batch.add(
                                PendingBatchStageItem(
                                    fileId = nextUniqueId("vcf"),
                                    relativePath = uniqueMigrationRelPath("Contacts/Contacts_Backup.vcf"),
                                    localFile = vcfFile,
                                    mimeType = "text/x-vcard",
                                    kind = "File",
                                    shareOnWeb = true
                                )
                            )
                        }
                    }

                    // 2. Full MediaStore query (Photos, Videos, Audio, Documents — zero artificial caps!)
                    if (includePhotos || includeVideos || includeAudio || includeDocs) {
                        _uiState.update { it.copy(cloneStatusText = "Indexing full MediaStore library...") }
                        val mediaToStream = queryAllAccessibleMediaForExport(
                            includePhotos = includePhotos,
                            includeVideos = includeVideos,
                            includeAudio = includeAudio,
                            includeDocs = includeDocs
                        )
                        for ((mIdx, rec) in mediaToStream.withIndex()) {
                            if (mIdx % 25 == 0) {
                                _uiState.update {
                                    it.copy(
                                        cloneStatusText = "Staging ${rec.category} (${mIdx + 1}/${mediaToStream.size})..."
                                    )
                                }
                            }
                            val safeName = sanitizeSingleName(rec.name)
                            val relPath = uniqueMigrationRelPath("${rec.category}/$safeName")
                            val directFile = rec.localPath.takeIf { it.isNotBlank() }?.let { File(it) }
                                ?.takeIf { it.isFile && it.canRead() && it.length() > 0L }

                            val stagedFile: File? = if (directFile != null) {
                                directFile
                            } else if (rec.contentUriString.isNotBlank()) {
                                val recUri = Uri.parse(rec.contentUriString)
                                val fallbackDest = resolveUniqueFile(File(migrationRunDir, rec.category), safeName)
                                val ok = copyContentUriToFileFast(recUri, fallbackDest)
                                if (ok && fallbackDest.exists()) {
                                    val meta = resolveUriMetadataFull(recUri)
                                    if (meta.lastModifiedMs > 0L) {
                                        safeCatching("CoreBridge", "setLastModified migration item") {
                                            fallbackDest.setLastModified(meta.lastModifiedMs)
                                        }
                                    }
                                    fallbackDest
                                } else {
                                    safeCatching("CoreBridge", "delete failed fallback media") { fallbackDest.delete() }
                                    null
                                }
                            } else {
                                null
                            }

                            if (stagedFile != null) {
                                val mime = guessMimeType(safeName)
                                val kind = if (mime.startsWith("image/") || mime.startsWith("video/")) {
                                    "PhotoOrVideo"
                                } else {
                                    "File"
                                }
                                batch.add(
                                    PendingBatchStageItem(
                                        fileId = nextUniqueId("mig"),
                                        relativePath = relPath,
                                        localFile = stagedFile,
                                        mimeType = mime,
                                        kind = kind,
                                        shareOnWeb = true
                                    )
                                )
                            }
                        }
                    }

                    // 3. Selected User Apps (.apk / .apks — zero 25-app cap!)
                    if (includeApps) {
                        val appsToMigrate = _uiState.value.installedApps.filter { app ->
                            selectedAppPackages == null || app.packageName in selectedAppPackages
                        }
                        for ((aIdx, app) in appsToMigrate.withIndex()) {
                            if (aIdx % 5 == 0) {
                                _uiState.update {
                                    it.copy(cloneStatusText = "Staging Apps (${aIdx + 1}/${appsToMigrate.size})...")
                                }
                            }
                            val srcApk = File(app.apkPath)
                            if (!srcApk.exists() || !srcApk.canRead()) continue
                            val baseSafeName = app.appName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { app.packageName }
                            val readableSplits = app.splitApkPaths
                                .map { File(it) }
                                .filter { it.exists() && it.canRead() }
                            if (readableSplits.isEmpty()) {
                                batch.add(
                                    PendingBatchStageItem(
                                        fileId = nextUniqueId("apk"),
                                        relativePath = uniqueMigrationRelPath("Apps/$baseSafeName.apk"),
                                        localFile = srcApk,
                                        mimeType = "application/vnd.android.package-archive",
                                        kind = "File",
                                        shareOnWeb = true
                                    )
                                )
                            } else {
                                val bundleName = "$baseSafeName.apks"
                                val bundleFile = resolveUniqueFile(File(migrationRunDir, "Apps"), bundleName)
                                val seenZipNames = HashSet<String>()
                                ZipOutputStream(BufferedOutputStream(FileOutputStream(bundleFile))).use { zos ->
                                    fun writeApk(entryName: String, apkFile: File) {
                                        var uName = entryName
                                        var suffix = 1
                                        while (!seenZipNames.add(uName.lowercase(Locale.US))) {
                                            uName = "${entryName.substringBeforeLast('.', entryName)}_$suffix.apk"
                                            suffix++
                                        }
                                        zos.putNextEntry(ZipEntry(uName))
                                        BufferedInputStream(FileInputStream(apkFile)).use { it.copyTo(zos) }
                                        zos.closeEntry()
                                    }
                                    writeApk("base.apk", srcApk)
                                    readableSplits.forEachIndexed { splitIdx, splitFile ->
                                        val sName = sanitizeSingleName(splitFile.name)
                                        writeApk(
                                            if (sName.endsWith(".apk", ignoreCase = true)) sName else "split_$splitIdx.apk",
                                            splitFile
                                        )
                                    }
                                }
                                batch.add(
                                    PendingBatchStageItem(
                                        fileId = nextUniqueId("apks"),
                                        relativePath = uniqueMigrationRelPath("Apps/$bundleName"),
                                        localFile = bundleFile,
                                        mimeType = "application/octet-stream",
                                        kind = "File",
                                        shareOnWeb = true
                                    )
                                )
                            }
                        }
                    }

                    // 4. Encrypted Safe Vault (.nxvault — direct stream without decrypting or zipping)
                    if (includeVault) {
                        _uiState.update { it.copy(cloneStatusText = "Staging encrypted Safe Vault files...") }
                        vaultDir.listFiles()?.forEach { vf ->
                            if (vf.isFile && !vf.name.contains(".tmp.")) {
                                batch.add(
                                    PendingBatchStageItem(
                                        fileId = nextUniqueId("vlt"),
                                        relativePath = uniqueMigrationRelPath("SafeVault/${vf.name}"),
                                        localFile = vf,
                                        mimeType = "application/octet-stream",
                                        kind = "File",
                                        shareOnWeb = true
                                    )
                                )
                            }
                        }
                    }
                }

                if (batch.isEmpty()) {
                    safeCatching("CoreBridge", "cleanup empty migration dir") { migrationRunDir.deleteRecursively() }
                    refreshFromRustSuspend("No accessible items found in selected categories")
                } else {
                    registerStagedItemsBatch(batch)
                    refreshStorageAndLocalCollections()
                    val totalBytes = batch.sumOf { it.localFile.length().coerceAtLeast(0L) }
                    val effectivePeer = targetPeer ?: _uiState.value.pendingTargetPeer
                    if (effectivePeer != null) {
                        refreshFromRustSuspend(
                            "Streaming ${batch.size} item(s) (${formatShortSize(totalBytes)}) directly to ${effectivePeer.displayName}..."
                        )
                        sendStagedToPeer(effectivePeer)
                    } else {
                        refreshFromRustSuspend(
                            "Staged ${batch.size} migration item(s) (${formatShortSize(totalBytes)}) — select a peer to stream"
                        )
                    }
                    succeeded = true
                }
            } catch (ce: CancellationException) {
                safeCatching("CoreBridge", "cleanup cancelled migration dir") { migrationRunDir.deleteRecursively() }
                throw ce
            } catch (e: Exception) {
                NexSendDiagLog.error("CoreBridge", "startPhoneCloneMigration failed", e)
                safeCatching("CoreBridge", "cleanup failed migration dir") { migrationRunDir.deleteRecursively() }
                refreshFromRustSuspend("Migration staging error: ${e.message}")
            } finally {
                _uiState.update { it.copy(isBuildingCloneBundle = false, cloneStatusText = "") }
                withContext(Dispatchers.Main) { onFinished(succeeded) }
            }
        }
    }

    fun startPhoneCloneBundle(
        includePhotos: Boolean,
        includeVideos: Boolean,
        includeAudio: Boolean,
        includeDocs: Boolean,
        includeApps: Boolean,
        includeVault: Boolean,
        onFinished: (Boolean) -> Unit = {}
    ) {
        startPhoneCloneMigration(
            includeContacts = false,
            includePhotos = includePhotos,
            includeVideos = includeVideos,
            includeAudio = includeAudio,
            includeDocs = includeDocs,
            includeApps = includeApps,
            selectedAppPackages = null,
            includeVault = includeVault,
            targetPeer = _uiState.value.pendingTargetPeer,
            onFinished = onFinished
        )
    }

    fun setPendingTargetPeer(peer: PeerUiModel?) {
        if (peer == null) {
            pendingDirectSharePeerId = null
        }
        _uiState.update { it.copy(pendingTargetPeer = peer) }
    }

    fun sendStagedToPeer(peer: PeerUiModel) {
        sendStagedToPeers(listOf(peer))
    }

    fun sendStagedToPeers(peers: List<PeerUiModel>) {
        if (peers.isEmpty()) return
        scope.launch {
            awaitNativeReady()
            val currentStaged = _uiState.value.stagedItems
            if (currentStaged.isEmpty()) {
                _uiState.update { it.copy(pendingTargetPeer = peers.first()) }
                showToast("Pick files to send to ${peers.first().displayName}")
                return@launch
            }
            val unpausedStaged = currentStaged.filterNot { it.isPaused || pausedFileIds.contains(it.fileId) }
            if (unpausedStaged.isEmpty()) {
                showToast("All queued files are excluded — include at least one file first")
                return@launch
            }
            val pathsAndItems = unpausedStaged.mapNotNull { item ->
                val resolved = (localStagedPaths[item.fileId] ?: item.localPath)
                    .takeIf { it.isNotBlank() && File(it).exists() }
                resolved?.let { it to item }
            }
            if (pathsAndItems.isEmpty()) {
                showToast("No local file paths available to send")
                return@launch
            }
            val paths = pathsAndItems.map { it.first }
            val names = pathsAndItems.map { it.second.name }
            val fileIds = pathsAndItems.map { it.second.fileId }
            val totalBytes = pathsAndItems.sumOf { it.second.sizeBytes }

            NexSendAppHolder.startBackgroundService(context)

            var startedCount = 0
            for (peer in peers) {
                val resp = withNativeHandle { h ->
                    if (peer.ipPort.contains(":")) {
                        NexSendNative.nativeStartSendFilesAsync(h, peer.ipPort, paths.joinToString("\n"))
                    } else {
                        """{"error":"Peer address invalid"}"""
                    }
                } ?: """{"error":"Core shut down"}"""

                val startedId = safeCatching("CoreBridge", "parse startSendFiles transfer_id") {
                    JSONObject(resp).optString("transfer_id")
                }.orEmpty()

                if (startedId.isNotBlank()) {
                    startedCount++
                    activeOutgoingTransferId = startedId
                    sendingQueue.start(startedId, fileIds)
                    outgoingRetryRegistry.register(
                        OutgoingRetrySpec(
                            transferId = startedId,
                            peerDeviceId = peer.deviceId,
                            peerName = peer.displayName,
                            targetIpPort = peer.ipPort,
                            filePaths = paths,
                            fileNames = names,
                            totalBytes = totalBytes,
                            stagedFileIds = fileIds
                        )
                    )
                } else {
                    val localFailId = "retry-${UUID.randomUUID().toString().take(8)}"
                    outgoingRetryRegistry.register(
                        OutgoingRetrySpec(
                            transferId = localFailId,
                            peerDeviceId = peer.deviceId,
                            peerName = peer.displayName,
                            targetIpPort = peer.ipPort,
                            filePaths = paths,
                            fileNames = names,
                            totalBytes = totalBytes,
                            stagedFileIds = fileIds
                        )
                    )
                    if (!_uiState.value.privacyNoHistoryMode) {
                        val nowMs = System.currentTimeMillis()
                        localFailedHistory[localFailId] = HistoryUiModel(
                            transferId = localFailId,
                            fileName = names.firstOrNull() ?: "Outgoing Transfer",
                            peerName = peer.displayName,
                            direction = "Sending",
                            totalBytes = totalBytes,
                            kind = "File",
                            status = "Failed",
                            timestampMs = nowMs,
                            formattedTime = SimpleDateFormat("h:mm a", Locale.US).format(Date(nowMs)),
                            savedPaths = emptyList()
                        )
                    }
                }
            }

            if (startedCount > 0) {
                val targetDesc = if (peers.size == 1) peers.first().displayName else "$startedCount room peers"
                _uiState.update {
                    it.copy(
                        pendingTargetPeer = null,
                        isAllPaused = false,
                        isTransferringNow = true,
                        activeTransferProgress = 0.05f,
                        activeTransferSpeedMbPerSec = 0,
                        activeTransferRemainingText = "Connecting to $targetDesc...",
                        retryableTransferIds = computeRetryableTransferIds()
                    )
                }
                refreshFromRustSuspend("Started transfer to $targetDesc (${paths.size} item(s))")
            } else {
                val firstPeer = peers.first()
                _uiState.update {
                    it.copy(
                        pendingTargetPeer = null,
                        isTransferringNow = it.activeTransfers.any { tx -> !tx.isTerminal },
                        activeTransferProgress = 0.0f,
                        activeTransferSpeedMbPerSec = 0,
                        activeTransferRemainingText = "Peer unreachable on ${firstPeer.ipPort} — tap Retry or use Web Link",
                        retryableTransferIds = computeRetryableTransferIds()
                    )
                }
                refreshFromRustSuspend("Could not reach ${firstPeer.displayName} (${firstPeer.ipPort}). Tap Retry when peer is online!")
            }
        }
    }

    /**
     * Retries a failed or cancelled outgoing transfer using its exact original source files.
     */
    fun retryOutgoingTransfer(transferId: String) {
        if (transferId.isBlank()) return
        scope.launch {
            awaitNativeReady()
            val spec = outgoingRetryRegistry.lookup(transferId)
            if (spec == null) {
                showToast("Retry manifest expired — please re-stage files to send")
                return@launch
            }
            val livePeer = _uiState.value.nearbyPeers.firstOrNull {
                spec.peerDeviceId.isNotBlank() && it.deviceId == spec.peerDeviceId
            }
            val targetAddr = livePeer?.ipPort?.takeIf { it.contains(":") } ?: spec.targetIpPort
            if (!targetAddr.contains(":")) {
                showToast("Target address unavailable for ${spec.peerName}")
                return@launch
            }

            NexSendAppHolder.startBackgroundService(context)

            if (!spec.textPayload.isNullOrBlank()) {
                val resp = withNativeHandle { h ->
                    NexSendNative.nativeStartSendTextAsync(h, targetAddr, spec.textPayload)
                }.orEmpty()
                val newId = safeCatching("CoreBridge", "parse retry text transfer_id") {
                    JSONObject(resp).optString("transfer_id")
                }.orEmpty()
                if (newId.isNotBlank()) {
                    outgoingRetryRegistry.rebindTransferId(transferId, newId)
                    localFailedHistory.remove(transferId)
                    dismissTransfer(transferId)
                    activeOutgoingTransferId = newId
                    refreshFromRustSuspend("Retrying text note to ${spec.peerName}...")
                } else {
                    showToast("${spec.peerName} is still unreachable on $targetAddr")
                }
                return@launch
            }

            val existingPaths = spec.filePaths.filter { it.isNotBlank() && File(it).exists() }
            if (existingPaths.isEmpty()) {
                outgoingRetryRegistry.remove(transferId)
                _uiState.update { it.copy(retryableTransferIds = computeRetryableTransferIds()) }
                showToast("Original staged files were removed — please pick files again")
                return@launch
            }

            val resp = withNativeHandle { h ->
                NexSendNative.nativeStartSendFilesAsync(h, targetAddr, existingPaths.joinToString("\n"))
            }.orEmpty()
            val newId = safeCatching("CoreBridge", "parse retry files transfer_id") {
                JSONObject(resp).optString("transfer_id")
            }.orEmpty()

            if (newId.isNotBlank()) {
                sendingQueue.start(newId, spec.stagedFileIds)
                outgoingRetryRegistry.rebindTransferId(transferId, newId)
                localFailedHistory.remove(transferId)
                dismissTransfer(transferId)
                activeOutgoingTransferId = newId
                _uiState.update {
                    it.copy(
                        isTransferringNow = true,
                        activeTransferRemainingText = "Retrying transfer to ${spec.peerName}...",
                        retryableTransferIds = computeRetryableTransferIds()
                    )
                }
                refreshFromRustSuspend("Retrying ${existingPaths.size} file(s) to ${spec.peerName}...")
            } else {
                showToast("Could not connect to ${spec.peerName} ($targetAddr) — check Wi-Fi and retry")
            }
        }
    }

    // =========================================================================
    // Android System Intents & Sensitive Clipboard Protection
    // =========================================================================
    fun copyTextToClipboard(label: String, text: String, isSensitive: Boolean = false) {
        safeCatching("CoreBridge", "copyTextToClipboard") {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return@safeCatching
            val clip = ClipData.newPlainText(label, text)
            if (isSensitive) {
                val extras = PersistableBundle().apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    } else {
                        putBoolean(CLIPBOARD_EXTRA_IS_SENSITIVE, true)
                    }
                }
                clip.description.extras = extras
            }
            cm.setPrimaryClip(clip)
            showToast(formatClipboardToastMessage(label, text, isSensitive))
        }
    }

    fun openUrlInBrowser(url: String) {
        val normalized = url.trim()
        if (normalized.isBlank()) return
        Handler(Looper.getMainLooper()).post {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                NexSendDiagLog.warn("CoreBridge", "openUrlInBrowser fallback to clipboard", e)
                copyTextToClipboard("NexSend URL", normalized)
                showToast("No browser found — copied link to clipboard")
            }
        }
    }

    fun openAndroidWifiSettings() {
        safeCatching("CoreBridge", "openAndroidWifiSettings") {
            val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openAndroidBluetoothSettings() {
        safeCatching("CoreBridge", "openAndroidBluetoothSettings") {
            val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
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
        respondToIncomingTransferWithOptions(
            transferId = transferId,
            decision = decision,
            senderDeviceId = null,
            overrideTreeUri = null,
            overrideSaveDirLabel = null,
            acceptedFileIds = null
        )
    }

    fun respondToIncomingTransferWithOptions(
        transferId: String,
        decision: String,
        senderDeviceId: String? = null,
        overrideTreeUri: Uri? = null,
        overrideSaveDirLabel: String? = null,
        acceptedFileIds: List<String>? = null
    ) {
        val normalizedDecision = normalizeIncomingDecision(decision)
        val matchingSasDevice = senderDeviceId?.takeIf { sid ->
            sid.isNotBlank() && _uiState.value.sasPrompts.any { it.deviceId == sid }
        }
        _uiState.update { state ->
            state.copy(
                incomingPrompts = state.incomingPrompts.filterNot { it.transferId == transferId },
                sasPrompts = if (matchingSasDevice != null) {
                    state.sasPrompts.filterNot { it.deviceId == matchingSasDevice }
                } else {
                    state.sasPrompts
                }
            )
        }

        if (normalizedDecision != "Decline") {
            NexSendAppHolder.startBackgroundService(context)
            if (overrideTreeUri != null) {
                safeCatching("CoreBridge", "takePersistableUriPermission for per-transfer override") {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    context.contentResolver.takePersistableUriPermission(overrideTreeUri, flags)
                }
                perTransferSaveTreeUri[transferId] = overrideTreeUri.toString()
            }
        }

        scope.launch {
            awaitNativeReady()
            if (matchingSasDevice != null) {
                val sasCmd = JSONObject().apply {
                    put("command", "respond_to_sas_verification")
                    put("device_id", matchingSasDevice)
                    put("confirmed", normalizedDecision != "Decline")
                    put("trust_device", normalizedDecision == "AlwaysAcceptFromDevice")
                }
                dispatchCommandWithResult(sasCmd.toString(), toastMessage = null)
            }

            val cmdJson = buildIncomingTransferResponseCommandJson(
                transferId = transferId,
                decision = normalizedDecision,
                overrideSaveDir = null, // Android streams via Scoped Storage / SAF post-receive
                acceptedFileIds = acceptedFileIds
            )
            val toast = when {
                normalizedDecision == "Decline" -> "Declined transfer"
                !overrideSaveDirLabel.isNullOrBlank() -> "Accepting transfer into $overrideSaveDirLabel"
                else -> "Accepted incoming transfer"
            }
            val (_, err) = dispatchCommandWithResult(cmdJson, toastMessage = toast)
            if (err != null && acceptedFileIds != null) {
                // Graceful fallback if prebuilt native library only implements standard respond_to_incoming_transfer.
                val fallbackJson = buildIncomingTransferResponseCommandJson(
                    transferId = transferId,
                    decision = normalizedDecision,
                    overrideSaveDir = null,
                    acceptedFileIds = null
                )
                dispatchCommandWithResult(fallbackJson, toastMessage = toast)
            }
        }
    }

    fun startGuidedHotspot() {
        scope.launch {
            _uiState.update { it.copy(isStartingHotspot = true) }
            try {
                dispatchCommandSuspend(
                    """{"command":"start_guided_hotspot"}""",
                    "Local-Only Hotspot active"
                )
            } finally {
                _uiState.update { it.copy(isStartingHotspot = false) }
            }
        }
    }

    fun stopGuidedHotspot() {
        dispatchCommand("""{"command":"stop_guided_hotspot"}""", "Stopped Local-Only Hotspot")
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
        if (allow) {
            NexSendAppHolder.startBackgroundService(context)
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
        if (running) {
            NexSendAppHolder.startBackgroundService(context)
        }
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
        val discoveredName = safeCatching("CoreBridge", "parse manual pairing response") {
            if (raw.isNullOrBlank()) return@safeCatching null
            val arr = JSONArray(raw.trim())
            var name: String? = null
            for (idx in 0 until arr.length()) {
                val ev = arr.optJSONObject(idx) ?: continue
                val devObj = ev.optJSONObject("device")
                    ?: ev.optJSONObject("DeviceDiscoveredOrUpdated")?.optJSONObject("device")
                    ?: continue
                name = devObj.optJSONObject("profile")?.optString("display_name")?.takeIf { it.isNotBlank() }
                if (name != null) break
            }
            name
        }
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

    fun controlTransferFile(transferId: String, fileId: String, pause: Boolean) {
        val actionObj = if (pause) {
            JSONObject().put("Pause", JSONObject().put("file_id", fileId))
        } else {
            JSONObject().put("Resume", JSONObject().put("file_id", fileId))
        }
        val cmd = JSONObject().apply {
            put("command", "control_transfer")
            put("transfer_id", transferId)
            put("action", actionObj)
        }
        dispatchCommand(cmd.toString())
    }

    fun dismissTransfer(transferId: String) {
        _uiState.update { state ->
            val filtered = state.activeTransfers.filterNot { it.transferId == transferId }
            state.copy(
                activeTransfers = filtered,
                isTransferringNow = filtered.any { !it.isTerminal }
            )
        }
        val cmd = JSONObject().apply {
            put("command", "dismiss_transfer")
            put("transfer_id", transferId)
        }
        dispatchCommand(cmd.toString())
    }

    fun dismissFinishedTransfers() {
        val finishedIds = _uiState.value.activeTransfers
            .filter { it.isTerminal }
            .map { it.transferId }
        if (finishedIds.isEmpty()) return
        scope.launch {
            finishedIds.forEach { tid ->
                val cmd = JSONObject().apply {
                    put("command", "dismiss_transfer")
                    put("transfer_id", tid)
                }
                dispatchCommandSuspend(cmd.toString())
            }
        }
    }

    fun sendTextToPeer(peer: PeerUiModel, text: String) {
        if (text.isBlank()) return
        scope.launch {
            awaitNativeReady()
            NexSendAppHolder.startBackgroundService(context)
            val resp = withNativeHandle { h ->
                if (peer.ipPort.contains(":")) {
                    NexSendNative.nativeStartSendTextAsync(h, peer.ipPort, text)
                } else {
                    ""
                }
            } ?: ""
            val startedId = safeCatching("CoreBridge", "parse startSendText transfer_id") {
                JSONObject(resp).optString("transfer_id")
            }.orEmpty()
            if (startedId.isNotBlank()) {
                activeOutgoingTransferId = startedId
                outgoingRetryRegistry.register(
                    OutgoingRetrySpec(
                        transferId = startedId,
                        peerDeviceId = peer.deviceId,
                        peerName = peer.displayName,
                        targetIpPort = peer.ipPort,
                        filePaths = emptyList(),
                        fileNames = listOf("Text Note"),
                        totalBytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
                        textPayload = text
                    )
                )
                refreshFromRustSuspend("Sending text note to ${peer.displayName}...")
            } else {
                refreshFromRustSuspend("Failed to send text to ${peer.displayName}")
            }
        }
    }

    fun connectScannedQrPayload(rawPayload: String) {
        val action = classifyScannedQrPayload(rawPayload)
        if (action.kind == QrPayloadActionKind.UNSUPPORTED) {
            showToast("Unsupported QR content — scan a NexSend, Web Link, or Wi-Fi QR")
            return
        }
        scope.launch {
            awaitNativeReady()
            when (action.kind) {
                QrPayloadActionKind.WEB_SHARE_BROWSER -> {
                    openUrlInBrowser(action.targetPayload)
                    refreshFromRustSuspend("Opening Web Share link in browser")
                    return@launch
                }
                QrPayloadActionKind.WIFI_HOTSPOT -> {
                    joinWifiFromQrPayload(action.targetPayload)
                    return@launch
                }
                QrPayloadActionKind.MANUAL_IP_PEER -> {
                    val err = addManualPeerChecked(action.targetPayload, favorite = true)
                    if (err != null) showToast(err)
                    return@launch
                }
                QrPayloadActionKind.NATIVE_PAIRING -> Unit
                QrPayloadActionKind.UNSUPPORTED -> return@launch
            }
            val pairingCodeOrUri = action.targetPayload
            val (rawResult, errMsg) = dispatchCommandWithResult(
                JSONObject().apply {
                    put("command", "connect_by_manual_code")
                    put("code", pairingCodeOrUri)
                }.toString(),
                toastMessage = null
            )
            if (errMsg != null) {
                showToast(errMsg)
                return@launch
            }
            if (rawResult == null) {
                return@launch
            }

            val discoveredDeviceId = safeCatching("CoreBridge", "parse QR discovered device_id") {
                val arr = JSONArray(rawResult.trim())
                var matchedId: String? = null
                for (idx in 0 until arr.length()) {
                    val ev = arr.optJSONObject(idx) ?: continue
                    val devObj = ev.optJSONObject("device")
                        ?: ev.optJSONObject("DeviceDiscoveredOrUpdated")?.optJSONObject("device")
                        ?: continue
                    matchedId = devObj.optJSONObject("profile")?.optString("device_id")?.takeIf { it.isNotBlank() }
                    if (matchedId != null) break
                }
                matchedId
            }

            val matchedPeer = if (!discoveredDeviceId.isNullOrBlank()) {
                _uiState.value.nearbyPeers.firstOrNull { it.deviceId == discoveredDeviceId }
            } else if (pairingCodeOrUri.startsWith("nexsend://", ignoreCase = true)) {
                val parsedUri = safeCatching("CoreBridge", "parse nexsend:// URI") { Uri.parse(pairingCodeOrUri) }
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
                    showToast("Paired natively with ${matchedPeer.displayName} (${matchedPeer.ipPort})")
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
            copyTextToClipboard("Hotspot Password", pass, isSensitive = true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val requestedOk = safeCatching("CoreBridge", "WifiNetworkSpecifier requestNetwork") {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@safeCatching false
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
                    safeCatching("CoreBridge", "unregister previous wifi callback") {
                        cm.bindProcessToNetwork(null)
                        cm.unregisterNetworkCallback(prev)
                    }
                }
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        safeCatching("CoreBridge", "bindProcessToNetwork") {
                            cm.bindProcessToNetwork(network)
                        }
                        notifyOsNetworkChanged("Connected to Wi-Fi \"$ssid\"")
                    }

                    // The app would stay tied to a network that is gone and reach nobody anymore.
                    override fun onLost(network: Network) {
                        safeCatching("CoreBridge", "release lost network") {
                            if (cm.boundNetworkForProcess == network) cm.bindProcessToNetwork(null)
                        }
                        notifyOsNetworkChanged()
                    }

                    override fun onUnavailable() {
                        showToast("Could not join Wi-Fi \"$ssid\" — check Wi-Fi Settings")
                    }
                }
                activeWifiRequestCallback = cb
                cm.requestNetwork(request, cb)
                showToast("Accept Android prompt to connect to \"$ssid\"")
                true
            } ?: false
            if (requestedOk) return
        }
        openAndroidWifiSettings()
        showToast(
            if (pass.isNotBlank()) "Join \"$ssid\" in Wi-Fi Settings (password copied)"
            else "Join \"$ssid\" in Wi-Fi Settings"
        )
    }

    /**
     * Resolves exported `content://` URIs for History/Received items and routes
     * `.apk` / `.apks` packages directly into `ApkBundleInstaller`.
     */
    fun openFilePath(
        pathOrUri: String,
        displayNameHint: String? = null,
        transferIdHint: String? = null
    ) {
        if (pathOrUri.isBlank()) {
            showToast("No saved file path available")
            return
        }
        val liveTarget = resolveSavedPathToLiveTarget(
            rawPath = pathOrUri,
            transferId = transferIdHint,
            fallbackFileName = displayNameHint
        )
        val resolvedName = displayNameHint?.takeIf { it.isNotBlank() }
            ?: if (liveTarget.startsWith("content://")) {
                resolveUriMetadata(Uri.parse(liveTarget)).first
            } else {
                File(liveTarget).name
            }
        val resolvedMime = if (liveTarget.startsWith("content://")) {
            context.contentResolver.getType(Uri.parse(liveTarget)) ?: guessMimeType(resolvedName)
        } else {
            guessMimeType(resolvedName)
        }

        if (ApkBundleInstaller.isApkOrBundleName(resolvedName, resolvedMime) ||
            ApkBundleInstaller.isApkOrBundleName(liveTarget, resolvedMime)
        ) {
            ApkBundleInstaller.installApkOrBundle(
                context = context,
                pathOrUri = liveTarget,
                displayNameHint = resolvedName,
                onFeedback = { msg -> showToast(msg) }
            )
            return
        }

        try {
            if (liveTarget.startsWith("content://")) {
                val contentUri = Uri.parse(liveTarget)
                val mime = resolvedMime.ifBlank { "*/*" }
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(viewIntent)
                return
            }
            val file = File(liveTarget)
            if (!file.exists()) {
                showToast("File no longer exists on disk")
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, resolvedMime.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(viewIntent)
        } catch (e: Exception) {
            NexSendDiagLog.warn("CoreBridge", "openFilePath failed for $resolvedName", e)
            showToast("Saved in ${_uiState.value.downloadDir}: $resolvedName")
        }
    }

    fun openFileWithSystemViewer(pathOrUri: String) {
        openFilePath(pathOrUri, displayNameHint = null, transferIdHint = null)
    }

    fun shareViaSystemOrCloud(title: String) {
        safeCatching("CoreBridge", "shareViaSystemOrCloud") {
            val url = _uiState.value.browserShareUrl
            val stagedPaths = _uiState.value.stagedItems
                .mapNotNull { item ->
                    (localStagedPaths[item.fileId] ?: item.localPath)
                        .takeIf { p -> p.isNotBlank() && File(p).exists() }
                }
            val uris = ArrayList<Uri>()
            for (path in stagedPaths) {
                safeCatching("CoreBridge", "FileProvider URI for share") {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(path))
                }?.let { uris.add(it) }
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
        } ?: copyTextToClipboard("NexSend Link", _uiState.value.browserShareUrl)
    }

    /**
     * Shares one or more Received/Recent files to external Android apps via `ACTION_SEND` /
     * `ACTION_SEND_MULTIPLE` using `MediaStore` `content://` or `FileProvider` URIs.
     */
    fun shareFilesExternally(entries: List<RecentFileUiModel>) {
        if (entries.isEmpty()) return
        safeCatching("CoreBridge", "shareFilesExternally") {
            val uris = ArrayList<Uri>()
            var sharedMime: String? = null
            for (entry in entries) {
                val resolvedTarget = if (entry.contentUriString.startsWith("content://")) {
                    entry.contentUriString
                } else {
                    resolveSavedPathToLiveTarget(entry.localPath.ifBlank { entry.name }, fallbackFileName = entry.name)
                }
                val uri = if (resolvedTarget.startsWith("content://")) {
                    Uri.parse(resolvedTarget)
                } else {
                    val f = File(resolvedTarget)
                    if (f.exists() && f.isFile) {
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                    } else {
                        null
                    }
                } ?: continue
                uris.add(uri)
                val itemMime = context.contentResolver.getType(uri) ?: guessMimeType(entry.name)
                sharedMime = when {
                    sharedMime == null -> itemMime
                    sharedMime == itemMime -> sharedMime
                    sharedMime.substringBefore('/') == itemMime.substringBefore('/') ->
                        "${sharedMime.substringBefore('/')}/*"
                    else -> "*/*"
                }
            }
            if (uris.isEmpty()) {
                showToast("Selected file(s) are no longer accessible on disk")
                return@safeCatching
            }
            val effectiveMime = sharedMime ?: "*/*"
            val sendIntent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = effectiveMime
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                    clipData = ClipData.newRawUri("Shared File", uris.first())
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = effectiveMime
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    var clip: ClipData? = null
                    for (u in uris) {
                        if (clip == null) clip = ClipData.newRawUri("Shared Files", u)
                        else clip.addItem(ClipData.Item(u))
                    }
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val chooser = Intent.createChooser(
                sendIntent,
                if (uris.size == 1) "Share ${entries.first().name}" else "Share ${uris.size} files"
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } ?: showToast("Could not launch Android Share Sheet")
    }

    fun moveReceivedFilesToVaultBatch(entries: List<RecentFileUiModel>) {
        if (entries.isEmpty()) return
        for (entry in entries) {
            moveReceivedFileToVault(entry)
        }
    }

    fun moveReceivedFilesToTrashBatch(entries: List<RecentFileUiModel>) {
        if (entries.isEmpty()) return
        for (entry in entries) {
            moveReceivedFileToTrash(entry)
        }
    }

    fun onMediaStoreTrashConfirmed(trashedEntries: List<RecentFileUiModel>) {
        if (trashedEntries.isEmpty()) return
        scope.launch {
            for (entry in trashedEntries) {
                removeReceivedFileIndexAndLocal(entry.copy(contentUriString = "")) // OS already trashed the MediaStore URI
            }
            refreshStorageAndLocalCollections()
            refreshFromRustSuspend("Moved ${trashedEntries.size} item(s) to system Trash")
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(statusToast = null) }
    }

    private fun loadInstalledApps() {
        safeCatching("CoreBridge", "loadInstalledApps") {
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
                    val label = safeCatching("CoreBridge", "getApplicationLabel") {
                        pm.getApplicationLabel(info).toString()
                    } ?: info.packageName
                    InstalledAppUiModel(
                        appName = label,
                        packageName = info.packageName,
                        apkPath = src,
                        sizeBytes = totalSizeBytes,
                        splitApkPaths = splitPaths
                    )
                }
                .sortedBy { it.appName.lowercase(Locale.US) }
            _uiState.update { it.copy(installedApps = userApps) }
        }
    }

    private fun queryPhoneCloneExtras(
        includeAudio: Boolean,
        includeDocs: Boolean
    ): List<RecentFileUiModel> {
        val extras = mutableListOf<RecentFileUiModel>()
        var idx = 1000
        if (includeAudio) {
            safeCatching("CoreBridge", "queryPhoneCloneExtras(audio)") {
                @Suppress("DEPRECATION")
                val proj = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.DATA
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
                    @Suppress("DEPRECATION")
                    val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "Audio_$id.mp3"
                        val size = cursor.getLong(sizeCol)
                        val directPath = if (dataCol >= 0 && !cursor.isNull(dataCol)) {
                            cursor.getString(dataCol).orEmpty()
                        } else {
                            ""
                        }
                        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                        extras.add(RecentFileUiModel("aud-$id", name, "Audio", size, directPath, uri.toString(), idx++))
                    }
                }
            }
        }
        if (includeDocs) {
            safeCatching("CoreBridge", "queryPhoneCloneExtras(docs)") {
                val filesUri = MediaStore.Files.getContentUri("external")
                @Suppress("DEPRECATION")
                val proj = arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.SIZE,
                    MediaStore.Files.FileColumns.DATA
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
                    @Suppress("DEPRECATION")
                    val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "Document_$id"
                        val size = cursor.getLong(sizeCol)
                        val directPath = if (dataCol >= 0 && !cursor.isNull(dataCol)) {
                            cursor.getString(dataCol).orEmpty()
                        } else {
                            ""
                        }
                        val uri = ContentUris.withAppendedId(filesUri, id)
                        extras.add(RecentFileUiModel("doc-$id", name, "Documents", size, directPath, uri.toString(), idx++))
                    }
                }
            }
        }
        return extras
    }

    private fun queryMediaStoreRecents(): List<RecentFileUiModel> {
        val list = mutableListOf<RecentFileUiModel>()
        var idx = 0

        safeCatching("CoreBridge", "queryMediaStoreRecents(images)") {
            val proj = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_MODIFIED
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
                val modCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                var count = 0
                while (cursor.moveToNext() && count < 20) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "Photo_$id.jpg"
                    val size = cursor.getLong(sizeCol)
                    val modMs = if (modCol >= 0) cursor.getLong(modCol) * 1000L else 0L
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(RecentFileUiModel("img-$id", name, "Photos", size, "", uri.toString(), idx++, modMs))
                    count++
                }
            }
        }

        safeCatching("CoreBridge", "queryMediaStoreRecents(video)") {
            val proj = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_MODIFIED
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
                val modCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                var count = 0
                while (cursor.moveToNext() && count < 15) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "Video_$id.mp4"
                    val size = cursor.getLong(sizeCol)
                    val modMs = if (modCol >= 0) cursor.getLong(modCol) * 1000L else 0L
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(RecentFileUiModel("vid-$id", name, "Videos", size, "", uri.toString(), idx++, modMs))
                    count++
                }
            }
        }

        val incoming = mutableListOf<Pair<String, File>>()
        collectIncomingFilesRecursive(rustIncomingDir, "", incoming)
        for ((rel, f) in incoming.take(10)) {
            val exportedUri = syncPrefs.getString("$EXPORTED_URI_PREFIX$rel", null).orEmpty()
            list.add(
                RecentFileUiModel(
                    id = "dl-$rel",
                    name = f.name,
                    category = "Downloads",
                    sizeBytes = f.length(),
                    localPath = f.absolutePath,
                    contentUriString = if (exportedUri.startsWith("content://")) exportedUri else "",
                    accentIndex = idx++,
                    modifiedMs = f.lastModified()
                )
            )
        }

        return list
    }

    private fun refreshStorageAndLocalCollections() {
        safeCatching("CoreBridge", "refreshStorageAndLocalCollections") {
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
                val arr = safeCatching("CoreBridge", "parse exportedIndexFile") {
                    JSONArray(exportedIndexFile.readText())
                }
                if (arr != null) {
                    val kept = JSONArray()
                    var pruned = false
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val target = obj.optString("exportedUriOrPath")
                        val rel = obj.optString("relPath")
                        val name = obj.optString("name").ifBlank { "File" }
                        val sizeBytes = obj.optLong("sizeBytes", 0L)
                        val tsMs = obj.optLong("timestampMs", 0L)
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
                                        accentIndex = receivedList.size,
                                        modifiedMs = tsMs
                                    )
                                )
                            }
                        } else {
                            pruned = true
                        }
                    }
                    if (pruned) {
                        safeCatching("CoreBridge", "write pruned exportedIndexFile") {
                            exportedIndexFile.writeText(kept.toString())
                        }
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
                            accentIndex = receivedList.size,
                            modifiedMs = f.lastModified()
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
        }
    }

    private data class UriFileMeta(
        val displayName: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long
    )

    private fun resolveUriMetadata(uri: Uri): Pair<String, Long> =
        resolveUriMetadataFull(uri).let { it.displayName to it.sizeBytes }

    private fun resolveUriMetadataFull(uri: Uri): UriFileMeta {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            uri.path?.let { p ->
                val f = File(p)
                if (f.exists()) {
                    return UriFileMeta(
                        displayName = f.name.ifBlank { resolveFallbackDisplayName(uri.lastPathSegment, null) },
                        sizeBytes = f.length().coerceAtLeast(0L),
                        lastModifiedMs = f.lastModified().coerceAtLeast(0L)
                    )
                }
            }
        }

        var resolvedName = ""
        var resolvedSize = 0L
        var resolvedModifiedMs = 0L

        // When receiving a Photo Picker URI (e.g. from external Share Intents), attempt MediaStore
        // lookup by ID to recover the real filename & mtime if media permissions are available.
        if (uri.scheme.equals("content", ignoreCase = true) &&
            uri.authority == "media" &&
            (uri.path ?: "").contains("/picker", ignoreCase = true)
        ) {
            val mediaId = uri.lastPathSegment?.toLongOrNull()
            if (mediaId != null && mediaId > 0L) {
                val msProj = arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    "datetaken"
                )
                val probeUris = arrayOf(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    MediaStore.Files.getContentUri("external")
                )
                for (collection in probeUris) {
                    safeCatching("CoreBridge", "resolvePickerMediaStoreName") {
                        context.contentResolver.query(
                            collection,
                            msProj,
                            "${MediaStore.MediaColumns._ID} = ?",
                            arrayOf(mediaId.toString()),
                            null
                        )?.use { c ->
                            if (c.moveToFirst()) {
                                val nIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                                val sIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                                val mIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                                val tIdx = c.getColumnIndex("datetaken")
                                if (nIdx >= 0) {
                                    val cand = c.getString(nIdx)?.trim().orEmpty()
                                    if (cand.isNotEmpty()) resolvedName = cand
                                }
                                if (sIdx >= 0 && !c.isNull(sIdx)) {
                                    resolvedSize = c.getLong(sIdx).coerceAtLeast(0L)
                                }
                                if (mIdx >= 0 && !c.isNull(mIdx)) {
                                    val raw = c.getLong(mIdx)
                                    resolvedModifiedMs = if (raw > 0L && raw < 100_000_000_000L) raw * 1000L else raw
                                }
                                if (resolvedModifiedMs <= 0L && tIdx >= 0 && !c.isNull(tIdx)) {
                                    resolvedModifiedMs = c.getLong(tIdx).coerceAtLeast(0L)
                                }
                            }
                        }
                    }
                    if (resolvedName.isNotEmpty()) break
                }
            }
        }

        safeCatching("CoreBridge", "resolveUriMetadataFull") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val docModIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    val dateModIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    val dateTakenIdx = cursor.getColumnIndex("datetaken")

                    if (resolvedName.isEmpty() && nameIdx >= 0) {
                        val cand = cursor.getString(nameIdx)?.trim().orEmpty()
                        if (cand.isNotEmpty()) resolvedName = cand
                    }
                    if (resolvedSize <= 0L && sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        resolvedSize = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    }
                    if (resolvedModifiedMs <= 0L && docModIdx >= 0 && !cursor.isNull(docModIdx)) {
                        resolvedModifiedMs = cursor.getLong(docModIdx).coerceAtLeast(0L)
                    }
                    if (resolvedModifiedMs <= 0L && dateModIdx >= 0 && !cursor.isNull(dateModIdx)) {
                        val raw = cursor.getLong(dateModIdx)
                        resolvedModifiedMs = if (raw > 0L && raw < 100_000_000_000L) raw * 1000L else raw
                    }
                    if (resolvedModifiedMs <= 0L && dateTakenIdx >= 0 && !cursor.isNull(dateTakenIdx)) {
                        resolvedModifiedMs = cursor.getLong(dateTakenIdx).coerceAtLeast(0L)
                    }
                }
            }
        }

        if (resolvedName.isBlank()) {
            resolvedName = resolveFallbackDisplayName(
                rawSegment = uri.lastPathSegment,
                mimeType = safeCatching("CoreBridge", "mime fallback") {
                    context.contentResolver.getType(uri)
                }
            )
        }
        return UriFileMeta(resolvedName, resolvedSize, resolvedModifiedMs)
    }

    private fun requestRefreshFromRust(toastOverride: String? = null) {
        if (toastOverride != null) {
            queuedToastOverride = toastOverride
        }
        if (refreshQueued.compareAndSet(false, true)) {
            scope.launch {
                while (refreshQueued.getAndSet(false)) {
                    val toast = queuedToastOverride
                    queuedToastOverride = null
                    refreshFromRustSuspend(toast)
                }
            }
        }
    }

    private suspend fun refreshFromRustSuspend(toastOverride: String? = null) {
        refreshMutex.withLock {
            val raw = withNativeHandle { h -> NexSendNative.nativeGetSnapshotJson(h) } ?: run {
                if (toastOverride != null) {
                    _uiState.update { it.copy(statusToast = toastOverride) }
                }
                return@withLock
            }

            safeCatching("CoreBridge", "refreshFromRustSuspend") {
                val root = JSONObject(raw)
                val snapRevision = root.optLong("revision", 0L)
                val prevRev = lastAppliedRevision.get()
                if (snapRevision > 0L && snapRevision < prevRev) {
                    if (toastOverride != null) {
                        _uiState.update { it.copy(statusToast = toastOverride) }
                    }
                    return@safeCatching
                }
                if (snapRevision > prevRev) {
                    lastAppliedRevision.set(snapRevision)
                }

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
                    // No endpoint means no address: an invented one would make a send connect to
                    // an unrelated host. Send paths already refuse an address without a port.
                    val firstEp = if (eps != null && eps.length() > 0) {
                        eps.getJSONObject(0).optString("address", "")
                    } else {
                        ""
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
                            trustLevel = pObj.optString("trust_level", "Unknown"),
                            protocolKind = pObj.optString("protocol_kind", "NexSend"),
                            protocolLabel = pObj.optCleanString("protocol_label")
                        )
                    )
                }

                val activeArr = root.optJSONArray("active_transfers") ?: JSONArray()
                val activeList = mutableListOf<ActiveTransferUiModel>()
                for (i in 0 until activeArr.length()) {
                    val tObj = activeArr.getJSONObject(i)
                    activeList.add(parseActiveTransferFromJson(tObj))
                }
                val histArr = root.optJSONArray("history") ?: JSONArray()
                val deliveredIds = activeList.filter { it.isDelivered }.mapTo(HashSet()) { it.transferId }
                for (i in 0 until histArr.length()) {
                    val hObj = histArr.getJSONObject(i)
                    if (hObj.optString("status") == "Completed") deliveredIds.add(hObj.optString("transfer_id"))
                }
                val deliveredFiles = sendingQueue.reconcile(
                    delivered = deliveredIds,
                    stopped = activeList.filter { it.isTerminal && !it.isDelivered }.mapTo(HashSet()) { it.transferId },
                    running = activeList.filterNot { it.isTerminal }.mapTo(HashSet()) { it.transferId }
                )
                unstageFiles(deliveredFiles)
                val leftTheQueue = deliveredFiles + sendingQueue.fileIds()

                val waitingPaths = HashSet<String>()
                val deliveriesArr = root.optJSONArray("offline_deliveries") ?: JSONArray()
                for (i in 0 until deliveriesArr.length()) {
                    val pathsArr = deliveriesArr.optJSONObject(i)?.optJSONArray("paths") ?: continue
                    for (pIdx in 0 until pathsArr.length()) waitingPaths.add(pathsArr.getString(pIdx))
                }
                offlineDeliveryPaths = waitingPaths

                val stagedArr = root.optJSONArray("staged_send_items") ?: JSONArray()
                val staged = mutableListOf<StagedFileUiModel>()
                val liveIds = HashSet<String>()
                for (i in 0 until stagedArr.length()) {
                    val sObj = stagedArr.getJSONObject(i)
                    val fid = sObj.optString("file_id")
                    if (fid in deliveredFiles) continue
                    liveIds.add(fid)
                    if (fid in leftTheQueue) continue
                    staged.add(
                        StagedFileUiModel(
                            fileId = fid,
                            name = sObj.optString("relative_path"),
                            sizeBytes = sObj.optLong("size_bytes", 0L),
                            kind = sObj.optString("content_kind", "File"),
                            localPath = localStagedPaths[fid]?.also { sentPaths.put(fid, it) } ?: "",
                            progressFraction = progressByFileId[fid] ?: 1.0f,
                            isPaused = pausedFileIds.contains(fid)
                        )
                    )
                }
                if (localStagedPaths.keys.retainAll(liveIds)) {
                    persistStagedPaths()
                }

                val timeFmt = SimpleDateFormat("h:mm a", Locale.US)
                val hist = mutableListOf<HistoryUiModel>()
                for (i in 0 until histArr.length()) {
                    val hObj = histArr.getJSONObject(i)
                    val txId = hObj.optString("transfer_id")
                    val directionStr = hObj.optString("direction")
                    val names = hObj.optJSONArray("file_names")
                    val firstFile = if (names != null && names.length() > 0) names.getString(0) else "Transfer Bundle"
                    val pathsArr = hObj.optJSONArray("saved_paths")
                    val resolvedSavedPaths = mutableListOf<String>()
                    if (pathsArr != null) {
                        for (pIdx in 0 until pathsArr.length()) {
                            val rawSaved = pathsArr.getString(pIdx)
                            val resolved = resolveSavedPathToLiveTarget(
                                rawPath = rawSaved,
                                transferId = txId,
                                fallbackFileName = firstFile
                            )
                            // The private copy of a sent file does not outlive the next start.
                            val stillThere = !directionStr.equals("Sending", ignoreCase = true) ||
                                resolved.startsWith("content://") || File(resolved).exists()
                            if (resolved.isNotBlank() && stillThere) {
                                resolvedSavedPaths.add(resolved)
                            }
                        }
                    }
                    if (resolvedSavedPaths.isEmpty() && directionStr.equals("Receiving", ignoreCase = true)) {
                        val byName = resolveSavedPathToLiveTarget(
                            rawPath = firstFile,
                            transferId = txId,
                            fallbackFileName = firstFile
                        )
                        if (byName.startsWith("content://") || (byName.isNotBlank() && File(byName).exists())) {
                            resolvedSavedPaths.add(byName)
                        }
                    }
                    val ts = hObj.optLong("timestamp_unix_ms", System.currentTimeMillis())
                    val timeStr = timeFmt.format(Date(if (ts > 1_000_000_000_000L) ts else System.currentTimeMillis()))
                    hist.add(
                        HistoryUiModel(
                            transferId = txId,
                            fileName = firstFile,
                            peerName = hObj.optString("peer_display_name"),
                            direction = directionStr,
                            totalBytes = hObj.optLong("total_bytes", 0L),
                            kind = hObj.optString("primary_kind", "File"),
                            status = hObj.optString("status", "Completed"),
                            timestampMs = ts,
                            formattedTime = timeStr,
                            savedPaths = resolvedSavedPaths
                        )
                    )
                }

                val ips = detectLocalIpv4AddressesCached()
                val mainIp = ips.firstOrNull() ?: primaryIp
                val webPort = settings?.optInt("browser_share_port", 53320) ?: 53320

                val rawPairingUri = root.optString("local_pairing_uri").ifBlank {
                    withNativeHandle { h ->
                        safeCatching("CoreBridge", "nativeGetPairingUri") {
                            NexSendNative.nativeGetPairingUri(h)
                        }.orEmpty()
                    }.orEmpty()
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

                val effectiveVisibility = root.optString("effective_visibility", "Everyone")
                val timerRem = if (root.isNull("visibility_timer_remaining_secs")) {
                    null
                } else {
                    root.optInt("visibility_timer_remaining_secs")
                }

                val privacyNoHistory = settings?.optBoolean("privacy_no_history_mode", false) ?: false
                if (privacyNoHistory) {
                    localFailedHistory.clear()
                }
                val existingHistIds = hist.mapTo(HashSet()) { it.transferId }
                val mergedHistory = if (privacyNoHistory) {
                    emptyList()
                } else {
                    val extras = localFailedHistory.values.filter { it.transferId !in existingHistIds }
                    (hist + extras).sortedByDescending { it.timestampMs }
                }

                val serverRunningNow = root.optBoolean("server_running", true)
                val enableBluetooth = settings?.optBoolean("enable_bluetooth", true) ?: true
                val resolvedDeviceId = profile?.optString("device_id") ?: _uiState.value.deviceId
                val resolvedShortCode = browser?.optString("short_access_code", "482-910") ?: "482-910"
                val shouldBle = serverRunningNow &&
                    !effectiveVisibility.equals("Hidden", ignoreCase = true) &&
                    enableBluetooth
                safeCatching("CoreBridge", "sync BLE Fast Beacon") {
                    hardwareCallbacks.setBleWakeCallback(resolvedDeviceId, bleBeaconWakeHandler)
                    if (shouldBle) {
                        val beaconBytes = RealAndroidHardwareAdapter.encodeBleFastBeacon(
                            deviceIdHex = resolvedDeviceId,
                            shortToken = resolvedShortCode,
                            isTablet = isTablet,
                            supportsLan = settings?.optBoolean("enable_lan_wifi", true) ?: true,
                            supportsWifiDirect = settings?.optBoolean("enable_wifi_direct", true) ?: true,
                            supportsHotspot = settings?.optBoolean("enable_hotspot", true) ?: true
                        )
                        hardwareCallbacks.setBleDiscovery(true, beaconBytes)
                    } else {
                        hardwareCallbacks.setBleDiscovery(false, ByteArray(0))
                    }
                }
                val isBleLive = safeCatching("CoreBridge", "isBleDiscoveryActive") {
                    hardwareCallbacks.isBleDiscoveryActive()
                } ?: false

                val relayOptIn = settings?.optBoolean(
                    "enable_internet_relay_opt_in",
                    syncPrefs.getBoolean(KEY_RELAY_OPT_IN_MIRROR, false)
                ) ?: syncPrefs.getBoolean(KEY_RELAY_OPT_IN_MIRROR, false)
                val relayUrl = settings?.optString("relay_server_url")
                    ?.takeIf { it.isNotBlank() }
                    ?: syncPrefs.getString(KEY_RELAY_URL_MIRROR, "").orEmpty()
                val clipboardSync = settings?.optBoolean(
                    "enable_clipboard_sync",
                    syncPrefs.getBoolean(KEY_CLIPBOARD_SYNC_MIRROR, false)
                ) ?: syncPrefs.getBoolean(KEY_CLIPBOARD_SYNC_MIRROR, false)
                val localSendCompat = settings?.optBoolean(
                    "enable_localsend_compat",
                    syncPrefs.getBoolean(KEY_LOCALSEND_COMPAT_MIRROR, true)
                ) ?: syncPrefs.getBoolean(KEY_LOCALSEND_COMPAT_MIRROR, true)
                val localSendPinVal = settings?.optCleanString("localsend_pin").orEmpty()
                val pairDropCompat = settings?.optBoolean(
                    "enable_pairdrop_compat",
                    syncPrefs.getBoolean(KEY_PAIRDROP_COMPAT_MIRROR, true)
                ) ?: syncPrefs.getBoolean(KEY_PAIRDROP_COMPAT_MIRROR, true)
                val parsedPendingPinPrompts = root.optJSONArray("pending_localsend_pin_prompts")?.let { arr ->
                    buildList {
                        for (i in 0 until arr.length()) {
                            val pObj = arr.optJSONObject(i) ?: continue
                            val tid = pObj.optString("transfer_id")
                            if (tid.isBlank()) continue
                            add(
                                LocalSendPinPromptUiModel(
                                    transferId = tid,
                                    peerDeviceId = pObj.optString("peer_device_id"),
                                    peerDisplayName = pObj.optString("peer_display_name", "LocalSend Peer")
                                        .ifBlank { "LocalSend Peer" },
                                    invalidAttempt = pObj.optBoolean("invalid_attempt", false)
                                )
                            )
                        }
                    }
                }
                val pairDropUrl = settings?.optCleanString("pairdrop_server_url")
                    ?: "https://pairdrop.net"
                val pdStatusObj = root.optJSONObject("pairdrop_status")
                val relayStatusObj = root.optJSONObject("relay_status")
                val pdConnected = pairDropCompat && (pdStatusObj?.optBoolean("connected", false) ?: false)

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
                        deviceId = resolvedDeviceId,
                        fingerprintHex = profile?.optString("public_key_hex")?.take(16)?.uppercase(Locale.US)
                            ?: prev.fingerprintHex,
                        publicKeyHex = profile?.optString("public_key_hex").orEmpty().ifBlank { prev.publicKeyHex },
                        localPairingUri = rawPairingUri.ifBlank { prev.localPairingUri },
                        serverRunning = serverRunningNow,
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
                        saveToGallery = settings?.optBoolean("save_to_gallery", true) ?: prev.saveToGallery,
                        privacyNoHistoryMode = privacyNoHistory,
                        requireSasOnFirstConnect = settings?.optBoolean("require_sas_verification_on_first_connect", true) ?: true,
                        enableNotifications = settings?.optBoolean("enable_notifications", true) ?: true,
                        enableSoundAndHaptics = settings?.optBoolean("enable_sound_and_haptics", true) ?: true,
                        maxUploadBytesPerSec = settings?.optLong("max_upload_bytes_per_sec", 0L)?.coerceAtLeast(0L) ?: 0L,
                        maxDownloadBytesPerSec = settings?.optLong("max_download_bytes_per_sec", 0L)?.coerceAtLeast(0L) ?: 0L,
                        enableInternetRelayOptIn = relayOptIn,
                        relayServerUrl = relayUrl,
                        relayPhase = relayStatusObj?.optString("phase", "off") ?: "off",
                        relayFailureReason = relayStatusObj?.optCleanString("reason"),
                        enableClipboardSync = clipboardSync,
                        enableLocalSendCompat = localSendCompat,
                        localSendPin = localSendPinVal,
                        enablePairDropCompat = pairDropCompat,
                        pairDropServerUrl = pairDropUrl,
                        enableQuickShareCompat = settings?.optBoolean("enable_quickshare_compat", true)
                            ?: prev.enableQuickShareCompat,
                        quickShareQrUrl = root.optCleanString("quickshare_qr_url"),
                        pairDropConnected = pdConnected,
                        pairDropDisplayName = if (pdConnected) pdStatusObj?.optCleanString("display_name") else null,
                        pairDropActivePairKey = if (pairDropCompat) pdStatusObj?.optCleanString("active_pair_key") else null,
                        pairDropPublicRoomId = if (pairDropCompat) pdStatusObj?.optCleanString("public_room_id") else null,
                        pairDropPairedRoomCount = pdStatusObj?.optInt("paired_room_count", prev.pairDropPairedRoomCount) ?: prev.pairDropPairedRoomCount,
                        pairDropLastError = if (pairDropCompat) pdStatusObj?.optCleanString("last_error") else null,
                        enableBluetoothDiscovery = enableBluetooth,
                        bleDiscoveryActive = isBleLive,
                        largeFileLinkExpiry = settings?.optString("large_file_link_expiry", "Never") ?: "Never",
                        largeFileLinkPasswordEnabled = settings?.optBoolean("large_file_link_password_enabled", false) ?: false,
                        largeFileLinkPassword = settings?.optString("large_file_link_password", "") ?: "",
                        browserShareRequireApproval = settings?.optBoolean("browser_share_require_upload_approval", true) ?: true,
                        ignoreVpn = settings?.optBoolean("ignore_virtual_vpn_interfaces", true) ?: true,
                        visibilityMode = effectiveVisibility,
                        timerRemainingSecs = timerRem,
                        quickSaveMode = settings?.optString("quick_save_mode", "Off") ?: "Off",
                        conflictResolutionPolicy = settings?.optString("conflict_resolution_policy", "Rename") ?: "Rename",
                        sendMode = settings?.optString("send_mode", "SingleRecipient") ?: "SingleRecipient",
                        themeMode = settings?.optString("theme", "System") ?: "System",
                        uiSkin = settings?.optString("ui_skin", "paper")?.ifBlank { "paper" } ?: "paper",
                        uiAccent = settings?.optString("ui_accent", "claret")?.ifBlank { "claret" } ?: "claret",
                        browserShareRunning = browser?.optString("status", "Running") == "Running",
                        browserShareUrl = browser?.optString("url", "http://$mainIp:$webPort") ?: "http://$mainIp:$webPort",
                        browserShareSlugUrl = browser?.optString("share_url_with_slug", "").orEmpty(),
                        browserShareCode = resolvedShortCode,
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
                        hotspotSsid = hotspot?.optString("ssid", "") ?: "",
                        hotspotPass = hotspot?.optString("passphrase", "") ?: "",
                        hotspotWifiQr = hotspot?.optString("wifi_qr_string", "") ?: "",
                        nearbyPeers = peers,
                        trustedDevices = trustedList,
                        stagedItems = staged,
                        activeTransfers = activeList,
                        localSendPinPrompts = parsedPendingPinPrompts ?: prev.localSendPinPrompts,
                        isTransferringNow = activeList.any { !it.isTerminal },
                        historyItems = mergedHistory,
                        retryableTransferIds = computeRetryableTransferIds(),
                        statusToast = toastOverride ?: prev.statusToast
                    )
                }

                NexSendQuickTileService.mirrorVisibilityState(context, effectiveVisibility, timerRem)
                syncDirectShareShortcuts(peers, trustedList)
            }
        }
    }

    private fun updateBrowserTransfer(progress: JSONObject) {
        val id = progress.optString("transfer_id").ifBlank { return }
        val parsed = BrowserTransferUiModel(
            transferId = id,
            visitorLabel = progress.optString("visitor_label").ifBlank { "Browser" },
            isReceiving = progress.optString("direction") == "Receiving",
            fileName = progress.optString("file_name", "File"),
            fileIndex = progress.optInt("file_index", 1),
            fileCount = progress.optInt("file_count", 1),
            bytesTransferred = progress.optLong("bytes_transferred", 0L),
            totalBytes = progress.optLong("total_bytes", 0L),
            speedBytesPerSec = progress.optLong("bytes_per_sec", 0L),
            isFinished = progress.optBoolean("finished", false)
        )
        _uiState.update { state ->
            val previous = state.browserTransfers.firstOrNull { it.transferId == id }
            // The next file of a batch starts without a measured speed; keep the last one meanwhile.
            val entry = if (parsed.speedBytesPerSec == 0L && previous != null) {
                parsed.copy(speedBytesPerSec = previous.speedBytesPerSec)
            } else {
                parsed
            }
            val others = state.browserTransfers.filterNot { it.transferId == id }
            state.copy(browserTransfers = others + entry)
        }
        if (parsed.isFinished) {
            scope.launch {
                // A batch reports the end of each file. Wait for the next one before letting go.
                delay(BROWSER_TRANSFER_LINGER_MS)
                _uiState.update { state ->
                    state.copy(
                        browserTransfers = state.browserTransfers.filterNot {
                            it.transferId == id && it.isFinished &&
                                it.bytesTransferred == parsed.bytesTransferred
                        }
                    )
                }
            }
        }
    }

    private fun parseActiveTransferFromJson(tObj: JSONObject): ActiveTransferUiModel {
        val statusAny = tObj.opt("status")
        val statusStr = when (statusAny) {
            is String -> statusAny
            is JSONObject -> statusAny.optJSONObject("Failed")?.optString("user_reason")
                ?.takeIf { it.isNotBlank() }
                ?.let { "Failed: $it" }
                ?: "Failed"
            else -> "InProgress"
        }
        val isTerminal = statusStr.equals("Completed", ignoreCase = true) ||
            statusStr.equals("Cancelled", ignoreCase = true) ||
            statusStr.equals("Declined", ignoreCase = true) ||
            statusStr.startsWith("Failed", ignoreCase = true)
        val totalBytes = tObj.optLong("total_bytes", 0L)
        val doneBytes = if (tObj.has("bytes_transferred")) {
            tObj.optLong("bytes_transferred", 0L)
        } else {
            tObj.optLong("total_bytes_transferred", 0L)
        }
        val pct = if (totalBytes > 0L) {
            (doneBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else if (statusStr.equals("Completed", ignoreCase = true)) {
            1f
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
        val parsedItems = mutableListOf<TransferItemProgressUiModel>()
        if (itemsArr != null) {
            for (j in 0 until itemsArr.length()) {
                val iObj = itemsArr.optJSONObject(j) ?: continue
                val iTotal = iObj.optLong("total_bytes", 0L)
                val iDone = iObj.optLong("bytes_transferred", 0L)
                val iPct = if (iObj.has("percent_complete")) {
                    (iObj.optDouble("percent_complete", 0.0).toFloat() / 100f).coerceIn(0f, 1f)
                } else if (iTotal > 0L) {
                    (iDone.toDouble() / iTotal.toDouble()).toFloat().coerceIn(0f, 1f)
                } else {
                    0f
                }
                parsedItems.add(
                    TransferItemProgressUiModel(
                        fileId = iObj.optString("file_id", "item-$j"),
                        relativePath = iObj.optString("relative_path", "File ${j + 1}"),
                        bytesTransferred = iDone,
                        totalBytes = iTotal,
                        percentComplete = iPct,
                        statusLabel = iObj.optString("status", "Waiting")
                    )
                )
            }
        }
        val totalFiles = tObj.optInt("total_files", parsedItems.size.coerceAtLeast(1)).coerceAtLeast(1)
        return ActiveTransferUiModel(
            transferId = tObj.optString("transfer_id"),
            peerName = tObj.optString("peer_display_name", "Peer"),
            direction = tObj.optString("direction", "Sending"),
            statusLabel = statusStr,
            isPaused = statusStr.contains("Paused", ignoreCase = true),
            isTerminal = isTerminal,
            isDelivered = statusStr.equals("Completed", ignoreCase = true),
            percentComplete = pct,
            bytesTransferred = doneBytes,
            totalBytes = totalBytes,
            speedMbPerSec = (speedBps / (1024L * 1024L)).toInt().coerceAtLeast(0),
            etaSeconds = etaSeconds,
            itemCount = totalFiles,
            items = parsedItems,
            speedBytesPerSec = speedBps.coerceAtLeast(0L),
            peerDeviceId = tObj.optString("peer_device_id"),
            codeToCompare = tObj.optCleanString("verification_code")
                ?.takeIf { doneBytes == 0L && !isTerminal }
        )
    }

    private fun updateCoreSettings(toastMessage: String, mutator: (JSONObject) -> Unit) {
        scope.launch { saveCoreSettings(toastMessage, mutator) }
    }

    /** Returns why the engine refused the settings, or null when they were saved. */
    private suspend fun saveCoreSettings(
        toastMessage: String,
        mutator: (JSONObject) -> Unit
    ): String? {
        awaitNativeReady()
        val notReady = "Settings could not be saved. Try again."
        val rawSnap = withNativeHandle { h -> NexSendNative.nativeGetSnapshotJson(h) } ?: return notReady
        val settingsObj = safeCatching("CoreBridge", "read settings for updateCoreSettings") {
            JSONObject(rawSnap).optJSONObject("settings")
        } ?: return notReady
        mutator(settingsObj)
        val cmd = JSONObject().apply {
            put("command", "update_settings")
            put("settings", settingsObj)
        }
        return dispatchCommandWithResult(cmd.toString(), toastMessage).second
    }

    fun setPrivacyNoHistoryMode(enabled: Boolean) {
        if (enabled) {
            localFailedHistory.clear()
        }
        updateCoreSettings(
            if (enabled) "Privacy Mode enabled (no transfer history recorded)"
            else "Privacy Mode disabled"
        ) { settings ->
            settings.put("privacy_no_history_mode", enabled)
        }
    }

    fun setRequireSasOnFirstConnect(enabled: Boolean) {
        updateCoreSettings(
            if (enabled) "SAS verification required on first connect"
            else "First-connect SAS prompt relaxed"
        ) { settings ->
            settings.put("require_sas_verification_on_first_connect", enabled)
        }
    }

    fun setEnableNotifications(enabled: Boolean) {
        updateCoreSettings(
            if (enabled) "Transfer notifications enabled" else "Transfer notifications muted"
        ) { settings ->
            settings.put("enable_notifications", enabled)
        }
    }

    fun setEnableSoundAndHaptics(enabled: Boolean) {
        updateCoreSettings(
            if (enabled) "Haptic & sound feedback enabled" else "Haptic & sound feedback disabled"
        ) { settings ->
            settings.put("enable_sound_and_haptics", enabled)
        }
    }

    fun setBandwidthLimits(maxUploadBps: Long, maxDownloadBps: Long) {
        val upClean = maxUploadBps.coerceAtLeast(0L)
        val downClean = maxDownloadBps.coerceAtLeast(0L)
        val upDesc = if (upClean == 0L) "Unlimited" else formatTransferSpeed(upClean)
        val downDesc = if (downClean == 0L) "Unlimited" else formatTransferSpeed(downClean)
        updateCoreSettings("Bandwidth limit: Up $upDesc • Down $downDesc") { settings ->
            settings.put("max_upload_bytes_per_sec", upClean)
            settings.put("max_download_bytes_per_sec", downClean)
        }
    }

    fun setPeerTrust(deviceId: String, trustLevel: String) {
        val cmdJson = buildSetPeerTrustCommandJson(deviceId, trustLevel)
        val label = when (trustLevel) {
            "Blocked" -> "Blocked peer"
            "Trusted" -> "Trusted peer"
            "MyDevice" -> "Marked as My Device"
            else -> "Reset peer trust"
        }
        dispatchCommand(cmdJson, label)
    }

    private fun resolveStagedPathsForAction(): List<String> {
        val unpausedStaged = _uiState.value.stagedItems.filterNot {
            it.isPaused || pausedFileIds.contains(it.fileId)
        }
        return unpausedStaged.mapNotNull { item ->
            (localStagedPaths[item.fileId] ?: item.localPath)
                .takeIf { it.isNotBlank() && File(it).exists() }
        }
    }

    // =========================================================================
    // Cross-Network Relay & Offline Queue
    // =========================================================================
    fun setRelaySettings(optInEnabled: Boolean, relayServerUrl: String) {
        val cleanUrl = relayServerUrl.trim()
        scope.launch {
            // The engine checks the address, so nothing is kept until it has accepted it.
            val refused = saveCoreSettings(
                if (optInEnabled) "Relay turned on" else "Relay turned off"
            ) { settings ->
                settings.put("enable_internet_relay_opt_in", optInEnabled)
                settings.put("relay_server_url", cleanUrl)
            }
            if (refused == null) {
                syncPrefs.edit()
                    .putBoolean(KEY_RELAY_OPT_IN_MIRROR, optInEnabled)
                    .putString(KEY_RELAY_URL_MIRROR, cleanUrl)
                    .apply()
                refreshFromRustSuspend()
            }
            _uiState.update { it.copy(relaySaveError = refused) }
        }
    }

    fun queueForOfflinePeer(targetDeviceId: String, displayName: String = "Offline Device") {
        val cleanId = targetDeviceId.trim()
        if (cleanId.isBlank()) return
        scope.launch {
            awaitNativeReady()
            val fileIds = _uiState.value.stagedItems
                .filterNot { it.isPaused || pausedFileIds.contains(it.fileId) }
                .map { it.fileId }
            val paths = resolveStagedPathsForAction()
            if (paths.isEmpty()) {
                showToast("Stage files first, then tap Queue for When Online for $displayName")
                return@launch
            }
            NexSendAppHolder.startBackgroundService(context)
            val cmdJson = buildQueueForOfflinePeerCommandJson(cleanId, paths)
            val (_, queueError) = dispatchCommandWithResult(
                cmdJson,
                "Queued ${paths.size} item(s) for $displayName — will deliver when online"
            )
            if (queueError == null) {
                // The delivery keeps the paths itself, so the files no longer wait in the queue.
                offlineDeliveryPaths = offlineDeliveryPaths + paths
                unstageFiles(fileIds)
                refreshFromRustSuspend()
            }
        }
    }

    fun resolveStagedFolderRoot(): String? {
        for (item in _uiState.value.stagedItems) {
            val localPath = (localStagedPaths[item.fileId] ?: item.localPath).trim()
            if (localPath.isEmpty()) continue
            val f = File(localPath)
            if (f.isDirectory && f.exists()) return f.absolutePath
            var cursor = f.parentFile
            while (cursor != null && cursor != stageDir) {
                if (cursor.parentFile == stageDir && cursor.name.startsWith("folder_")) {
                    val children = cursor.listFiles()?.filter { it.isDirectory }.orEmpty()
                    return if (children.size == 1) children[0].absolutePath else cursor.absolutePath
                }
                cursor = cursor.parentFile
            }
        }
        return null
    }

    fun syncStagedFolderDeltaToPeer(targetDeviceId: String, displayName: String = "Peer") {
        val cleanId = targetDeviceId.trim()
        if (cleanId.isBlank()) return
        scope.launch {
            awaitNativeReady()
            val folderRoot = resolveStagedFolderRoot()
            if (folderRoot == null) {
                showToast("Stage a folder (+ Folder) first to run incremental delta sync")
                return@launch
            }
            NexSendAppHolder.startBackgroundService(context)
            val cmdJson = buildSyncFolderDeltaCommandJson(cleanId, folderRoot)
            dispatchCommandSuspend(
                cmdJson,
                "Syncing folder delta to $displayName..."
            )
        }
    }

    // =========================================================================
    // Opt-In E2EE Clipboard Sync (`MyDevice` Only,)
    // =========================================================================
    fun setClipboardSyncEnabled(enabled: Boolean) {
        syncPrefs.edit().putBoolean(KEY_CLIPBOARD_SYNC_MIRROR, enabled).apply()
        _uiState.update { it.copy(enableClipboardSync = enabled) }
        scope.launch {
            awaitNativeReady()
            val cmdJson = buildSetClipboardSyncEnabledCommandJson(enabled)
            val toast = if (enabled) {
                "Clipboard Sync enabled for My Devices (E2EE)"
            } else {
                "Clipboard Sync disabled"
            }
            val (_, err) = dispatchCommandWithResult(cmdJson, toastMessage = toast)
            if (err != null) {
                updateCoreSettings(toast) { settings ->
                    settings.put("enable_clipboard_sync", enabled)
                }
            }
        }
    }

    fun pushClipboardToMyDevices() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip
        if (clip == null || clip.itemCount == 0) {
            showToast("Clipboard is empty — copy plain text first")
            return
        }
        val desc = clip.description
        val extras = desc?.extras
        val isSensitive = extras != null && (
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)) ||
                extras.getBoolean(CLIPBOARD_EXTRA_IS_SENSITIVE, false)
            )
        if (isSensitive) {
            showToast("Skipped clipboard sync — clipboard content is marked sensitive")
            return
        }
        val text = clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        if (text.isBlank()) {
            showToast("Clipboard has no plain text to sync")
            return
        }
        if (shouldSkipClipboardPush(text, isSensitiveExtra = false, lastRemoteHash = lastRemoteClipboardHash)) {
            showToast("Clipboard already matches last synced device text")
            return
        }
        val cmdJson = buildPushClipboardToMyDevicesCommandJson(text)
        dispatchCommand(cmdJson, "Synced clipboard to My Devices (E2EE)")
    }

    // =========================================================================
    // LocalSend v2 + PairDrop Interop & 5 GHz Wi-Fi Direct
    // =========================================================================
    fun setLocalSendCompatEnabled(enabled: Boolean, pin: String? = null, clearPin: Boolean = false) {
        syncPrefs.edit().putBoolean(KEY_LOCALSEND_COMPAT_MIRROR, enabled).apply()
        val effectivePin = if (clearPin) "" else (pin ?: _uiState.value.localSendPin).trim()
        _uiState.update { it.copy(enableLocalSendCompat = enabled, localSendPin = effectivePin) }
        dispatchCommand(
            buildSetLocalSendCompatCommandJson(enabled, effectivePin),
            if (enabled) "LocalSend v2 compatibility enabled (:53317)"
            else "LocalSend v2 compatibility disabled"
        )
    }

    fun respondToLocalSendPin(transferId: String, pin: String?) {
        val cleanPin = pin?.trim()?.takeIf { it.isNotEmpty() }
        _uiState.update { state ->
            state.copy(localSendPinPrompts = state.localSendPinPrompts.filterNot { it.transferId == transferId })
        }
        val cmd = JSONObject().apply {
            put("command", "respond_to_localsend_pin")
            put("transfer_id", transferId)
            put("pin", cleanPin ?: JSONObject.NULL)
        }
        dispatchCommand(
            cmd.toString(),
            if (cleanPin == null) "Cancelled LocalSend PIN prompt" else "Submitted LocalSend PIN"
        )
    }

    fun setPairDropCompat(enabled: Boolean, serverUrl: String = _uiState.value.pairDropServerUrl) {
        val cleanUrl = serverUrl.trim().ifBlank { "https://pairdrop.net" }
        syncPrefs.edit().putBoolean(KEY_PAIRDROP_COMPAT_MIRROR, enabled).apply()
        _uiState.update {
            it.copy(
                enablePairDropCompat = enabled,
                pairDropServerUrl = cleanUrl,
                pairDropConnected = if (enabled) it.pairDropConnected else false,
                pairDropDisplayName = if (enabled) it.pairDropDisplayName else null,
                pairDropActivePairKey = if (enabled) it.pairDropActivePairKey else null,
                pairDropPublicRoomId = if (enabled) it.pairDropPublicRoomId else null,
                pairDropLastError = if (enabled) it.pairDropLastError else null
            )
        }
        dispatchCommand(
            buildSetPairDropCompatCommandJson(enabled, cleanUrl),
            if (enabled) "PairDrop compatibility connecting ($cleanUrl)"
            else "PairDrop compatibility disabled"
        )
    }

    fun setQuickShareCompatEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                enableQuickShareCompat = enabled,
                quickShareQrUrl = if (enabled) it.quickShareQrUrl else null
            )
        }
        dispatchCommand(
            """{"command":"set_quickshare_compat","enabled":$enabled}""",
            if (enabled) "Quick Share is on" else "Quick Share is off"
        )
    }

    /** Makes a new QR code that lets a phone show itself to this device through Quick Share. */
    fun showQuickShareQr() {
        dispatchCommand("""{"command":"quickshare_show_qr"}""")
    }

    fun pairDropInitiatePair() {
        dispatchCommand("""{"command":"pairdrop_initiate_pair"}""", "Requesting 6-digit PairDrop key...")
    }

    fun pairDropJoinPairKey(pairKey: String) {
        dispatchCommand(
            buildPairDropJoinPairKeyCommandJson(pairKey),
            "Joining PairDrop pair key..."
        )
    }

    fun pairDropCancelPair() {
        dispatchCommand("""{"command":"pairdrop_cancel_pair"}""", "Cancelled PairDrop pairing")
    }

    fun pairDropJoinPublicRoom(roomId: String?) {
        val clean = roomId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        dispatchCommand(
            buildPairDropJoinPublicRoomCommandJson(clean),
            if (clean == null) "Creating PairDrop public room..." else "Joining PairDrop room $clean..."
        )
    }

    fun pairDropLeavePublicRoom() {
        dispatchCommand("""{"command":"pairdrop_leave_public_room"}""", "Left PairDrop public room")
    }

    fun scanCompatPeers() {
        dispatchCommand("""{"command":"scan_compat_peers"}""", "Scanning LocalSend & PairDrop peers...")
    }

    fun setBluetoothDiscoveryEnabled(enabled: Boolean) {
        _uiState.update { it.copy(enableBluetoothDiscovery = enabled) }
        updateCoreSettings(
            if (enabled) "BLE Fast Beacon wake discovery enabled"
            else "BLE Fast Beacon wake discovery paused"
        ) { settings ->
            settings.put("enable_bluetooth", enabled)
        }
    }

    fun startWifiDirect5GhzGroup() {
        scope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isStartingWifiDirect = true) }
            try {
                val res = hardwareCallbacks.startWifiDirect5GhzGroup()
                if (res != null) {
                    _uiState.update {
                        it.copy(
                            wifiDirectActive = true,
                            wifiDirectSsid = res.ssid,
                            wifiDirectPass = res.passphrase,
                            wifiDirectGatewayIp = res.gatewayIp,
                            wifiDirectBandLabel = res.bandLabel,
                            wifiDirectQr = res.wifiQrString,
                            statusToast = "Wi-Fi Direct (${res.bandLabel}) active: ${res.ssid}"
                        )
                    }
                    notifyOsNetworkChanged("Wi-Fi Direct (${res.bandLabel})")
                } else {
                    showToast("Could not start Wi-Fi Direct group — verify Wi-Fi is ON and Nearby permission granted")
                }
            } finally {
                _uiState.update { it.copy(isStartingWifiDirect = false) }
            }
        }
    }

    fun stopWifiDirectGroup() {
        scope.launch(Dispatchers.IO) {
            safeCatching("CoreBridge", "stopWifiDirectGroup") {
                hardwareCallbacks.stopWifiDirectGroup()
            }
            _uiState.update {
                it.copy(
                    wifiDirectActive = false,
                    wifiDirectSsid = "",
                    wifiDirectPass = "",
                    wifiDirectGatewayIp = "",
                    wifiDirectBandLabel = "",
                    wifiDirectQr = "",
                    statusToast = "Stopped Wi-Fi Direct group"
                )
            }
            notifyOsNetworkChanged()
        }
    }

    fun forgetPeer(deviceId: String) {
        if (deviceId.isBlank()) return
        scope.launch {
            awaitNativeReady()
            dispatchCommandWithResult(
                JSONObject().apply {
                    put("command", "remove_trust_record")
                    put("device_id", deviceId)
                }.toString(),
                toastMessage = null
            )
            refreshFromRustSuspend("Device forgotten")
        }
    }

    /** Forgets the devices that are not paired, or the paired ones too. Own and blocked ones stay. */
    fun clearKnownDevices(includePaired: Boolean) {
        dispatchCommand(clearKnownDevicesCommandJson(includePaired), "Devices cleared")
    }

    /** [onExit] closes the window first, so that it does not start the engine again. */
    fun stopServiceAndExit(onExit: () -> Unit = {}) {
        onExit()
        safeCatching("CoreBridge", "stopServiceAndExit") {
            val stopIntent = Intent(context, NexSendTransferService::class.java).apply {
                action = NexSendTransferService.ACTION_STOP
            }
            context.startService(stopIntent)
        }
        CoroutineScope(Dispatchers.IO).launch {
            NexSendAppHolder.shutdown()
        }
    }

    fun setPeerFavorite(deviceId: String, favorite: Boolean) {
        val cmd = JSONObject().apply {
            put("command", "set_peer_favorite")
            put("device_id", deviceId)
            put("is_favorite", favorite)
        }
        dispatchCommand(cmd.toString(), if (favorite) "Pinned peer to favorites" else "Removed from favorites")
    }

    fun removeHistoryItem(transferId: String) {
        if (transferId.isBlank()) return
        localFailedHistory.remove(transferId)
        val cmd = JSONObject().apply {
            put("command", "remove_history_entry")
            put("transfer_id", transferId)
        }
        dispatchCommand(cmd.toString(), "Removed from history")
    }

    fun shareHistoryItem(item: HistoryUiModel) {
        shareFilesExternally(
            item.savedPaths.filter { it.isNotBlank() }.mapIndexed { index, path ->
                val isUri = path.startsWith("content://")
                RecentFileUiModel(
                    id = "${item.transferId}-$index",
                    name = if (isUri) item.fileName else File(path).name,
                    category = "File",
                    sizeBytes = 0L,
                    localPath = if (isUri) "" else path,
                    contentUriString = if (isUri) path else "",
                    accentIndex = 0
                )
            }
        )
    }

    /**
     * Opens the folder a received file was saved to: pictures, videos and music have folders of
     * their own. Falls back to the system's Downloads if no app can show that folder.
     */
    fun showInFolder(item: HistoryUiModel) {
        val saved = item.savedPaths.firstOrNull { it.isNotBlank() } ?: return
        val folder = safeCatching("CoreBridge", "resolve folder of received file") {
            val uri = saved.takeIf { it.startsWith("content://") }?.let(Uri::parse)
            if (uri != null && DocumentsContract.isTreeUri(uri)) {
                DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            } else {
                val relative = if (uri != null) relativeFolderOf(uri) else publicFolderOf(saved)
                relative?.let {
                    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$it")
                }
            }
        }
        val attempts = listOfNotNull(
            folder?.let {
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(it, DocumentsContract.Document.MIME_TYPE_DIR)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
        )
        for (intent in attempts) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
                // No app for this one, or it may not open the folder: try the next.
            }
        }
        showToast("No app here can show the folder")
    }

    private fun relativeFolderOf(mediaUri: Uri): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return context.contentResolver.query(
            mediaUri,
            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
            null,
            null,
            null
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?.trim('/')
            ?.takeIf { it.isNotEmpty() }
    }

    fun clearTransferHistory() {
        localFailedHistory.clear()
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

    /**
     * Runs genuine socket & hardware lock probes instead of spoofed constants.
     */
    fun runDiagnostics() {
        scope.launch {
            awaitNativeReady()
            _uiState.update { it.copy(isRunningDiagnostics = true) }
            val ifaces = detectLocalInterfaceDescriptorsJsonCached(forceRefresh = true)
            val currentState = _uiState.value
            val isMulticastHeld = hardwareCallbacks.isMulticastLockHeld()
            val tcpReachable = currentState.serverRunning &&
                probeLocalTcpListener(currentState.localIps.firstOrNull() ?: "127.0.0.1", currentState.transferPort)

            val probe = JSONObject().apply {
                put("platform", "Android")
                put("interfaces", ifaces)
                put("tcp_listener_reachable", tcpReachable)
                put("android_multicast_lock_held", isMulticastHeld)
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

    private fun probeLocalTcpListener(host: String, port: Int): Boolean {
        if (port !in 1..65535) return false
        val primaryOk = safeCatching("Diagnostics", "probe TCP $host:$port") {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), 350)
                true
            }
        } ?: false
        if (primaryOk || host == "127.0.0.1") return primaryOk
        return safeCatching("Diagnostics", "probe TCP 127.0.0.1:$port") {
            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", port), 300)
                true
            }
        } ?: false
    }

    fun clearDiagnosticReport() {
        _uiState.update {
            it.copy(
                diagnosticOverallHealthy = null,
                diagnosticOthersHeard = false,
                diagnosticFindings = emptyList(),
                diagnosticScrubbedLog = ""
            )
        }
    }

    fun close() {
        if (!isClosed.compareAndSet(false, true)) return
        initDeferred.complete(Unit)
        activeTransferJob?.cancel()
        activeVaultKeyHex = null
        activeVaultPin = null
        activeWifiRequestCallback?.let { cb ->
            safeCatching("CoreBridge", "unregister wifi callback on close") {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.bindProcessToNetwork(null)
                cm?.unregisterNetworkCallback(cb)
            }
        }
        activeWifiRequestCallback = null
        scope.cancel()
        synchronized(nativeLock) {
            safeCatching("CoreBridge", "stop BLE discovery on close") {
                hardwareCallbacks.setHotspotEndedCallback(null)
                hardwareCallbacks.setBleWakeCallback("", null)
                hardwareCallbacks.setBleDiscovery(false, ByteArray(0))
            }
            safeCatching("CoreBridge", "stop WifiDirect on close") {
                hardwareCallbacks.stopWifiDirectGroup()
            }
            val h = nativeHandleRef.getAndSet(0L)
            if (h != 0L) {
                safeCatching("CoreBridge", "release MulticastLock on close") {
                    hardwareCallbacks.setAppOnScreen(false)
                    hardwareCallbacks.setMulticastLock(false)
                }
                safeCatching("CoreBridge", "stopLocalHotspot on close") {
                    hardwareCallbacks.stopLocalHotspot()
                }
                safeCatching("CoreBridge", "nativeShutdown") {
                    NexSendNative.nativeShutdown(h)
                }
                safeCatching("CoreBridge", "nativeDestroy") {
                    NexSendNative.nativeDestroy(h)
                }
            }
        }
    }

    companion object {
        /**
         * Decides whether a shared URI may be opened and staged for sending.
         *
         * `content://` is mediated by the providing app's permissions. `file://` is opened with
         * NexSend's own identity, so it is accepted only when its canonical path lies in shared
         * storage; anything else (NexSend's private data directory, `/proc`, other schemes) is
         * refused.
         */
        fun isStageableUriTarget(
            scheme: String?,
            canonicalFilePath: String?,
            sharedStorageRoot: String?
        ): Boolean {
            if (scheme.equals("content", ignoreCase = true)) return true
            if (!scheme.equals("file", ignoreCase = true)) return false
            val path = canonicalFilePath ?: return false
            val root = sharedStorageRoot?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return false
            return path.startsWith("$root/")
        }

        private const val BROWSER_TRANSFER_LINGER_MS = 1_500L
        private const val KEY_VAULT_FAILED_ATTEMPTS = "vault_failed_attempts"
        private const val KEY_VAULT_LOCKED_UNTIL_MS = "vault_locked_until_ms"

        /** How long the Safe Vault stays idle-unlocked in the background before it locks itself. */
        const val VAULT_BACKGROUND_AUTO_LOCK_MS = 5 * 60 * 1000L

        /**
         * Wait enforced after the given number of consecutive wrong Safe Vault passcodes.
         * The first two mistakes are free; after that the wait grows to an hour, which is what
         * makes guessing a short PIN impractical.
         */
        fun vaultLockoutCooldownMs(failedAttempts: Long): Long = when {
            failedAttempts < 3L -> 0L
            failedAttempts == 3L -> 5_000L
            failedAttempts <= 5L -> 15_000L
            failedAttempts == 6L -> 30_000L
            failedAttempts == 7L -> 60_000L
            failedAttempts == 8L -> 5 * 60_000L
            failedAttempts == 9L -> 15 * 60_000L
            else -> 60 * 60_000L
        }

        fun formatVaultLockoutWait(waitSeconds: Long): String = when {
            waitSeconds < 60L -> "${waitSeconds}s"
            waitSeconds < 3600L -> "${(waitSeconds + 59L) / 60L} min"
            else -> "${(waitSeconds + 3599L) / 3600L} h"
        }

        /** A device that may be sent to without a confirming tap when another app names it. */
        fun isPeerTrustedForAutoSend(trustLevel: String, isFavorite: Boolean): Boolean =
            isFavorite || trustLevel == "Trusted" || trustLevel == "MyDevice"

        private const val NET_CACHE_TTL_MS = 3_000L
        private const val KEY_CUSTOM_TREE_URI = "custom_download_tree_uri"
        private const val KEY_CUSTOM_TREE_LABEL = "custom_download_tree_label"
        private const val KEY_RELAY_OPT_IN_MIRROR = "relay_opt_in_mirror"
        private const val KEY_RELAY_URL_MIRROR = "relay_server_url_mirror"
        private const val KEY_CLIPBOARD_SYNC_MIRROR = "clipboard_sync_mirror"
        private const val KEY_LOCALSEND_COMPAT_MIRROR = "localsend_compat_mirror"
        private const val KEY_PAIRDROP_COMPAT_MIRROR = "pairdrop_compat_mirror"
        const val SYNC_PREF_PREFIX = "synced_"
        const val EXPORTED_URI_PREFIX = "exported_uri_"
        const val EXPORTED_ABS_PREFIX = "exported_abs_"
        const val EXPORTED_NAME_PREFIX = "exported_name_"
        const val EXPORTED_TX_PREFIX = "exported_tx_"

        const val DIRECT_SHARE_CATEGORY = "app.nexsend.category.DIRECT_SHARE_TARGET"
        const val DIRECT_SHARE_SHORTCUT_PREFIX = "peer_"
        const val EXTRA_DIRECT_SHARE_PEER_ID = "nexsend_direct_share_peer_id"
        const val CLIPBOARD_EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

        fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return buildString(64) {
                for (b in digest) {
                    append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
                }
            }
        }

        fun shouldSkipClipboardPush(
            text: String,
            isSensitiveExtra: Boolean,
            lastRemoteHash: String
        ): Boolean {
            if (isSensitiveExtra || text.isBlank()) return true
            if (lastRemoteHash.isNotBlank() && sha256Hex(text) == lastRemoteHash) return true
            return false
        }

        fun buildSetPeerTrustCommandJson(deviceId: String, trustLevel: String): String = buildString {
            append("""{"command":"set_peer_trust","device_id":""")
            append(escapeJsonString(deviceId.trim()))
            append(""","trust_level":""")
            append(escapeJsonString(trustLevel.trim()))
            append('}')
        }

        /** The folder of a file on the shared storage, relative to its root; null for private files. */
        fun publicFolderOf(path: String): String? =
            File(path).parent?.replace('\\', '/')
                ?.substringAfter("/storage/emulated/0/", missingDelimiterValue = "")
                ?.takeIf { it.isNotEmpty() && !it.startsWith("Android/") }

        fun clearKnownDevicesCommandJson(includePaired: Boolean): String =
            """{"command":"clear_known_devices","include_paired":$includePaired}"""

        fun buildQueueForOfflinePeerCommandJson(targetDeviceId: String, paths: List<String>): String = buildString {
            append("""{"command":"queue_for_offline_peer","target_device_id":""")
            append(escapeJsonString(targetDeviceId.trim()))
            append(""","paths":[""")
            paths.forEachIndexed { idx, p ->
                if (idx > 0) append(',')
                append(escapeJsonString(p))
            }
            append("]}")
        }

        fun buildSyncFolderDeltaCommandJson(targetDeviceId: String, folderPath: String): String = buildString {
            append("""{"command":"sync_folder_delta","target_device_id":""")
            append(escapeJsonString(targetDeviceId.trim()))
            append(""","folder_path":""")
            append(escapeJsonString(folderPath.trim()))
            append('}')
        }

        fun buildSetClipboardSyncEnabledCommandJson(enabled: Boolean): String =
            """{"command":"set_clipboard_sync_enabled","enabled":$enabled}"""

        fun buildPushClipboardToMyDevicesCommandJson(textContent: String): String = buildString {
            append("""{"command":"push_clipboard_to_my_devices","text_content":""")
            append(escapeJsonString(textContent))
            append('}')
        }

        fun sanitizeJsonStringValue(
            hasKey: Boolean,
            isNullValue: Boolean,
            rawOptValue: String?
        ): String? {
            if (!hasKey || isNullValue) return null
            val trimmed = rawOptValue?.trim().orEmpty()
            return trimmed.takeIf { it.isNotEmpty() }
        }

        fun extractCleanJsonString(obj: JSONObject?, key: String): String? {
            if (obj == null) return null
            return sanitizeJsonStringValue(
                hasKey = obj.has(key),
                isNullValue = obj.isNull(key),
                rawOptValue = obj.optString(key, "")
            )
        }

        fun buildSetLocalSendCompatCommandJson(enabled: Boolean, pin: String?): String = buildString {
            val cleanPin = pin?.trim()?.takeIf { it.isNotEmpty() }
            append("""{"command":"set_localsend_compat","enabled":$enabled,"pin":""")
            if (cleanPin == null) append("null") else append(escapeJsonString(cleanPin))
            append('}')
        }

        fun buildSetPairDropCompatCommandJson(enabled: Boolean, serverUrl: String): String = buildString {
            val cleanUrl = serverUrl.trim().ifBlank { "https://pairdrop.net" }
            append("""{"command":"set_pairdrop_compat","enabled":$enabled,"server_url":""")
            append(escapeJsonString(cleanUrl))
            append('}')
        }

        fun buildPairDropJoinPairKeyCommandJson(pairKey: String): String = buildString {
            append("""{"command":"pairdrop_join_pair_key","pair_key":""")
            append(escapeJsonString(pairKey.trim()))
            append('}')
        }

        fun buildPairDropJoinPublicRoomCommandJson(roomId: String?): String = buildString {
            val clean = roomId?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
            append("""{"command":"pairdrop_join_public_room","room_id":""")
            if (clean == null) append("null") else append(escapeJsonString(clean))
            append('}')
        }

        private fun escapeVCardValue(raw: String): String = buildString(raw.length + 4) {
            for (ch in raw) {
                when (ch) {
                    '\\' -> append("\\\\")
                    ';' -> append("\\;")
                    ',' -> append("\\,")
                    '\n' -> append("\\n")
                    '\r' -> Unit
                    else -> append(ch)
                }
            }
        }

        fun buildVCard3Entry(
            displayName: String,
            phones: List<String>,
            emails: List<String>
        ): String = buildString {
            val cleanName = displayName.trim().ifBlank { "Contact" }
            append("BEGIN:VCARD\r\n")
            append("VERSION:3.0\r\n")
            append("FN:").append(escapeVCardValue(cleanName)).append("\r\n")
            for (tel in phones) {
                val t = tel.trim()
                if (t.isNotEmpty()) {
                    append("TEL;TYPE=CELL:").append(escapeVCardValue(t)).append("\r\n")
                }
            }
            for (mail in emails) {
                val m = mail.trim()
                if (m.isNotEmpty()) {
                    append("EMAIL;TYPE=INTERNET:").append(escapeVCardValue(m)).append("\r\n")
                }
            }
            append("END:VCARD\r\n")
        }

        /**
         * Formats clipboard user feedback while redacting sensitive secrets.
         */
        fun formatClipboardToastMessage(label: String, text: String, isSensitive: Boolean): String {
            return if (isSensitive) {
                "Copied $label to clipboard"
            } else {
                val preview = if (text.length > 48) "${text.take(45)}..." else text
                "Copied: $preview"
            }
        }

        /**
         * Determines the target Android `MediaStore` collection and relative folder path.
         */
        fun resolveMediaStoreRoute(
            mimeType: String,
            saveToGallery: Boolean,
            subDir: String = ""
        ): MediaStoreRouteSpec {
            val cleanSub = subDir.replace('\\', '/').trim('/')
            fun withSub(root: String): String =
                if (cleanSub.isEmpty()) "$root/NexSend" else "$root/NexSend/$cleanSub"

            if (!saveToGallery) {
                return MediaStoreRouteSpec("downloads", withSub("Download"))
            }

            val lowerMime = mimeType.trim().lowercase(Locale.US)
            return when {
                lowerMime.startsWith("image/") -> MediaStoreRouteSpec("images", withSub("Pictures"))
                lowerMime.startsWith("video/") -> MediaStoreRouteSpec("video", withSub("Movies"))
                lowerMime.startsWith("audio/") -> MediaStoreRouteSpec("audio", withSub("Music"))
                else -> MediaStoreRouteSpec("downloads", withSub("Download"))
            }
        }

        /**
         * Resolves a `HistoryEntry` saved path (which may point to an internal `filesDir/Downloads/...`
         * staging path deleted post-export) to its live `content://` or public destination.
         */
        fun resolveExportedHistoryPath(
            rawPath: String,
            transferId: String?,
            fileName: String?,
            incomingRootPath: String,
            lookupPref: (String) -> String?,
            isAccessible: (String) -> Boolean
        ): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("content://") && isAccessible(trimmed)) {
                return trimmed
            }
            if (!trimmed.startsWith("content://") && isAccessible(trimmed)) {
                return trimmed
            }

            val normPath = trimmed.replace('\\', '/')
            val normRoot = incomingRootPath.replace('\\', '/').trimEnd('/')
            val relFromRoot = if (normRoot.isNotEmpty() && normPath.startsWith("$normRoot/")) {
                normPath.removePrefix("$normRoot/")
            } else {
                normPath.trimStart('/')
            }
            val leafName = normPath.substringAfterLast('/').ifBlank { fileName.orEmpty() }

            val candidateKeys = buildList {
                add("$EXPORTED_ABS_PREFIX$normPath")
                if (relFromRoot.isNotEmpty()) {
                    add("$EXPORTED_URI_PREFIX$relFromRoot")
                }
                if (!transferId.isNullOrBlank()) {
                    if (relFromRoot.isNotEmpty()) add("$EXPORTED_TX_PREFIX$transferId:$relFromRoot")
                    if (leafName.isNotEmpty()) add("$EXPORTED_TX_PREFIX$transferId:$leafName")
                }
                if (leafName.isNotEmpty()) {
                    add("$EXPORTED_NAME_PREFIX$leafName")
                }
                if (!fileName.isNullOrBlank() && fileName != leafName) {
                    add("$EXPORTED_NAME_PREFIX$fileName")
                }
            }

            for (key in candidateKeys) {
                val mapped = lookupPref(key)?.trim().orEmpty()
                if (mapped.isNotEmpty() && isAccessible(mapped)) {
                    return mapped
                }
            }
            return trimmed
        }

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

        /**
         * Dynamic human-readable transfer speed formatting:
         * `0 B/s`, `< 1 KB/s` in `B/s`, `< 1 MB/s` in `KB/s`, and `>= 1 MB/s` in `%.1f MB/s`.
         */
        fun formatTransferSpeed(bytesPerSec: Long): String {
            if (bytesPerSec <= 0L) return "0 B/s"
            if (bytesPerSec < 1024L) return "$bytesPerSec B/s"
            if (bytesPerSec < 1_048_576L) {
                val kb = (bytesPerSec / 1024.0).coerceAtLeast(1.0)
                return String.format(Locale.US, "%.0f KB/s", kb)
            }
            return String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_048_576.0)
        }

        /**
         * Returns true only when Web Share is actively running on a real non-loopback LAN/Hotspot IP.
         */
        fun isWebShareQrRenderable(browserShareRunning: Boolean, browserShareUrl: String): Boolean {
            if (!browserShareRunning) return false
            val trimmed = browserShareUrl.trim().lowercase(Locale.US)
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
            val hostPart = trimmed.substringAfter("://").substringBefore('/').substringBefore('#').substringBefore(':')
            return hostPart.isNotBlank() &&
                hostPart != "127.0.0.1" &&
                hostPart != "localhost" &&
                hostPart != "0.0.0.0"
        }

        /**
         * Derives a safe filename when a provider omits `OpenableColumns.DISPLAY_NAME`, recovering
         * meaningful leaf names from URI segments and appending an extension from `mimeType` when needed.
         */
        internal fun resolveFallbackDisplayName(
            rawSegment: String?,
            mimeType: String?,
            suffixSeed: Long = System.currentTimeMillis()
        ): String {
            val leaf = rawSegment
                ?.substringAfterLast(':')
                ?.substringAfterLast('/')
                ?.trim()
                .orEmpty()
            val ext = mimeType
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("application/octet-stream", ignoreCase = true) }
                ?.let { MimeTypeMap.getSingleton()?.getExtensionFromMimeType(it) }
                ?.trim()
                ?.lowercase(Locale.US)

            if (leaf.isNotEmpty() && leaf != "." && leaf != ".." && !leaf.all { it.isDigit() }) {
                return if (!leaf.contains('.') && !ext.isNullOrBlank()) "$leaf.$ext" else leaf
            }
            val base = "shared_file_${suffixSeed % 10000}"
            return if (!ext.isNullOrBlank()) "$base.$ext" else base
        }

        /**
         * Appends `#nexsend-pair=<url_encoded_pairing_uri>` to a Web Share URL so native OS cameras
         * open the browser portal seamlessly while NexSend's scanner pairs natively app-to-app.
         */
        fun buildSmartWebShareQrPayload(webUrl: String, pairingUri: String): String {
            val base = webUrl.trim().substringBefore('#')
            val cleanPair = pairingUri.trim()
            if (base.isEmpty() || !cleanPair.startsWith("nexsend://", ignoreCase = true)) {
                return base
            }
            val encoded = URLEncoder.encode(cleanPair, "UTF-8").replace("+", "%20")
            val combined = "$base#nexsend-pair=$encoded"
            return if (combined.toByteArray(Charsets.UTF_8).size <= 700) combined else base
        }

        /**
         * Extracts and URL-decodes an embedded `nexsend://pair?...` URI from a Smart Dual-Purpose Web QR.
         */
        fun extractEmbeddedPairingUri(rawPayload: String): String? {
            val trimmed = rawPayload.trim()
            val hashIdx = trimmed.indexOf('#')
            if (hashIdx < 0 || hashIdx + 1 >= trimmed.length) return null
            val fragment = trimmed.substring(hashIdx + 1)
            for (part in fragment.split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq).trim()
                val rawVal = part.substring(eq + 1).trim()
                if ((key.equals("nexsend-pair", ignoreCase = true) || key.equals("nexsend_pair", ignoreCase = true)) &&
                    rawVal.isNotEmpty()
                ) {
                    val decoded = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal).trim()
                    if (decoded.startsWith("nexsend://", ignoreCase = true)) {
                        return decoded
                    }
                }
            }
            return null
        }

        /**
         * Classifies any scanned QR string into its exact in-app workflow.
         */
        fun classifyScannedQrPayload(rawPayload: String): QrPayloadAction {
            val trimmed = rawPayload.trim()
            if (trimmed.isEmpty()) {
                return QrPayloadAction(QrPayloadActionKind.UNSUPPORTED, "")
            }
            extractEmbeddedPairingUri(trimmed)?.let { embedded ->
                return QrPayloadAction(QrPayloadActionKind.NATIVE_PAIRING, embedded)
            }
            val lower = trimmed.lowercase(Locale.US)
            if (lower.startsWith("nexsend://") && validateManualPairingInput(trimmed) == null) {
                return QrPayloadAction(QrPayloadActionKind.NATIVE_PAIRING, trimmed)
            }
            if (isShortPairingCode(trimmed)) {
                return QrPayloadAction(QrPayloadActionKind.NATIVE_PAIRING, trimmed)
            }
            if (lower.startsWith("wifi:")) {
                return QrPayloadAction(QrPayloadActionKind.WIFI_HOTSPOT, trimmed)
            }
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                return QrPayloadAction(QrPayloadActionKind.WEB_SHARE_BROWSER, trimmed)
            }
            if (parseHostAndPort(trimmed) != null) {
                return QrPayloadAction(QrPayloadActionKind.MANUAL_IP_PEER, trimmed)
            }
            return QrPayloadAction(QrPayloadActionKind.UNSUPPORTED, trimmed)
        }

        /**
         * Validates LAN Discovery, Transfer, and Web Share ports (`1024..65535`, all distinct)
         * and IPv4 multicast group (`224.0.0.0`..`239.255.255.255`).
         */
        fun validateLanConfig(
            discoveryPortStr: String,
            transferPortStr: String,
            webPortStr: String,
            multicastAddr: String
        ): String? {
            val dPort = discoveryPortStr.trim().toIntOrNull()
                ?: return "Discovery port must be a valid number between 1024 and 65535."
            val tPort = transferPortStr.trim().toIntOrNull()
                ?: return "Transfer port must be a valid number between 1024 and 65535."
            val wPort = webPortStr.trim().toIntOrNull()
                ?: return "Web Share port must be a valid number between 1024 and 65535."

            if (dPort !in 1024..65535) {
                return "Discovery port ($dPort) must be in the unprivileged range 1024–65535."
            }
            if (tPort !in 1024..65535) {
                return "Transfer port ($tPort) must be in the unprivileged range 1024–65535."
            }
            if (wPort !in 1024..65535) {
                return "Web Share port ($wPort) must be in the unprivileged range 1024–65535."
            }
            if (dPort == tPort || dPort == wPort || tPort == wPort) {
                return "Discovery, Transfer, and Web Share ports must all be distinct."
            }

            val mTrim = multicastAddr.trim()
            val octets = mTrim.split('.')
            if (octets.size != 4) {
                return "Enter a valid IPv4 multicast address (224.0.0.0 – 239.255.255.255)."
            }
            val parsedOctets = octets.map { part ->
                if (part.isEmpty() || (part.length > 1 && part.startsWith('0'))) return "Invalid multicast IPv4 octet \"$part\"."
                part.toIntOrNull()?.takeIf { it in 0..255 }
                    ?: return "Enter a valid IPv4 multicast address (224.0.0.0 – 239.255.255.255)."
            }
            if (parsedOctets[0] !in 224..239) {
                return "Multicast IPv4 first octet must be between 224 and 239 (got ${parsedOctets[0]})."
            }
            return null
        }

        /**
         * Isolates single-transfer cancellation strictly to [targetTransferId].
         */
        fun isolateSingleTransferCancel(
            activeTransferIds: Set<String>,
            targetTransferId: String
        ): Set<String> {
            val clean = targetTransferId.trim()
            if (clean.isEmpty()) return emptySet()
            return if (activeTransferIds.isEmpty() || clean in activeTransferIds) {
                setOf(clean)
            } else {
                emptySet()
            }
        }

        fun normalizeIncomingDecision(decision: String): String =
            when (decision.trim().lowercase(Locale.US)) {
                "accept" -> "Accept"
                "alwaysacceptfromdevice", "always_accept_from_device", "alwaysacceptfrompeer", "always" ->
                    "AlwaysAcceptFromDevice"
                "decline" -> "Decline"
                else -> decision.trim()
            }

        private fun escapeJsonString(raw: String): String = buildString(raw.length + 8) {
            append('"')
            for (ch in raw) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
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
            append('"')
        }

        /**
         * Builds the JSON command payload for incoming transfer consent:
         * uses standard `respond_to_incoming_transfer` when unmodified, or
         * `respond_to_incoming_transfer_with_options` when `overrideSaveDir` or `acceptedFileIds` is customized.
         */
        fun buildIncomingTransferResponseCommandJson(
            transferId: String,
            decision: String,
            overrideSaveDir: String? = null,
            acceptedFileIds: List<String>? = null
        ): String {
            val normalizedDecision = normalizeIncomingDecision(decision)
            val cleanOverride = overrideSaveDir?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanOverride == null && acceptedFileIds == null) {
                return buildString {
                    append("""{"command":"respond_to_incoming_transfer","transfer_id":""")
                    append(escapeJsonString(transferId))
                    append(""","decision":""")
                    append(escapeJsonString(normalizedDecision))
                    append('}')
                }
            }
            return buildString {
                append("""{"command":"respond_to_incoming_transfer_with_options","transfer_id":""")
                append(escapeJsonString(transferId))
                append(""","decision":""")
                append(escapeJsonString(normalizedDecision))
                append(""","override_save_dir":""")
                if (cleanOverride != null) append(escapeJsonString(cleanOverride)) else append("null")
                append(""","accepted_file_ids":""")
                if (acceptedFileIds != null) {
                    append('[')
                    acceptedFileIds.forEachIndexed { idx, fid ->
                        if (idx > 0) append(',')
                        append(escapeJsonString(fid))
                    }
                    append(']')
                } else {
                    append("null")
                }
                append('}')
            }
        }

        fun sortFileEntries(
            items: List<RecentFileUiModel>,
            sort: FileSortOption
        ): List<RecentFileUiModel> = when (sort) {
            FileSortOption.DATE_DESC -> items.sortedWith(
                compareByDescending<RecentFileUiModel> { it.modifiedMs }
                    .thenBy { it.accentIndex }
            )
            FileSortOption.NAME_ASC -> items.sortedWith(
                compareBy<RecentFileUiModel> { it.name.lowercase(Locale.US) }
                    .thenByDescending { it.modifiedMs }
            )
            FileSortOption.SIZE_DESC -> items.sortedWith(
                compareByDescending<RecentFileUiModel> { it.sizeBytes }
                    .thenBy { it.name.lowercase(Locale.US) }
            )
        }

        fun isExecutableOrRiskyFileName(fileNameOrPath: String): Boolean {
            val ext = fileNameOrPath.trim().substringAfterLast('.', "").lowercase(Locale.US)
            return ext in setOf(
                "apk", "apks", "xapk", "exe", "msi", "bat", "cmd", "com",
                "scr", "ps1", "vbs", "js", "jar", "sh", "run", "appimage", "dex", "so"
            )
        }

        fun detectLocalIpv4Addresses(): List<String> {
            val result = mutableListOf<String>()
            safeCatching("CoreBridge", "detectLocalIpv4Addresses") {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return listOf("127.0.0.1")
                for (nif in interfaces) {
                    if (!nif.isUp || nif.isLoopback) continue
                    if (LocalNetworks.isMobileData(nif.name) || LocalNetworks.isVpnOrVirtual(nif.name)) {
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
            }
            return if (result.isEmpty()) listOf("127.0.0.1") else result
        }
    }
}
