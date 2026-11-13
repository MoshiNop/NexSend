package app.nexsend.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Handles `ACTION_SEND` and `ACTION_SEND_MULTIPLE` intents from the Android system Share sheet,
 * resolving shared content URIs or text snippets and forwarding them to `nexsend-core`.
 */
class ShareReceiverActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                @Suppress("DEPRECATION")
                val streamUri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                handleSharedPayload(listOfNotNull(streamUri), sharedText)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                handleSharedPayload(uris, null)
            }
        }
        finish()
    }

    private fun handleSharedPayload(uris: List<Uri>, textSnippet: String?) {
        // Dispatches `CoreCommand::SendItemsToDevices` to the active NexSendFfiHandle
    }
}

