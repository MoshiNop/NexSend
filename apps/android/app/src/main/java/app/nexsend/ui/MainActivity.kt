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
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.NexSendAppHolder
import app.nexsend.ui.theme.resolveIsDarkTheme
import app.nexsend.ui.viewmodel.FiveScreenTab
import app.nexsend.ui.viewmodel.NexSendViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: NexSendViewModel by viewModels()
    private lateinit var bridge: NexSendAndroidBridge
    private var requestedTabState by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        bridge = viewModel.bridge
        NexSendAppHolder.startBackgroundService(applicationContext)

        handleIncomingIntent(intent)

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            val currentTabName by viewModel.currentTabName.collectAsState()
            val searchQuery by viewModel.searchQuery.collectAsState()
            val currentTab = FiveScreenTab.entries.firstOrNull {
                it.name.equals(currentTabName, ignoreCase = true)
            } ?: FiveScreenTab.HOME

            val isDark = resolveIsDarkTheme(uiState.themeMode, isSystemInDarkTheme())
            SideEffect {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            LaunchedEffect(requestedTabState) {
                requestedTabState?.let { tab ->
                    viewModel.selectTabByName(tab)
                    requestedTabState = null
                }
            }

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
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }

            val photoPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "PhotoOrVideo")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }

            val videoPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "PhotoOrVideo")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }

            val audioPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }

            val docPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }

            val archivePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }

            val vaultFilePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    bridge.lockContentUrisIntoSafeVault(uris, null)
                }
            }

            val customFolderLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocumentTree()
            ) { treeUri: Uri? ->
                if (treeUri != null) {
                    bridge.setCustomDownloadTreeUri(treeUri)
                }
            }

            LaunchedEffect(Unit) {
                val perms = mutableListOf<String>()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    perms.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
                    perms.add(Manifest.permission.POST_NOTIFICATIONS)
                    perms.add(Manifest.permission.READ_MEDIA_IMAGES)
                    perms.add(Manifest.permission.READ_MEDIA_VIDEO)
                    perms.add(Manifest.permission.READ_MEDIA_AUDIO)
                } else {
                    perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
                    perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    perms.add(Manifest.permission.BLUETOOTH_SCAN)
                    perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
                    perms.add(Manifest.permission.BLUETOOTH_CONNECT)
                }
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
                if (perms.isNotEmpty()) {
                    permissionLauncher.launch(perms.toTypedArray())
                }
            }

            NexSendComposeRoot(
                state = uiState,
                bridge = bridge,
                currentTab = currentTab,
                searchQuery = searchQuery,
                onSelectTab = viewModel::selectTab,
                onSearchQueryChange = viewModel::setSearchQuery,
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
                    handleClipboardPaste()
                },
                onPickCustomDownloadFolder = {
                    val initial = uiState.customDownloadTreeUriString?.let { Uri.parse(it) }
                    customFolderLauncher.launch(initial)
                }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleClipboardPaste() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip
        if (clip == null || clip.itemCount == 0) {
            bridge.showToast("Clipboard is empty — copy text or an image first")
            return
        }
        val firstItem = clip.getItemAt(0)
        val clipUri = firstItem.uri
        if (clipUri != null) {
            val mime = contentResolver.getType(clipUri).orEmpty()
            val kind = if (mime.startsWith("image/")) "PhotoOrVideo" else "File"
            bridge.stageContentUris(listOf(clipUri), kind)
            viewModel.selectTab(FiveScreenTab.TRANSFER)
            return
        }
        val text = firstItem.coerceToText(this)?.toString()
        if (!text.isNullOrBlank()) {
            bridge.stageTextSnippet(text)
            viewModel.selectTab(FiveScreenTab.TRANSFER)
        } else {
            bridge.showToast("Clipboard is empty — copy text or an image first")
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        intent.getStringExtra("nexsend_open_tab")?.let { tab ->
            requestedTabState = tab
        }
        if (intent.getBooleanExtra("nexsend_intent_consumed", false)) {
            return
        }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                intent.putExtra("nexsend_intent_consumed", true)
                var stagedAny = false
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!text.isNullOrBlank()) {
                    bridge.stageTextSnippet(text)
                    stagedAny = true
                }
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                } ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                if (uri != null) {
                    bridge.stageContentUris(listOf(uri), "File")
                    stagedAny = true
                }
                if (stagedAny) {
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                intent.putExtra("nexsend_intent_consumed", true)
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                }
                val fallbackClip = if (uris.isEmpty() && intent.clipData != null) {
                    val list = mutableListOf<Uri>()
                    val cd = intent.clipData!!
                    for (i in 0 until cd.itemCount) {
                        cd.getItemAt(i).uri?.let { list.add(it) }
                    }
                    list
                } else {
                    uris
                }
                if (fallbackClip.isNotEmpty()) {
                    bridge.stageContentUris(fallbackClip, "File")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }
        }
    }

    override fun onDestroy() {
        // Keep NexSendAppHolder running if background service stays alive.
        super.onDestroy()
    }
}
