package app.nexsend.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import app.nexsend.bridge.NexSendAppHolder
import app.nexsend.bridge.NexSendDiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Streaming `PackageInstaller.Session` installer supporting both single `.apk` packages
 * and multi-split `.apks` ZIP bundles without temporary file extraction.
 */
object ApkBundleInstaller {

    const val ACTION_APK_INSTALL_STATUS = "app.nexsend.action.APK_INSTALL_STATUS"
    const val EXTRA_INSTALL_LABEL = "install_label"
    private const val MAX_SPLIT_APK_ENTRIES = 128

    private val installerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isApkOrBundleName(nameOrPath: String?, mimeType: String? = null): Boolean {
        if (mimeType?.equals("application/vnd.android.package-archive", ignoreCase = true) == true) {
            return true
        }
        val clean = nameOrPath?.trim()?.substringBefore('?')?.lowercase(Locale.US).orEmpty()
        return clean.endsWith(".apk") || clean.endsWith(".apks")
    }

    fun isSplitBundleName(nameOrPath: String?): Boolean {
        val clean = nameOrPath?.trim()?.substringBefore('?')?.lowercase(Locale.US).orEmpty()
        return clean.endsWith(".apks")
    }

    /**
     * Validates a ZIP entry name inside a `.apks` split bundle, rejecting path traversal,
     * nested folders/control characters, and non-APK files.
     */
    fun isSafeApkArchiveEntry(entryName: String): Boolean {
        val trimmed = entryName.trim()
        if (trimmed.isEmpty() || trimmed.length > 200) return false
        if (trimmed.contains('\u0000') || trimmed.startsWith('/') || trimmed.startsWith('\\')) {
            return false
        }
        val normalized = trimmed.replace('\\', '/')
        val segments = normalized.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return false
        }
        val leaf = segments.last()
        return leaf.lowercase(Locale.US).endsWith(".apk") && leaf.length > 4
    }

    fun sanitizeSessionEntryName(entryName: String, index: Int): String {
        val leaf = entryName.replace('\\', '/').substringAfterLast('/')
        val clean = leaf.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('_')
        return if (clean.lowercase(Locale.US).endsWith(".apk") && clean.length > 4) {
            "${index}_$clean"
        } else {
            "split_$index.apk"
        }
    }

    fun installApkOrBundle(
        context: Context,
        pathOrUri: String,
        displayNameHint: String? = null,
        onFeedback: (String) -> Unit
    ) {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
            Handler(Looper.getMainLooper()).post {
                try {
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${appCtx.packageName}")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appCtx.startActivity(permIntent)
                    onFeedback("Allow 'Install unknown apps' for NexSend, then tap Open again to install")
                } catch (e: Exception) {
                    NexSendDiagLog.warn("ApkBundleInstaller", "Failed to launch unknown sources settings", e)
                    onFeedback("Enable 'Install unknown apps' for NexSend in Android Settings")
                }
            }
            return
        }

        installerScope.launch {
            var session: PackageInstaller.Session? = null
            val label = resolveDisplayLabel(appCtx, pathOrUri, displayNameHint)
            try {
                val isBundle = isSplitBundleName(displayNameHint) ||
                    isSplitBundleName(label) ||
                    isSplitBundleName(pathOrUri)

                val packageInstaller = appCtx.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val sessionId = packageInstaller.createSession(params)
                val openedSession = packageInstaller.openSession(sessionId)
                session = openedSession

                if (isBundle) {
                    openSourceInputStream(appCtx, pathOrUri).use { rawStream ->
                        var writtenSplits = 0
                        ZipInputStream(BufferedInputStream(rawStream)).use { zis ->
                            var entry = zis.nextEntry
                            while (entry != null) {
                                if (!entry.isDirectory && isSafeApkArchiveEntry(entry.name)) {
                                    if (writtenSplits >= MAX_SPLIT_APK_ENTRIES) {
                                        throw IllegalStateException("Split APK archive exceeds $MAX_SPLIT_APK_ENTRIES splits")
                                    }
                                    val streamName = sanitizeSessionEntryName(entry.name, writtenSplits)
                                    val declaredSize = if (entry.size >= 0L) entry.size else -1L
                                    openedSession.openWrite(streamName, 0L, declaredSize).use { out ->
                                        zis.copyTo(out, 128 * 1024)
                                        openedSession.fsync(out)
                                    }
                                    writtenSplits++
                                }
                                zis.closeEntry()
                                entry = zis.nextEntry
                            }
                        }
                        if (writtenSplits == 0) {
                            throw IllegalArgumentException("No valid .apk split entries found inside $label")
                        }
                    }
                } else {
                    val knownSize = resolveSourceByteSize(appCtx, pathOrUri)
                    openSourceInputStream(appCtx, pathOrUri).use { input ->
                        openedSession.openWrite("base.apk", 0L, knownSize).use { out ->
                            input.copyTo(out, 128 * 1024)
                            openedSession.fsync(out)
                        }
                    }
                }

                val statusIntent = Intent(appCtx, ApkInstallStatusReceiver::class.java).apply {
                    setPackage(appCtx.packageName)
                    action = ACTION_APK_INSTALL_STATUS
                    putExtra(EXTRA_INSTALL_LABEL, label)
                }
                val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_MUTABLE
                } else {
                    0
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    appCtx,
                    sessionId,
                    statusIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
                )
                openedSession.commit(pendingIntent.intentSender)
                session = null // Ownership transferred to PackageInstaller on commit
                openedSession.close()
                onFeedback("Preparing installation for $label...")
            } catch (ce: CancellationException) {
                runCatchingAbandon(session)
                throw ce
            } catch (e: Exception) {
                runCatchingAbandon(session)
                NexSendDiagLog.error("ApkBundleInstaller", "Package install session failed for $label", e)
                onFeedback("Could not install $label: ${e.message ?: "Invalid package"}")
            }
        }
    }

    private fun runCatchingAbandon(session: PackageInstaller.Session?) {
        if (session == null) return
        try {
            session.abandon()
        } catch (e: Exception) {
            NexSendDiagLog.warn("ApkBundleInstaller", "Session abandon failed", e)
        }
    }

    private fun openSourceInputStream(context: Context, pathOrUri: String): InputStream {
        if (pathOrUri.startsWith("content://")) {
            return context.contentResolver.openInputStream(Uri.parse(pathOrUri))
                ?: throw IllegalStateException("Cannot open package stream")
        }
        val file = File(pathOrUri)
        if (!file.exists() || !file.isFile) {
            throw IllegalStateException("Package file no longer exists on disk")
        }
        return BufferedInputStream(FileInputStream(file))
    }

    private fun resolveSourceByteSize(context: Context, pathOrUri: String): Long {
        if (pathOrUri.startsWith("content://")) {
            return try {
                context.contentResolver.query(
                    Uri.parse(pathOrUri),
                    arrayOf(OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) {
                        cursor.getLong(0).takeIf { it > 0L } ?: -1L
                    } else {
                        -1L
                    }
                } ?: -1L
            } catch (_: Exception) {
                -1L
            }
        }
        val f = File(pathOrUri)
        return if (f.exists() && f.length() > 0L) f.length() else -1L
    }

    private fun resolveDisplayLabel(context: Context, pathOrUri: String, hint: String?): String {
        if (!hint.isNullOrBlank()) return hint
        if (pathOrUri.startsWith("content://")) {
            try {
                context.contentResolver.query(
                    Uri.parse(pathOrUri),
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val name = cursor.getString(0)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            } catch (_: Exception) {
            }
            return "App Package"
        }
        return File(pathOrUri).name.ifBlank { "App Package" }
    }
}

