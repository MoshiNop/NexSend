package app.nexsend.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.service.RealAndroidHardwareAdapter

class MainActivity : ComponentActivity() {
    private lateinit var bridge: NexSendAndroidBridge

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        val hardware = RealAndroidHardwareAdapter(applicationContext)
        hardware.setMulticastLock(true)
        bridge = NexSendAndroidBridge(applicationContext, hardware)

        handleIncomingShareIntent(intent)

        setContent {
            val uiState by bridge.uiState.collectAsState()

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { _ ->
                bridge.refreshAllMediaAndStorage()
                bridge.scanNetwork()
            }

            val filePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                }
            }

            val photoPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "PhotoOrVideo")
                }
            }

            val videoPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "PhotoOrVideo")
                }
            }

            val audioPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                }
            }

            val docPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                }
            }

            val archivePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                }
            }

            val vaultFilePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.lockContentUrisIntoSafeVault(uris, "1234")
                }
            }

            LaunchedEffect(Unit) {
                val perms = mutableListOf<String>()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
                    perms.add(Manifest.permission.POST_NOTIFICATIONS)
                    perms.add(Manifest.permission.READ_MEDIA_IMAGES)
                    perms.add(Manifest.permission.READ_MEDIA_VIDEO)
                    perms.add(Manifest.permission.READ_MEDIA_AUDIO)
                } else {
                    perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                if (perms.isNotEmpty()) {
                    permissionLauncher.launch(perms.toTypedArray())
                }
            }

            NexSendComposeRoot(
                state = uiState,
                bridge = bridge,
                onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                onPickPhotos = { photoPickerLauncher.launch(arrayOf("image/*")) },
                onPickVideos = { videoPickerLauncher.launch(arrayOf("video/*")) },
                onPickAudio = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                onPickDocuments = {
                    docPickerLauncher.launch(
                        arrayOf(
                            "application/pdf",
                            "text/*",
                            "application/msword",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        )
                    )
                },
                onPickArchives = {
                    archivePickerLauncher.launch(
                        arrayOf("application/zip", "application/x-tar", "application/gzip", "*/*")
                    )
                },
                onPickFilesForVault = {
                    vaultFilePickerLauncher.launch(arrayOf("*/*"))
                },
                onPasteClipboard = {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
                    if (!text.isNullOrBlank()) {
                        bridge.stageTextSnippet(text)
                    } else {
                        bridge.dispatchCommand(
                            """{"command":"enable_everyone_for_ten_minutes"}""",
                            "Clipboard is empty — copy text first"
                        )
                    }
                }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!text.isNullOrBlank()) {
                    bridge.stageTextSnippet(text)
                }
                @Suppress("DEPRECATION")
                val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (uri != null) {
                    bridge.stageContentUris(listOf(uri), "File")
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                }
            }
        }
    }

    override fun onDestroy() {
        if (::bridge.isInitialized) {
            bridge.close()
        }
        super.onDestroy()
    }
}
