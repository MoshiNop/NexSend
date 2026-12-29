package app.nexsend.ui

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.NexSendAppHolder
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.ui.theme.resolveIsDarkTheme
import app.nexsend.ui.viewmodel.FiveScreenTab
import app.nexsend.ui.viewmodel.NexSendViewModel

class NexSendActivity : ComponentActivity() {
    private val viewModel: NexSendViewModel by viewModels()
    private var requestedTabState by mutableStateOf<String?>(null)

    private var uiStoppedAtElapsedMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        NexSendAppHolder.warmUpAsync(applicationContext)
        app.nexsend.ui.theme.SoftMotionSettings.load(applicationContext)
        app.nexsend.ui.theme.SoftNearbyView.load(applicationContext)
        useFastestRefreshRate()
        // A share intent is acted on once. When the activity is recreated from saved state or
        // reopened from Recents, Android hands back the original intent; staging (and for a
        // direct share, sending) the same files again would be a duplicate the user never asked for.
        val reopenedFromHistory =
            ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState == null && !reopenedFromHistory) {
            handleIncomingIntent(intent)
        }

        setContent {
            val liveBridgeOpt by viewModel.bridgeFlow.collectAsState()
            // While the app is closing the last engine stays on screen instead of a new one starting.
            val lastBridge = remember { arrayOfNulls<NexSendAndroidBridge>(1) }
            val activeBridge = liveBridgeOpt
                ?: lastBridge[0]?.takeIf { isFinishing }
                ?: viewModel.ensureLiveBridge()
            SideEffect { lastBridge[0] = activeBridge }
            // Nothing is drawn while the app is out of sight, so nothing is collected either.
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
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

            val notifPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { _ -> }

            var askedNotificationPerm by rememberSaveable { mutableStateOf(false) }
            val needsInboundNotifications = uiState.enableNotifications &&
                (!uiState.visibilityMode.equals("Hidden", ignoreCase = true) ||
                    uiState.browserShareRunning ||
                    uiState.isTransferringNow)

            // Proactively request POST_NOTIFICATIONS on Android 13+ when Receive or Web Share is active.
            LaunchedEffect(needsInboundNotifications) {
                if (needsInboundNotifications &&
                    !askedNotificationPerm &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        this@NexSendActivity,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    askedNotificationPerm = true
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            val filePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                val bridge = viewModel.ensureLiveBridge()
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                } else {
                    bridge.setPendingTargetPeer(null)
                }
            }

            // Zero-permission SAF document pickers filtered to Photos & Videos preserve exact original filenames & metadata.
            val photoPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                val bridge = viewModel.ensureLiveBridge()
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "PhotoOrVideo")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                } else {
                    bridge.setPendingTargetPeer(null)
                }
            }

            val videoPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                val bridge = viewModel.ensureLiveBridge()
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "PhotoOrVideo")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                } else {
                    bridge.setPendingTargetPeer(null)
                }
            }

            val audioPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                val bridge = viewModel.ensureLiveBridge()
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                } else {
                    bridge.setPendingTargetPeer(null)
                }
            }

            val docPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                val bridge = viewModel.ensureLiveBridge()
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                } else {
                    bridge.setPendingTargetPeer(null)
                }
            }

            val archivePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                val bridge = viewModel.ensureLiveBridge()
                if (uris.isNotEmpty()) {
                    bridge.stageContentUris(uris, "File")
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                } else {
                    bridge.setPendingTargetPeer(null)
                }
            }

            val vaultFilePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments()
            ) { uris: List<Uri> ->
                if (uris.isNotEmpty()) {
                    viewModel.ensureLiveBridge().lockContentUrisIntoSafeVault(uris, null)
                }
            }

            val customFolderLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocumentTree()
            ) { treeUri: Uri? ->
                if (treeUri != null) {
                    viewModel.ensureLiveBridge().setCustomDownloadTreeUri(treeUri)
                }
            }

            val outgoingFolderLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocumentTree()
            ) { treeUri: Uri? ->
                val bridge = viewModel.ensureLiveBridge()
                if (treeUri != null) {
                    bridge.stageFolderTreeUri(treeUri)
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                } else {
                    bridge.setPendingTargetPeer(null)
                }
            }

            var pendingContactsPermCallback by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
            val contactsPermLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                pendingContactsPermCallback?.invoke(granted)
                pendingContactsPermCallback = null
            }

            var pendingMediaTrashEntries by remember { mutableStateOf<List<RecentFileUiModel>>(emptyList()) }
            val mediaTrashLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartIntentSenderForResult()
            ) { result ->
                val entries = pendingMediaTrashEntries
                pendingMediaTrashEntries = emptyList()
                if (result.resultCode == Activity.RESULT_OK && entries.isNotEmpty()) {
                    viewModel.ensureLiveBridge().onMediaStoreTrashConfirmed(entries)
                }
            }

            LaunchedEffect(activeBridge) {
                activeBridge.refreshAllMediaAndStorage()
            }

            NexSendComposeRoot(
                state = uiState,
                bridge = activeBridge,
                currentTab = currentTab,
                searchQuery = searchQuery,
                onSelectTab = viewModel::selectTab,
                onSearchQueryChange = viewModel::setSearchQuery,
                onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                onPickFolder = { outgoingFolderLauncher.launch(null) },
                onPickPhotos = {
                    photoPickerLauncher.launch(arrayOf("image/*"))
                },
                onPickVideos = {
                    videoPickerLauncher.launch(arrayOf("video/*"))
                },
                onPickAudio = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                onPickDocuments = {
                    docPickerLauncher.launch(
                        arrayOf(
                            "application/pdf",
                            "text/*",
                            "application/msword",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            "application/vnd.ms-excel",
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                        )
                    )
                },
                onPickArchives = {
                    archivePickerLauncher.launch(
                        arrayOf(
                            "application/zip",
                            "application/x-7z-compressed",
                            "application/x-rar-compressed",
                            "application/vnd.rar",
                            "application/gzip",
                            "application/x-gzip",
                            "application/x-tar",
                            "application/x-bzip2",
                            "application/x-xz"
                        )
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
                },
                onRequestMediaStoreTrash = { intentSender, entries ->
                    runCatching {
                        pendingMediaTrashEntries = entries
                        mediaTrashLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                    }.onFailure {
                        pendingMediaTrashEntries = emptyList()
                        activeBridge.moveReceivedFilesToTrashBatch(entries)
                    }
                },
                onRequestContactsPermission = { callback ->
                    if (ContextCompat.checkSelfPermission(
                            this@NexSendActivity,
                            Manifest.permission.READ_CONTACTS
                        ) == PackageManager.PERMISSION_GRANTED
                    ) {
                        callback(true)
                    } else {
                        pendingContactsPermCallback = callback
                        contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                    }
                },
                onStopServiceAndExit = {
                    activeBridge.stopServiceAndExit {
                        finishAndRemoveTask()
                    }
                }
            )
        }
    }

    override fun onStart() {
        super.onStart()
        NexSendAppHolder.onUiStarted()
        val bridge = viewModel.ensureLiveBridge()
        // An unlocked Safe Vault does not stay open indefinitely once the app is out of sight.
        // A short absence (a file picker, a permission dialog) does not lock it.
        val stoppedAt = uiStoppedAtElapsedMs
        if (stoppedAt > 0L &&
            SystemClock.elapsedRealtime() - stoppedAt >= NexSendAndroidBridge.VAULT_BACKGROUND_AUTO_LOCK_MS
        ) {
            bridge.lockSafeVaultSession()
        }
        uiStoppedAtElapsedMs = 0L
        bridge.setAppOnScreen(true)
        NexSendAppHolder.warmUpAsync(applicationContext)
    }

    override fun onStop() {
        uiStoppedAtElapsedMs = SystemClock.elapsedRealtime()
        NexSendAppHolder.onUiStopped()
        NexSendAppHolder.getIfAlive()?.setAppOnScreen(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleClipboardPaste() {
        val bridge = viewModel.ensureLiveBridge()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip
        if (clip == null || clip.itemCount == 0) {
            bridge.setPendingTargetPeer(null)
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
            bridge.setPendingTargetPeer(null)
            bridge.showToast("Clipboard is empty — copy text or an image first")
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val bridge = viewModel.ensureLiveBridge()
        intent.getStringExtra("nexsend_open_tab")?.let { tab ->
            requestedTabState = tab
        }
        if (intent.getBooleanExtra("nexsend_intent_consumed", false)) {
            return
        }
        val directPeerId = intent.getStringExtra(NexSendAndroidBridge.EXTRA_DIRECT_SHARE_PEER_ID)
        if (!directPeerId.isNullOrBlank()) {
            bridge.selectDirectShareTargetPeer(directPeerId)
        }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                intent.putExtra("nexsend_intent_consumed", true)
                var stagedAny = false
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                } ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri

                if (uri != null) {
                    bridge.stageContentUris(listOf(uri), "File", directSharePeerId = directPeerId)
                    stagedAny = true
                }
                if (!text.isNullOrBlank() && uri == null) {
                    bridge.stageTextSnippet(text, directSharePeerId = directPeerId)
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
                    bridge.stageContentUris(fallbackClip, "File", directSharePeerId = directPeerId)
                    viewModel.selectTab(FiveScreenTab.TRANSFER)
                }
            }
        }
    }

    /**
     * Asks for the screen's fastest mode at its present resolution. Many phones hold an app at
     * 60 Hz unless it asks, and everything that moves here follows the screen's own rhythm.
     */
    private fun useFastestRefreshRate() {
        runCatching {
            val screen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val now = screen.mode
            val fastest = screen.supportedModes
                .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
                .maxByOrNull { it.refreshRate } ?: return
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = fastest.modeId
                preferredRefreshRate = fastest.refreshRate
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
    }
}