/**
 * Receives `PackageInstaller.Session` commit callbacks, launching the system user confirmation
 * sheet on `STATUS_PENDING_USER_ACTION` and surfacing completion/error feedback.
 */
class ApkInstallStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ApkBundleInstaller.ACTION_APK_INSTALL_STATUS) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val label = intent.getStringExtra(ApkBundleInstaller.EXTRA_INSTALL_LABEL).orEmpty().ifBlank { "App" }

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    try {
                        confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(confirmIntent)
                    } catch (e: Exception) {
                        NexSendDiagLog.error("ApkInstallStatusReceiver", "Failed to launch install confirmation", e)
                        reportFeedback(context, "Open NexSend to confirm installing $label")
                    }
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                reportFeedback(context, "Installed $label ✓")
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                reportFeedback(context, "Installation cancelled for $label")
            }

            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?.takeIf { it.isNotBlank() }
                val msg = when (status) {
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                        "$label is incompatible with this device's CPU/Android version"
                    PackageInstaller.STATUS_FAILURE_CONFLICT ->
                        "$label conflicts with an existing app installed with a different signature"
                    PackageInstaller.STATUS_FAILURE_STORAGE ->
                        "Not enough free storage space to install $label"
                    PackageInstaller.STATUS_FAILURE_INVALID ->
                        "$label package is corrupted or incomplete"
                    else ->
                        "Failed to install $label${detail?.let { " ($it)" }.orEmpty()}"
                }
                NexSendDiagLog.warn("ApkInstallStatusReceiver", msg)
                reportFeedback(context, msg)
            }
        }
    }

    private fun reportFeedback(context: Context, message: String) {
        val bridge = NexSendAppHolder.getIfAlive()
        if (bridge != null) {
            bridge.showToast(message)
        } else {
            Handler(Looper.getMainLooper()).post {
                try {
                    Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                }
            }
        }
    }
}
