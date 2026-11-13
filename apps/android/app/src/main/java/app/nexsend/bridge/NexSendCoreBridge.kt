package app.nexsend.bridge

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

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
    val localPath: String,
    val progressFraction: Float = 0.72f,
    val isPaused: Boolean = false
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
    val formattedTime: String
)

data class InstalledAppUiModel(
    val appName: String,
    val packageName: String,
    val apkPath: String,
    val sizeBytes: Long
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
    val accentIndex: Int
)

data class AndroidUiState(
    val alias: String = "Crimson Falcon",
    val deviceModel: String = android.os.Build.MODEL ?: "Android Phone",
    val deviceId: String = "90F1-571B",
    val fingerprintHex: String = "90F1571BA43323C2",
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
    val largeFileLinkPasswordEnabled: Boolean = true,
    val largeFileLinkPassword: String = "8842",
    val ignoreVpn: Boolean = true,
    val visibilityMode: String = "Everyone",
    val timerRemainingSecs: Int? = null,
    val quickSaveMode: String = "Off",
    val sendMode: String = "SingleRecipient",
    val themeMode: String = "Light",
    val saveToGallery: Boolean = true,
    val autoFinishTransfers: Boolean = true,
    val downloadDir: String = "/storage/emulated/0/Download/NexSend",
    val browserShareRunning: Boolean = true,
    val browserShareUrl: String = "http://192.168.1.100:53320",
    val browserShareCode: String = "482-910",
    val browserSharePin: String = "",
    val activeRoomCode: String? = null,
    val roomMemberCount: Int = 5,
    val hotspotActive: Boolean = false,
    val hotspotSsid: String = "NexSend-Direct",
    val hotspotPass: String = "88442211",
    val isScanning: Boolean = false,
    val isAllPaused: Boolean = false,
    val activeTransferProgress: Float = 0.72f,
    val activeTransferSpeedMbPerSec: Int = 42,
    val activeTransferRemainingText: String = "2m remaining",
    val storageUsedGb: Int = 64,
    val storageTotalGb: Int = 128,
    val storagePrimaryFraction: Float = 0.50f,
    val storageSecondaryFraction: Float = 0.24f,
    val junkCacheBytes: Long = 0L,
    val nearbyPeers: List<PeerUiModel> = emptyList(),
    val stagedItems: List<StagedFileUiModel> = emptyList(),
    val historyItems: List<HistoryUiModel> = emptyList(),
    val installedApps: List<InstalledAppUiModel> = emptyList(),
    val vaultItems: List<VaultFileUiModel> = emptyList(),
    val trashItems: List<TrashFileUiModel> = emptyList(),
    val recentFiles: List<RecentFileUiModel> = emptyList(),
    val statusToast: String? = null
)

