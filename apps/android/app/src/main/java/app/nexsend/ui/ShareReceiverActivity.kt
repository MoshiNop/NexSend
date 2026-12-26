package app.nexsend.ui

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.pm.ShortcutManagerCompat
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.NexSendAppHolder
import app.nexsend.bridge.safeCatching

/**
 * Receives system Share Sheet and Direct Share intents (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`)
 * for files, photos, videos, or text and forwards them—preserving `ClipData` + `FLAG_GRANT_READ_URI_PERMISSION`
 * and Direct Share shortcut target peer IDs—to `NexSendActivity` without blocking cold start.
 */
class ShareReceiverActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NexSendAppHolder.warmUpAsync(applicationContext)

        val incoming = intent
        val sharedUris = collectIncomingUris(incoming)
        val shortcutId = incoming?.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
            ?: incoming?.getStringExtra(Intent.EXTRA_SHORTCUT_ID)
        val directPeerId = incoming?.getStringExtra(NexSendAndroidBridge.EXTRA_DIRECT_SHARE_PEER_ID)
            ?: shortcutId?.removePrefix(NexSendAndroidBridge.DIRECT_SHARE_SHORTCUT_PREFIX)

        if (!shortcutId.isNullOrBlank()) {
            safeCatching("ShareReceiver", "reportShortcutUsed") {
                ShortcutManagerCompat.reportShortcutUsed(applicationContext, shortcutId)
            }
        }

        val launchMain = Intent(this, NexSendActivity::class.java).apply {
            action = incoming?.action ?: Intent.ACTION_MAIN
            type = incoming?.type
            incoming?.getStringExtra(Intent.EXTRA_TEXT)?.let { putExtra(Intent.EXTRA_TEXT, it) }

            if (incoming?.action == Intent.ACTION_SEND) {
                sharedUris.firstOrNull()?.let { putExtra(Intent.EXTRA_STREAM, it) }
            } else if (incoming?.action == Intent.ACTION_SEND_MULTIPLE) {
                if (sharedUris.isNotEmpty()) {
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(sharedUris))
                }
            }

            // Always attach ClipData + FLAG_GRANT_READ_URI_PERMISSION so Android 11–15 never strips
            // URI read grants across the trampoline finish().
            val mergedClip = buildMergedClipData(incoming?.clipData, sharedUris)
            if (mergedClip != null) {
                clipData = mergedClip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            if (!directPeerId.isNullOrBlank()) {
                putExtra(NexSendAndroidBridge.EXTRA_DIRECT_SHARE_PEER_ID, directPeerId)
            }

            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            putExtra("nexsend_open_tab", "TRANSFER")
        }
        startActivity(launchMain)
        finish()
    }

    private fun collectIncomingUris(src: Intent?): List<Uri> {
        if (src == null) return emptyList()
        val collected = LinkedHashSet<Uri>()
        when (src.action) {
            Intent.ACTION_SEND -> {
                readParcelableUri(src, Intent.EXTRA_STREAM)?.let { collected.add(it) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                collected.addAll(readParcelableUriList(src, Intent.EXTRA_STREAM))
            }
        }
        src.data?.let { collected.add(it) }
        val cd = src.clipData
        if (cd != null) {
            for (i in 0 until cd.itemCount) {
                cd.getItemAt(i)?.uri?.let { collected.add(it) }
            }
        }
        return collected.toList()
    }

    private fun buildMergedClipData(existing: ClipData?, uris: List<Uri>): ClipData? {
        if (uris.isEmpty()) return existing
        var result = existing
        val existingSet = HashSet<Uri>()
        if (result != null) {
            for (i in 0 until result.itemCount) {
                result.getItemAt(i)?.uri?.let { existingSet.add(it) }
            }
        }
        for (uri in uris) {
            if (!existingSet.add(uri)) continue
            if (result == null) {
                result = ClipData.newRawUri("NexSend Shared URI", uri)
            } else {
                result.addItem(ClipData.Item(uri))
            }
        }
        return result
    }

    private fun readParcelableUri(src: Intent, key: String): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            src.getParcelableExtra(key, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            src.getParcelableExtra(key)
        }

    private fun readParcelableUriList(src: Intent, key: String): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            src.getParcelableArrayListExtra(key, Uri::class.java).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            src.getParcelableArrayListExtra<Uri>(key).orEmpty()
        }
}
