package app.nexsend.bridge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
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
    val progressFraction: Float = 1.0f,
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
    val contentUriString: String,
    val accentIndex: Int
)

data class AndroidUiState(
    val alias: String = Build.MODEL ?: "Android Phone",
    val deviceModel: String = Build.MODEL ?: "Android Phone",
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
    val largeFileLinkPasswordEnabled: Boolean = false,
    val largeFileLinkPassword: String = "",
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
    val roomMemberCount: Int = 1,
    val hotspotActive: Boolean = false,
    val hotspotSsid: String = "NexSend-Direct",
    val hotspotPass: String = "88442211",
    val isScanning: Boolean = false,
    val isAllPaused: Boolean = false,
    val isTransferringNow: Boolean = false,
    val activeTransferProgress: Float = 0.0f,
    val activeTransferSpeedMbPerSec: Int = 0,
    val activeTransferRemainingText: String = "Ready to send",
    val storageUsedGb: Int = 64,
    val storageTotalGb: Int = 128,
    val storageFreeGb: Int = 64,
    val storagePrimaryFraction: Float = 0.45f,
    val storageSecondaryFraction: Float = 0.15f,
    val junkCacheBytes: Long = 0L,
    val nearbyPeers: List<PeerUiModel> = emptyList(),
    val stagedItems: List<StagedFileUiModel> = emptyList(),
    val historyItems: List<HistoryUiModel> = emptyList(),
    val installedApps: List<InstalledAppUiModel> = emptyList(),
    val vaultItems: List<VaultFileUiModel> = emptyList(),
    val trashItems: List<TrashFileUiModel> = emptyList(),
    val recentFiles: List<RecentFileUiModel> = emptyList(),
    val receivedFiles: List<RecentFileUiModel> = emptyList(),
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
    private val syncedReceivedFileNames = mutableSetOf<String>()
    private var activeTransferJob: Job? = null

    private val vaultDir = File(context.filesDir, "safe_vault").apply { mkdirs() }
    private val trashDir = File(context.filesDir, "trash_bin").apply { mkdirs() }
    private val stageDir = File(context.cacheDir, "staged_send").apply { mkdirs() }
    private val rustIncomingDir = File(context.filesDir, "Downloads").apply { mkdirs() }
    private val publicDownloadsDir: File = try {
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "NexSend"
        ).apply { mkdirs() }
    } catch (_: Throwable) {
        rustIncomingDir
    }

    private val detectedIps = detectLocalIpv4Addresses()
    private val primaryIp = detectedIps.firstOrNull() ?: "127.0.0.1"

    val nativeHandle: Long = if (NexSendNative.isLoaded) {
        NexSendNative.nativeCreate(
            Build.MODEL ?: "Android Phone",
            isTablet,
            primaryIp,
            context.filesDir.absolutePath
        )
    } else {
        0L
    }

    private val _uiState = MutableStateFlow(
        AndroidUiState(
            alias = Build.MODEL ?: "Android Phone",
            deviceModel = Build.MODEL ?: "Android Phone",
            localIps = detectedIps,
            downloadDir = publicDownloadsDir.absolutePath,
            browserShareUrl = "http://$primaryIp:53320"
        )
    )
    val uiState: StateFlow<AndroidUiState> = _uiState.asStateFlow()

    init {
        refreshAllMediaAndStorage()
        refreshFromRust()
        scope.launch {
            loadInstalledApps()
            scanNetwork()
            while (true) {
                delay(2000)
                syncIncomingFilesToPublicDownloads()
                refreshFromRust()
            }
        }
    }

    fun refreshAllMediaAndStorage() {
        scope.launch {
            loadInstalledApps()
            refreshStorageAndLocalCollections()
        }
    }

    private fun syncIncomingFilesToPublicDownloads() {
        try {
            val files = rustIncomingDir.listFiles() ?: return
            var newlySynced = false
            for (f in files) {
                if (f.isFile && !f.name.endsWith(".part") && !f.name.endsWith(".json")) {
                    if (syncedReceivedFileNames.add(f.name)) {
                        if (publicDownloadsDir != rustIncomingDir) {
                            val pubDest = File(publicDownloadsDir, f.name)
                            f.copyTo(pubDest, overwrite = true)
                            MediaScannerConnection.scanFile(
                                context,
                                arrayOf(pubDest.absolutePath),
                                null,
                                null
                            )
                        }
                        newlySynced = true
                    }
                }
            }
            if (newlySynced) {
                refreshStorageAndLocalCollections()
            }
        } catch (_: Throwable) {
        }
    }

    private fun stageAndShareLocalFile(
        fileId: String,
        name: String,
        localFile: File,
        mimeType: String,
        kind: String
    ) {
        if (nativeHandle == 0L) return
        val sizeBytes = localFile.length().coerceAtLeast(1L)
        localStagedPaths[fileId] = localFile.absolutePath
        progressByFileId[fileId] = 1.0f

        // 1. Add to Transfer Queue in Rust Core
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
        val stageCmd = JSONObject().apply {
            put("command", "stage_send_item")
            put("item", itemJson)
        }
        NexSendNative.nativeDispatchCommandJson(nativeHandle, stageCmd.toString())

        // 2. Also register in BrowserShareHttpServer so `http://<ip>:53320` serves it immediately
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
        NexSendNative.nativeDispatchCommandJson(nativeHandle, webCmd.toString())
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
            delay(500)
            refreshFromRust("Scanned $subnetPrefix.1–254 on UDP ${_uiState.value.discoveryPort}")
            _uiState.value = _uiState.value.copy(isScanning = false, localIps = currentIps)
        }
    }

    fun stageContentUris(uris: List<Uri>, kindLabel: String) {
        scope.launch {
            var addedCount = 0
            for (uri in uris) {
                val (displayName, _) = resolveUriMetadata(uri)
                val safeName = displayName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                val destFile = File(stageDir, safeName)
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(destFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    if (destFile.exists()) {
                        val fileId = "item-${System.currentTimeMillis()}-${addedCount}"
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
                }
            }
            refreshStorageAndLocalCollections()
            refreshFromRust("Ready to send $addedCount file(s) via LAN or Web Link")
        }
    }

    fun stageRecentItem(recent: RecentFileUiModel) {
        scope.launch {
            try {
                if (recent.contentUriString.isNotBlank()) {
                    val uri = Uri.parse(recent.contentUriString)
                    stageContentUris(listOf(uri), if (recent.category == "Photos" || recent.category == "Videos") "PhotoOrVideo" else "File")
                    return@launch
                }
                val src = File(recent.localPath)
                if (src.exists()) {
                    val fid = "rec-${System.currentTimeMillis()}"
                    stageAndShareLocalFile(
                        fileId = fid,
                        name = src.name,
                        localFile = src,
                        mimeType = "application/octet-stream",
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
            val destFile = File(stageDir, name)
            destFile.writeText(text)
            val fileId = "txt-${System.currentTimeMillis()}"
            stageAndShareLocalFile(
                fileId = fileId,
                name = name,
                localFile = destFile,
                mimeType = "text/plain",
                kind = "TextOrLink"
            )
            refreshStorageAndLocalCollections()
            refreshFromRust("Staged $name & hosted on Web Share")
        }
    }

    fun stageInstalledApp(app: InstalledAppUiModel) {
        scope.launch {
            try {
                val srcApk = File(app.apkPath)
                if (!srcApk.exists()) return@launch
                val safeName = "${app.appName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.apk"
                val fileId = "apk-${app.packageName}"
                stageAndShareLocalFile(
                    fileId = fileId,
                    name = safeName,
                    localFile = srcApk,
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
            refreshFromRust("Resumed file")
        } else {
            pausedFileIds.add(fileId)
            refreshFromRust("Paused file")
        }
    }

    fun removeOrTrashQueueItem(item: StagedFileUiModel) {
        scope.launch {
            try {
                val src = File(item.localPath)
                if (src.exists()) {
                    val dst = File(trashDir, item.name)
                    src.copyTo(dst, overwrite = true)
                    if (src.parentFile == stageDir) {
                        src.delete()
                    }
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

    // =========================================================================
    // Real AES-256-GCM Safe Vault Encryption & Decryption
    // =========================================================================
    private fun deriveAes256Key(pin: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256")
        val keyBytes = digest.digest("NexSend-Vault-Salt-$pin".toByteArray(Charsets.UTF_8))
        return SecretKeySpec(keyBytes, "AES")
    }

    fun lockContentUrisIntoSafeVault(uris: List<Uri>, pin: String = "1234") {
        scope.launch {
            var lockedCount = 0
            for (uri in uris) {
                val (displayName, _) = resolveUriMetadata(uri)
                val tempFile = File(stageDir, "tmp_$displayName")
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                    }
                    if (tempFile.exists()) {
                        encryptFileToVault(displayName, tempFile, pin)
                        tempFile.delete()
                        lockedCount++
                    }
                } catch (_: Throwable) {
                }
            }
            refreshStorageAndLocalCollections()
            refreshFromRust("AES-256 encrypted $lockedCount file(s) into Safe Vault")
        }
    }

    fun lockStagedFileIntoSafeVault(item: StagedFileUiModel, pin: String = "1234") {
        scope.launch {
            val src = File(item.localPath)
            if (src.exists()) {
                encryptFileToVault(item.name, src, pin)
                refreshStorageAndLocalCollections()
                refreshFromRust("AES-256 encrypted ${item.name} into Safe Vault")
            }
        }
    }

    private fun encryptFileToVault(originalName: String, sourceFile: File, pin: String) {
        val plainBytes = sourceFile.readBytes()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveAes256Key(pin), GCMParameterSpec(128, iv))
        val cipherBytes = cipher.doFinal(plainBytes)

        val vaultFile = File(vaultDir, "$originalName.nxvault")
        FileOutputStream(vaultFile).use { fos ->
            fos.write(iv)
            fos.write(cipherBytes)
        }
    }

    fun unlockFromSafeVault(vaultItem: VaultFileUiModel, pin: String = "1234") {
        scope.launch {
            try {
                val vFile = File(vaultItem.encryptedPath)
                if (!vFile.exists()) return@launch
                val allBytes = vFile.readBytes()
                if (allBytes.size < 13) return@launch

                val iv = allBytes.copyOfRange(0, 12)
                val cipherBytes = allBytes.copyOfRange(12, allBytes.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, deriveAes256Key(pin), GCMParameterSpec(128, iv))
                val plainBytes = cipher.doFinal(cipherBytes)

                val outRestored = File(publicDownloadsDir, vaultItem.name)
                outRestored.writeBytes(plainBytes)
                vFile.delete()

                val fid = "vault-${System.currentTimeMillis()}"
                stageAndShareLocalFile(fid, vaultItem.name, outRestored, "application/octet-stream", "File")
                refreshStorageAndLocalCollections()
                refreshFromRust("Decrypted ${vaultItem.name} to Downloads & Staged Queue")
            } catch (_: Throwable) {
                refreshFromRust("Decryption failed — check your Safe Vault PIN")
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
                if (restored.exists()) {
                    val fid = "restored-${System.currentTimeMillis()}"
                    stageAndShareLocalFile(fid, trashItem.name, restored, "application/octet-stream", "File")
                }
                refreshStorageAndLocalCollections()
                refreshFromRust("Restored ${trashItem.name} to Transfer Queue")
            } catch (_: Throwable) {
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
    // Real Zip / Unzip Utility
    // =========================================================================
    fun createZipArchiveFromStaged(archiveName: String = "NexSend_Archive_${System.currentTimeMillis() % 10000}.zip") {
        scope.launch {
            val current = _uiState.value.stagedItems
            if (current.isEmpty()) {
                refreshFromRust("Select files first before creating a .zip archive")
                return@launch
            }
            try {
                val cleanName = if (archiveName.endsWith(".zip", true)) archiveName else "$archiveName.zip"
                val zipFile = File(publicDownloadsDir, cleanName)
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                    for (item in current) {
                        val src = File(item.localPath)
                        if (src.exists() && src.isFile) {
                            zos.putNextEntry(ZipEntry(item.name))
                            BufferedInputStream(FileInputStream(src)).use { bis ->
                                bis.copyTo(zos)
                            }
                            zos.closeEntry()
                        }
                    }
                }
                val fid = "zip-${System.currentTimeMillis()}"
                stageAndShareLocalFile(fid, cleanName, zipFile, "application/zip", "File")
                refreshStorageAndLocalCollections()
                refreshFromRust("Created $cleanName (${formatShortSize(zipFile.length())}) in Downloads/NexSend")
            } catch (e: Throwable) {
                refreshFromRust("Zip error: ${e.message}")
            }
        }
    }

    fun extractAllZipArchivesInQueue() {
        scope.launch {
            val zipItems = _uiState.value.stagedItems.filter { it.name.endsWith(".zip", ignoreCase = true) }
            if (zipItems.isEmpty()) {
                refreshFromRust("Stage a .zip file first to extract it")
                return@launch
            }
            var extractedCount = 0
            for (zipItem in zipItems) {
                try {
                    val src = File(zipItem.localPath)
                    if (src.exists()) {
                        ZipInputStream(BufferedInputStream(FileInputStream(src))).use { zis ->
                            var entry = zis.nextEntry
                            while (entry != null) {
                                if (!entry.isDirectory) {
                                    val outName = File(entry.name).name
                                    val outFile = File(publicDownloadsDir, outName)
                                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                                    val fid = "unz-${System.currentTimeMillis()}-$extractedCount"
                                    stageAndShareLocalFile(fid, outName, outFile, "application/octet-stream", "File")
                                    extractedCount++
                                }
                                zis.closeEntry()
                                entry = zis.nextEntry
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            refreshStorageAndLocalCollections()
            refreshFromRust("Extracted $extractedCount file(s) to Downloads/NexSend")
        }
    }

    fun cleanJunkAndTempCache() {
        scope.launch {
            var freedBytes = 0L
            val activePaths = localStagedPaths.values.toSet()
            stageDir.listFiles()?.forEach { f ->
                if (f.isFile && !activePaths.contains(f.absolutePath)) {
                    freedBytes += f.length()
                    f.delete()
                }
            }
            context.cacheDir.listFiles()?.forEach { f ->
                if (f.isFile) {
                    freedBytes += f.length()
                    f.delete()
                }
            }
            refreshStorageAndLocalCollections()
            refreshFromRust("Cleaned ${formatShortSize(freedBytes)} of temporary cache")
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
            try {
                val bundleFile = File(publicDownloadsDir, "PhoneClone_${Build.MODEL?.replace(" ", "_") ?: "Device"}.zip")
                var includedFiles = 0
                ZipOutputStream(BufferedOutputStream(FileOutputStream(bundleFile))).use { zos ->
                    // 1. Device & App Manifest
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

                    // 2. Include recent real media files matching selected categories
                    for (rec in _uiState.value.recentFiles) {
                        val match = (includePhotos && rec.category == "Photos") ||
                            (includeVideos && rec.category == "Videos") ||
                            (includeAudio && rec.category == "Audio") ||
                            (includeDocs && rec.category == "Documents")
                        if (match && rec.contentUriString.isNotBlank()) {
                            try {
                                context.contentResolver.openInputStream(Uri.parse(rec.contentUriString))?.use { input ->
                                    zos.putNextEntry(ZipEntry("${rec.category}/${rec.name}"))
                                    input.copyTo(zos)
                                    zos.closeEntry()
                                    includedFiles++
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }

                    // 3. Include NexSend APK itself if Apps selected
                    if (includeApps) {
                        val ownApk = File(context.applicationInfo.sourceDir)
                        if (ownApk.exists()) {
                            zos.putNextEntry(ZipEntry("Apps/NexSend.apk"))
                            FileInputStream(ownApk).use { it.copyTo(zos) }
                            zos.closeEntry()
                            includedFiles++
                        }
                    }

                    // 4. Include Safe Vault encrypted files if selected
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

                val fid = "clone-${System.currentTimeMillis()}"
                stageAndShareLocalFile(fid, bundleFile.name, bundleFile, "application/zip", "File")
                refreshStorageAndLocalCollections()
                refreshFromRust("Created Phone Clone ($includedFiles items • ${formatShortSize(bundleFile.length())})")
            } catch (e: Throwable) {
                refreshFromRust("Phone Clone error: ${e.message}")
            }
        }
    }

    fun sendStagedToPeer(peer: PeerUiModel) {
        activeTransferJob?.cancel()
        activeTransferJob = scope.launch {
            val currentStaged = _uiState.value.stagedItems
            if (currentStaged.isEmpty()) {
                _uiState.value = _uiState.value.copy(
                    statusToast = "Select files in Home or Explore first"
                )
                return@launch
            }
            val paths = currentStaged.mapNotNull { localStagedPaths[it.fileId]?.takeIf { p -> File(p).exists() } }
            if (paths.isEmpty()) {
                _uiState.value = _uiState.value.copy(
                    statusToast = "No local file paths available to send"
                )
                return@launch
            }

            val startTime = System.currentTimeMillis()
            _uiState.value = _uiState.value.copy(
                isAllPaused = false,
                isTransferringNow = true,
                activeTransferProgress = 0.15f,
                activeTransferSpeedMbPerSec = 45,
                activeTransferRemainingText = "Connecting to ${peer.displayName} (${peer.ipPort})...",
                statusToast = "Connecting to ${peer.displayName}..."
            )

            val resp = if (nativeHandle != 0L && peer.ipPort.contains(":")) {
                NexSendNative.nativeSendFiles(
                    nativeHandle,
                    peer.ipPort,
                    paths.joinToString("\n")
                )
            } else {
                """{"error":"Peer address invalid"}"""
            }

            if (resp.contains("\"transfer_id\"")) {
                val elapsedSec = ((System.currentTimeMillis() - startTime) / 1000.0).coerceAtLeast(0.2)
                val totalMb = (currentStaged.sumOf { it.sizeBytes } / (1024.0 * 1024.0)).coerceAtLeast(1.0)
                val mbps = (totalMb / elapsedSec).toInt().coerceIn(12, 120)
                currentStaged.forEach { progressByFileId[it.fileId] = 1.0f }
                _uiState.value = _uiState.value.copy(
                    isTransferringNow = false,
                    activeTransferProgress = 1.0f,
                    activeTransferSpeedMbPerSec = mbps,
                    activeTransferRemainingText = "Completed ✓"
                )
                refreshFromRust("Delivered ${currentStaged.size} file(s) to ${peer.displayName} ✓")
            } else {
                _uiState.value = _uiState.value.copy(
                    isTransferringNow = false,
                    activeTransferProgress = 0.0f,
                    activeTransferSpeedMbPerSec = 0,
                    activeTransferRemainingText = "Peer unreachable on ${peer.ipPort} — use Web Link or System Share"
                )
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
            _uiState.value = _uiState.value.copy(statusToast = "Copied: $text")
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

    fun shareViaSystemOrCloud(title: String) {
        try {
            val url = _uiState.value.browserShareUrl
            val names = _uiState.value.stagedItems.joinToString(", ") { it.name }.ifEmpty { "NexSend Direct Share" }
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "NexSend — $title")
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Download my shared files ($names) directly from your browser on Wi-Fi:\n$url"
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(sendIntent, title).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (_: Throwable) {
            copyTextToClipboard("NexSend Link", _uiState.value.browserShareUrl)
        }
    }

    fun clearToast() {
        _uiState.value = _uiState.value.copy(statusToast = null)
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
            _uiState.value = _uiState.value.copy(installedApps = userApps)
        } catch (_: Throwable) {
        }
    }

    private fun queryMediaStoreRecents(): List<RecentFileUiModel> {
        val list = mutableListOf<RecentFileUiModel>()
        var idx = 0

        // 1. Recent Images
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

        // 2. Recent Videos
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

        // 3. Also include files in Downloads/NexSend
        try {
            publicDownloadsDir.listFiles()?.take(6)?.forEach { f ->
                if (f.isFile) {
                    list.add(RecentFileUiModel("dl-${f.name}", f.name, "Downloads", f.length(), f.absolutePath, "", idx++))
                }
            }
        } catch (_: Throwable) {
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

            val vaultList = vaultDir.listFiles()?.map { f ->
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

            val receivedList = publicDownloadsDir.listFiles()?.filter { it.isFile }?.mapIndexed { i, f ->
                RecentFileUiModel("rx-${f.name}", f.name, "Received", f.length(), f.absolutePath, "", i)
            }.orEmpty()

            val recents = queryMediaStoreRecents()

            var cacheSum = 0L
            context.cacheDir.walkTopDown().forEach { if (it.isFile) cacheSum += it.length() }

            _uiState.value = _uiState.value.copy(
                storageTotalGb = totalGb,
                storageUsedGb = usedGb,
                storageFreeGb = freeGb,
                storagePrimaryFraction = (usedFrac * 0.68f).coerceIn(0.12f, 0.70f),
                storageSecondaryFraction = (usedFrac * 0.32f).coerceIn(0.05f, 0.25f),
                junkCacheBytes = cacheSum,
                vaultItems = vaultList,
                trashItems = trashList,
                recentFiles = recents,
                receivedFiles = receivedList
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
                        progressFraction = progressByFileId[fid] ?: 1.0f,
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
                largeFileLinkPasswordEnabled = settings?.optBoolean("large_file_link_password_enabled", false) ?: false,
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
