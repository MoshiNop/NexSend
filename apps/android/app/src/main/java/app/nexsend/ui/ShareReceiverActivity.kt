package app.nexsend.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import app.nexsend.bridge.NexSendAppHolder

/**
 * Receives system Share Sheet intents (ACTION_SEND / ACTION_SEND_MULTIPLE) for files,
 * photos, videos, or text and forwards them—along with read URI grants—to MainActivity
 * on the Transfer tab so streams remain readable after this trampoline activity finishes.
 */
class ShareReceiverActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NexSendAppHolder.getOrCreate(applicationContext)
        NexSendAppHolder.startBackgroundService(applicationContext)

        val incoming = intent
        val launchMain = Intent(this, MainActivity::class.java).apply {
            action = incoming?.action ?: Intent.ACTION_MAIN
            type = incoming?.type
            clipData = incoming?.clipData
            incoming?.getStringExtra(Intent.EXTRA_TEXT)?.let { putExtra(Intent.EXTRA_TEXT, it) }
            if (incoming?.action == Intent.ACTION_SEND) {
                val streamUri = readParcelableUri(incoming, Intent.EXTRA_STREAM)
                if (streamUri != null) putExtra(Intent.EXTRA_STREAM, streamUri)
            } else if (incoming?.action == Intent.ACTION_SEND_MULTIPLE) {
                val uris = readParcelableUriList(incoming, Intent.EXTRA_STREAM)
                if (uris.isNotEmpty()) putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            putExtra("nexsend_open_tab", "TRANSFER")
        }
        startActivity(launchMain)
        finish()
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