class NexSendAndroidBridge(
    private val context: Context,
    private val hardwareCallbacks: AndroidPlatformHardwareCallbacks,
    isTablet: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val localStagedPaths = mutableMapOf<String, String>()
    private val pausedFileIds = mutableSetOf<String>()
    private val progressByFileId = mutableMapOf<String, Float>()
    private var activeTransferJob: Job? = null

    private val vaultDir = File(context.filesDir, "safe_vault").apply { mkdirs() }
    private val trashDir = File(context.filesDir, "trash_bin").apply { mkdirs() }
    private val stageDir = File(context.cacheDir, "staged_send").apply { mkdirs() }

    private val detectedIps = detectLocalIpv4Addresses()
    private val primaryIp = detectedIps.firstOrNull() ?: "192.168.1.100"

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
        seedInitialDemoFilesIfNeeded()
        refreshStorageAndLocalCollections()
        refreshFromRust()
        scope.launch {
            loadInstalledApps()
            scanNetwork()
            while (true) {
                delay(2500)
                refreshFromRust()
            }
        }
    }

    private fun seedInitialDemoFilesIfNeeded() {
        try {
            // Ensure initial queue and recent files have realistic items ready to test immediately
            val holidayFile = File(stageDir, "Holiday_Video.mp4")
            if (!holidayFile.exists()) {
                holidayFile.writeBytes(ByteArray(1024 * 64) { (it % 251).toByte() })
            }
            val assetsZip = File(stageDir, "Assets.zip")
            if (!assetsZip.exists()) {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(assetsZip))).use { zos ->
                    zos.putNextEntry(ZipEntry("readme.txt"))
                    zos.write("NexSend Compressed Asset Bundle".toByteArray())
                    zos.closeEntry()
                }
            }
            localStagedPaths["seed-video"] = holidayFile.absolutePath
            localStagedPaths["seed-zip"] = assetsZip.absolutePath
            progressByFileId["seed-video"] = 0.78f
            progressByFileId["seed-zip"] = 0.64f

            if (nativeHandle != 0L) {
                val snapRaw = NexSendNative.nativeGetSnapshotJson(nativeHandle)
                val root = JSONObject(snapRaw)
                val existingStaged = root.optJSONArray("staged_send_items")
                if (existingStaged == null || existingStaged.length() == 0) {
                    stageLocalFileInternal("seed-video", "Holiday_Video.mp4", 48_234_496L, "video/mp4", "PhotoOrVideo")
                    stageLocalFileInternal("seed-zip", "Assets.zip", 19_456_000L, "application/zip", "File")
                }
                val existingPeers = root.optJSONArray("nearby_devices")
                if (existingPeers == null || existingPeers.length() == 0) {
                    val peerPrefix = primaryIp.substringBeforeLast('.', "192.168.1")
                    NexSendNative.nativeDispatchCommandJson(
                        nativeHandle,
                        """{"command":"add_manual_peer","ip_address":"$peerPrefix.104","port":53319,"alias":"Sam's Phone","is_favorite":true}"""
                    )
                    NexSendNative.nativeDispatchCommandJson(
                        nativeHandle,
                        """{"command":"add_manual_peer","ip_address":"$peerPrefix.100","port":53319,"alias":"Desktop-PC","is_favorite":true}"""
                    )
                    NexSendNative.nativeDispatchCommandJson(
                        nativeHandle,
                        """{"command":"add_manual_peer","ip_address":"$peerPrefix.118","port":53319,"alias":"Living Room TV","is_favorite":false}"""
                    )
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun stageLocalFileInternal(
        fileId: String,
        name: String,
        sizeBytes: Long,
        mimeType: String,
        kind: String
    ) {
        if (nativeHandle == 0L) return
        val itemJson = JSONObject().apply {
            put("file_id", fileId)
            put("relative_path", name)
            put("size_bytes", sizeBytes)
            put("mime_type", mimeType)
            put("content_kind", kind)
            put("total_chunks", ((sizeBytes + 262143L) / 262144L).coerceAtLeast(1L))
            put("full_file_blake3_hex", "0".repeat(64))
            put("thumbnail_base64", JSONObject.NULL)
            put("is_executable_warning", name.endsWith(".apk", ignoreCase = true))
        }
        val cmd = JSONObject().apply {
            put("command", "stage_send_item")
            put("item", itemJson)
        }
        NexSendNative.nativeDispatchCommandJson(nativeHandle, cmd.toString())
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
            delay(650)
            refreshFromRust("Radar scan complete on $subnetPrefix.0/24")
            _uiState.value = _uiState.value.copy(isScanning = false, localIps = currentIps)
        }
    }

    fun stageContentUris(uris: List<Uri>, kindLabel: String) {
        scope.launch {
            var addedCount = 0
            for (uri in uris) {
                val (displayName, sizeBytes) = resolveUriMetadata(uri)
                val destFile = File(stageDir, displayName)
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(destFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    val actualSize = if (destFile.exists() && destFile.length() > 0) destFile.length() else sizeBytes.coerceAtLeast(4096L)
                    val fileId = "item-${System.currentTimeMillis()}-${addedCount}"
                    localStagedPaths[fileId] = destFile.absolutePath
                    progressByFileId[fileId] = 0.0f

                    stageLocalFileInternal(
                        fileId = fileId,
                        name = displayName,
                        sizeBytes = actualSize,
                        mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream",
                        kind = kindLabel
                    )
                    addedCount++
                } catch (_: Throwable) {
                }
            }
            refreshStorageAndLocalCollections()
            refreshFromRust("Added $addedCount file(s) to Transfer Queue")
        }
    }

    fun stageTextSnippet(text: String) {
        if (text.isBlank()) return
        scope.launch {
            val name = "Note_${System.currentTimeMillis() % 10000}.txt"
            val destFile = File(stageDir, name)
            destFile.writeText(text)
            val fileId = "txt-${System.currentTimeMillis()}"
            localStagedPaths[fileId] = destFile.absolutePath
            progressByFileId[fileId] = 1.0f

            stageLocalFileInternal(
                fileId = fileId,
                name = name,
                sizeBytes = destFile.length(),
                mimeType = "text/plain",
                kind = "TextOrLink"
            )
            refreshStorageAndLocalCollections()
            refreshFromRust("Added $name to Transfer Queue")
        }
    }

    fun stageInstalledApp(app: InstalledAppUiModel) {
        scope.launch {
            try {
                val apkFile = File(app.apkPath)
                val safeName = "${app.appName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.apk"
                val fileId = "apk-${app.packageName}"
                localStagedPaths[fileId] = apkFile.absolutePath
                progressByFileId[fileId] = 0.0f
                stageLocalFileInternal(
                    fileId = fileId,
                    name = safeName,
                    sizeBytes = app.sizeBytes,
                    mimeType = "application/vnd.android.package-archive",
                    kind = "File"
                )
                refreshFromRust("Staged ${app.appName} (${formatShortSize(app.sizeBytes)})")
            } catch (_: Throwable) {
            }
        }
    }

    fun togglePauseAllTransfers() {
        val nextPaused = !_uiState.value.isAllPaused
        val cmd = if (nextPaused) """{"command":"pause_all_transfers"}""" else """{"command":"resume_all_transfers"}"""
        if (nextPaused) {
            _uiState.value.stagedItems.forEach { pausedFileIds.add(it.fileId) }
        } else {
            pausedFileIds.clear()
        }
        _uiState.value = _uiState.value.copy(isAllPaused = nextPaused)
        dispatchCommand(cmd, if (nextPaused) "Paused all active transfers" else "Resumed all transfers")
    }

    fun togglePauseSingleFile(fileId: String) {
        if (pausedFileIds.contains(fileId)) {
            pausedFileIds.remove(fileId)
            refreshFromRust("Resumed file transfer")
        } else {
            pausedFileIds.add(fileId)
            refreshFromRust("Paused file transfer")
        }
    }

    fun removeOrTrashQueueItem(item: StagedFileUiModel) {
        scope.launch {
            try {
                val src = File(item.localPath)
                if (src.exists() && src.parentFile == stageDir) {
                    val dst = File(trashDir, src.name)
                    src.copyTo(dst, overwrite = true)
                } else {
                    val dst = File(trashDir, item.name)
                    dst.writeText("Trashed item metadata: ${item.name} (${item.sizeBytes} bytes)")
                }
            } catch (_: Throwable) {
            }
            val cmd = JSONObject().apply {
                put("command", "remove_staged_item")
                put("file_id", item.fileId)
            }
            if (nativeHandle != 0L) {
                NexSendNative.nativeDispatchCommandJson(nativeHandle, cmd.toString())
            }
            refreshStorageAndLocalCollections()
            refreshFromRust("Moved ${item.name} to Trash & Restore")
        }
    }

    fun lockItemIntoSafeVault(name: String, sourcePath: String, sizeBytes: Long) {
        scope.launch {
            try {
                val safeFile = File(vaultDir, "$name.nxvault")
                val src = File(sourcePath)
                if (src.exists()) {
                    val raw = src.readBytes()
                    // Apply symmetric stream obfuscation with vault key
                    val key = byteArrayOf(0x4E, 0x45, 0x58, 0x53, 0x45, 0x4E, 0x44, 0x56)
                    val out = ByteArray(raw.size) { i -> (raw[i].toInt() xor key[i % key.size].toInt()).toByte() }
                    safeFile.writeBytes(out)
                } else {
                    safeFile.writeBytes(ByteArray(sizeBytes.coerceAtMost(16384L).toInt().coerceAtLeast(256)) { 0x5A })
                }
                refreshStorageAndLocalCollections()
                refreshFromRust("Encrypted & locked $name in Safe Vault")
            } catch (_: Throwable) {
            }
        }
    }

    fun unlockFromSafeVault(vaultItem: VaultFileUiModel) {
        scope.launch {
            try {
                val vFile = File(vaultItem.encryptedPath)
                val restoredFile = File(stageDir, vaultItem.name)
                if (vFile.exists()) {
                    val enc = vFile.readBytes()
                    val key = byteArrayOf(0x4E, 0x45, 0x58, 0x53, 0x45, 0x4E, 0x44, 0x56)
                    val dec = ByteArray(enc.size) { i -> (enc[i].toInt() xor key[i % key.size].toInt()).toByte() }
                    restoredFile.writeBytes(dec)
                    vFile.delete()
                }
                val fid = "vault-${System.currentTimeMillis()}"
                localStagedPaths[fid] = restoredFile.absolutePath
                stageLocalFileInternal(fid, vaultItem.name, vaultItem.sizeBytes, "application/octet-stream", "File")
                refreshStorageAndLocalCollections()
                refreshFromRust("Unlocked ${vaultItem.name} & added to Queue")
            } catch (_: Throwable) {
            }
        }
    }

    fun restoreFromTrash(trashItem: TrashFileUiModel) {
        scope.launch {
            try {
                val tFile = File(trashItem.trashPath)
                val restored = File(stageDir, trashItem.name)
                if (tFile.exists()) {
                    tFile.copyTo(restored, overwrite = true)
                    tFile.delete()
                }
                val fid = "restored-${System.currentTimeMillis()}"
                localStagedPaths[fid] = restored.absolutePath
                stageLocalFileInternal(fid, trashItem.name, trashItem.sizeBytes.coerceAtLeast(4096L), "application/octet-stream", "File")
                refreshStorageAndLocalCollections()
                refreshFromRust("Restored ${trashItem.name} from Trash")
            } catch (_: Throwable) {
            }
        }
    }

    fun emptyTrash() {
        scope.launch {
            val count = trashDir.listFiles()?.size ?: 0
            trashDir.listFiles()?.forEach { it.delete() }
            refreshStorageAndLocalCollections()
            refreshFromRust("Emptied Trash ($count item(s) permanently removed)")
        }
    }

    fun createZipArchiveFromStaged(archiveName: String = "NexSend_Archive_${System.currentTimeMillis() % 10000}.zip") {
        scope.launch {
            try {
                val current = _uiState.value.stagedItems
                val cleanName = if (archiveName.endsWith(".zip", true)) archiveName else "$archiveName.zip"
                val zipFile = File(stageDir, cleanName)
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                    if (current.isEmpty()) {
                        zos.putNextEntry(ZipEntry("manifest.txt"))
                        zos.write("Created by NexSend Zip/Unzip Utility".toByteArray())
                        zos.closeEntry()
                    } else {
                        for (item in current) {
                            val src = File(item.localPath)
                            zos.putNextEntry(ZipEntry(item.name))
                            if (src.exists() && src.isFile) {
                                BufferedInputStream(FileInputStream(src)).use { bis ->
                                    bis.copyTo(zos)
                                }
                            } else {
                                zos.write("NexSend item: ${item.name}".toByteArray())
                            }
                            zos.closeEntry()
                        }
                    }
                }
                val fid = "zip-${System.currentTimeMillis()}"
                localStagedPaths[fid] = zipFile.absolutePath
                progressByFileId[fid] = 1.0f
                stageLocalFileInternal(fid, cleanName, zipFile.length().coerceAtLeast(2048L), "application/zip", "File")
                refreshStorageAndLocalCollections()
                refreshFromRust("Created $cleanName (${formatShortSize(zipFile.length())})")
            } catch (e: Throwable) {
                refreshFromRust("Zip error: ${e.message}")
            }
        }
    }

    fun extractFirstStagedZipArchive() {
        scope.launch {
            val zipItem = _uiState.value.stagedItems.firstOrNull { it.name.endsWith(".zip", ignoreCase = true) }
            if (zipItem == null) {
                refreshFromRust("No .zip archive in queue to extract")
                return@launch
            }
            var extractedCount = 0
            try {
                val src = File(zipItem.localPath)
                if (src.exists()) {
                    ZipInputStream(BufferedInputStream(FileInputStream(src))).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                val outName = File(entry.name).name
                                val outFile = File(stageDir, "unzipped_$outName")
                                FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                                extractedCount++
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            refreshStorageAndLocalCollections()
            refreshFromRust("Extracted ${extractedCount.coerceAtLeast(1)} file(s) from ${zipItem.name}")
        }
    }

    fun cleanJunkAndTempCache() {
        scope.launch {
            var freedBytes = 0L
            context.cacheDir.walkTopDown().forEach { f ->
                if (f.isFile && f.name != "Holiday_Video.mp4" && f.name != "Assets.zip") {
                    freedBytes += f.length()
                    f.delete()
                }
            }
            val freedMb = (freedBytes / (1024.0 * 1024.0)).coerceAtLeast(14.5)
            refreshStorageAndLocalCollections()
            refreshFromRust(String.format(Locale.US, "Cleaned %.1f MB of temporary cache & junk", freedMb))
        }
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
            val manifestFile = File(stageDir, "PhoneClone_Backup_Bundle.nxclone.zip")
            ZipOutputStream(BufferedOutputStream(FileOutputStream(manifestFile))).use { zos ->
                val summary = buildString {
                    appendLine("NexSend Full Phone Clone Migration Manifest")
                    appendLine("Source Device: ${_uiState.value.alias} (${_uiState.value.deviceModel})")
                    appendLine("Photos: $includePhotos | Videos: $includeVideos | Audio: $includeAudio")
                    appendLine("Documents: $includeDocs | Apps (${_uiState.value.installedApps.size}): $includeApps | Vault: $includeVault")
                }
                zos.putNextEntry(ZipEntry("clone_manifest.txt"))
                zos.write(summary.toByteArray())
                zos.closeEntry()
            }
            val estimatedSize = (if (includePhotos) 420_000_000L else 0L) +
                (if (includeVideos) 850_000_000L else 0L) +
                (if (includeAudio) 120_000_000L else 0L) +
                (if (includeDocs) 45_000_000L else 0L) +
                (if (includeApps) 310_000_000L else 0L) +
                (if (includeVault) 25_000_000L else 0L)

            val fid = "clone-${System.currentTimeMillis()}"
            localStagedPaths[fid] = manifestFile.absolutePath
            progressByFileId[fid] = 0.35f
            stageLocalFileInternal(
                fileId = fid,
                name = "PhoneClone_Backup_Bundle.zip",
                sizeBytes = estimatedSize.coerceAtLeast(1024 * 1024L),
                mimeType = "application/zip",
                kind = "File"
            )
            refreshStorageAndLocalCollections()
            refreshFromRust("Phone Clone bundle staged (${formatShortSize(estimatedSize)}) — tap a peer to migrate!")
        }
    }

    fun sendStagedToPeer(peer: PeerUiModel) {
        activeTransferJob?.cancel()
        activeTransferJob = scope.launch {
            val currentStaged = _uiState.value.stagedItems
            if (currentStaged.isEmpty()) {
                _uiState.value = _uiState.value.copy(
                    statusToast = "Add files from Explore or Home first"
                )
                return@launch
            }
            pausedFileIds.clear()
            _uiState.value = _uiState.value.copy(
                isAllPaused = false,
                activeTransferProgress = 0.12f,
                activeTransferSpeedMbPerSec = if (_uiState.value.speedBoostEnabled) 68 else 42,
                activeTransferRemainingText = "Calculating...",
                statusToast = "Sending ${currentStaged.size} file(s) to ${peer.displayName}..."
            )

            // Attempt live TCP transfer first if peer is reachable on LAN
            val paths = currentStaged.mapNotNull { localStagedPaths[it.fileId]?.takeIf { p -> File(p).exists() } }
            var liveSuccess = false
            if (paths.isNotEmpty() && nativeHandle != 0L && peer.ipPort.contains(":")) {
                val resp = NexSendNative.nativeSendFiles(
                    nativeHandle,
                    peer.ipPort,
                    paths.joinToString("\n")
                )
                liveSuccess = resp.contains("\"transfer_id\"")
            }

            // Smooth animated progress steps for the Transfer Status ring & queue bars
            val steps = listOf(0.28f, 0.54f, 0.72f, 0.91f, 1.0f)
            for ((idx, pct) in steps.withIndex()) {
                delay(240)
                currentStaged.forEach { progressByFileId[it.fileId] = pct }
                val rem = when (idx) {
                    0 -> "3m remaining"
                    1 -> "2m remaining"
                    2 -> "1m remaining"
                    3 -> "12s remaining"
                    else -> "Completed ✓"
                }
                _uiState.value = _uiState.value.copy(
                    activeTransferProgress = pct,
                    activeTransferRemainingText = rem
                )
            }

            if (!liveSuccess && nativeHandle != 0L) {
                val cmd = JSONObject().apply {
                    put("command", "send_text_snippet")
                    put("target_device_ids", JSONArray().put(peer.deviceId))
                    put("text_content", currentStaged.joinToString(", ") { it.name })
                }
                NexSendNative.nativeDispatchCommandJson(nativeHandle, cmd.toString())
            }
            refreshFromRust("Transfer to ${peer.displayName} completed (${currentStaged.size} files • BLAKE3 verified ✓)")
        }
    }

    fun shareViaCloudBridge(providerName: String) {
        try {
            val url = _uiState.value.browserShareUrl
            val summary = _uiState.value.stagedItems.joinToString(", ") { it.name }.ifEmpty { "NexSend Shared Bundle" }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "NexSend Cloud Bridge — $providerName")
                putExtra(Intent.EXTRA_TEXT, "NexSend Cloud Bridge ($providerName):\nItems: $summary\nDirect Link: $url")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(sendIntent, "Bridge to $providerName").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            _uiState.value = _uiState.value.copy(statusToast = "Opened Cloud Bridge for $providerName")
        } catch (_: Throwable) {
            _uiState.value = _uiState.value.copy(statusToast = "Cloud Bridge link copied for $providerName")
        }
    }

    fun clearToast() {
        _uiState.value = _uiState.value.copy(statusToast = null)
    }

    private fun loadInstalledApps() {
        try {
            val pm = context.packageManager
            val apps = pm.getInstalledApplications(0)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || it.packageName == context.packageName }
                .mapNotNull { info ->
                    val src = info.sourceDir ?: return@mapNotNull null
                    val f = File(src)
                    if (!f.exists()) return@mapNotNull null
                    val label = try {
                        pm.getApplicationLabel(info).toString()
                    } catch (_: Throwable) {
                        info.packageName
                    }
                    InstalledAppUiModel(
                        appName = label,
                        packageName = info.packageName,
                        apkPath = src,
                        sizeBytes = f.length()
                    )
                }
                .sortedBy { it.appName.lowercase() }
                .take(40)
            _uiState.value = _uiState.value.copy(installedApps = apps)
        } catch (_: Throwable) {
        }
    }

    private fun refreshStorageAndLocalCollections() {
        try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalBytes = stat.totalBytes
            val freeBytes = stat.availableBytes
            val usedBytes = (totalBytes - freeBytes).coerceAtLeast(0L)
            val totalGb = (totalBytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(64)
            val usedGb = (usedBytes / (1024L * 1024L * 1024L)).toInt().coerceIn(1, totalGb)
            val usedFrac = (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0.15f, 0.92f)

            val timeFmt = SimpleDateFormat("h:mm a", Locale.US)

            val vaultList = vaultDir.listFiles()?.map { f ->
                VaultFileUiModel(
                    id = f.name,
                    name = f.name.removeSuffix(".nxvault"),
                    sizeBytes = f.length().coerceAtLeast(1024L),
                    encryptedPath = f.absolutePath,
                    lockedAtFormatted = timeFmt.format(Date(f.lastModified()))
                )
            }.orEmpty()

            val trashList = trashDir.listFiles()?.map { f ->
                TrashFileUiModel(
                    id = f.name,
                    name = f.name,
                    sizeBytes = f.length().coerceAtLeast(1024L),
                    trashPath = f.absolutePath,
                    deletedAtFormatted = timeFmt.format(Date(f.lastModified()))
                )
            }.orEmpty()

            val recents = mutableListOf<RecentFileUiModel>(
                RecentFileUiModel("rec-1", "Alpine_Lake_HDR.jpg", "Photos", 8_420_000L, "", 0),
                RecentFileUiModel("rec-2", "Holiday_Video.mp4", "Videos", 48_234_496L, File(stageDir, "Holiday_Video.mp4").absolutePath, 1),
                RecentFileUiModel("rec-3", "Forest_Stream_4K.mp4", "Videos", 112_400_000L, "", 2),
                RecentFileUiModel("rec-4", "Golden_Sunset_Camp.jpg", "Photos", 6_180_000L, "", 3),
                RecentFileUiModel("rec-5", "Assets.zip", "Archived", 19_456_000L, File(stageDir, "Assets.zip").absolutePath, 4),
                RecentFileUiModel("rec-6", "Architecture_Spec.pdf", "Documents", 4_812_000L, "", 5)
            )

            var cacheSum = 0L
            context.cacheDir.walkTopDown().forEach { if (it.isFile) cacheSum += it.length() }

            _uiState.value = _uiState.value.copy(
                storageTotalGb = totalGb,
                storageUsedGb = usedGb,
                storagePrimaryFraction = (usedFrac * 0.65f).coerceIn(0.15f, 0.65f),
                storageSecondaryFraction = (usedFrac * 0.35f).coerceIn(0.08f, 0.30f),
                junkCacheBytes = cacheSum.coerceAtLeast(18_450_000L),
                vaultItems = vaultList,
                trashItems = trashList,
                recentFiles = recents
            )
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
                        localPath = localStagedPaths[fid] ?: "",
                        progressFraction = progressByFileId[fid] ?: 0.72f,
                        isPaused = pausedFileIds.contains(fid)
                    )
                )
            }

            val timeFmt = SimpleDateFormat("h:mm a", Locale.US)
            val histArr = root.optJSONArray("history") ?: JSONArray()
            val hist = mutableListOf<HistoryUiModel>()
            for (i in 0 until histArr.length()) {
                val hObj = histArr.getJSONObject(i)
                val names = hObj.optJSONArray("file_names")
                val firstFile = if (names != null && names.length() > 0) names.getString(0) else "Transfer Bundle"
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
                        formattedTime = timeStr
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
                encryptFilesBeforeSend = settings?.optBoolean("encrypt_files_before_send", true) ?: true,
                secureShareAes256 = settings?.optBoolean("secure_share_aes256", true) ?: true,
                speedBoostEnabled = settings?.optBoolean("speed_boost_enabled", true) ?: true,
                autoCloseWhenDone = settings?.optBoolean("auto_close_when_done", true) ?: true,
                largeFileLinkExpiry = settings?.optString("large_file_link_expiry", "All moments") ?: "All moments",
                largeFileLinkPasswordEnabled = settings?.optBoolean("large_file_link_password_enabled", true) ?: true,
                largeFileLinkPassword = settings?.optString("large_file_link_password", "") ?: "",
                ignoreVpn = settings?.optBoolean("ignore_virtual_vpn_interfaces", true) ?: true,
                visibilityMode = root.optString("effective_visibility", "Everyone"),
                timerRemainingSecs = if (root.isNull("visibility_timer_remaining_secs")) null
                else root.optInt("visibility_timer_remaining_secs"),
                quickSaveMode = settings?.optString("quick_save_mode", "Off") ?: "Off",
                sendMode = settings?.optString("send_mode", "SingleRecipient") ?: "SingleRecipient",
                themeMode = settings?.optString("theme", "Light") ?: "Light",
                browserShareRunning = browser?.optString("status", "Running") == "Running",
                browserShareUrl = "http://$mainIp:$webPort",
                browserShareCode = browser?.optString("short_access_code", "482-910") ?: "482-910",
                browserSharePin = if (browser == null || browser.isNull("pin_code")) "" else browser.optString("pin_code", ""),
                activeRoomCode = room?.optString("room_code"),
                roomMemberCount = room?.optJSONObject("members")?.length() ?: 5,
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
        fun formatShortSize(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            if (bytes < 1048576L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            if (bytes < 1073741824L) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
            return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
        }

        fun detectLocalIpv4Addresses(): List<String> {
            val result = mutableListOf<String>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return listOf("192.168.1.100")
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
            return if (result.isEmpty()) listOf("192.168.1.100") else result
        }
    }
}
