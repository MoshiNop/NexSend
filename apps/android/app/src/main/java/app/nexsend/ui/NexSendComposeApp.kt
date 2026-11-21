package app.nexsend.ui

import android.content.Context
import android.content.IntentSender
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.QrPayloadActionKind
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.design.LocalMotionPolicy
import app.nexsend.ui.design.LocalNexSendSnackbarHostState
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.design.NexSendMotion
import app.nexsend.ui.design.NexSendSnackbarHost
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.glass.AuroraMoods
import app.nexsend.ui.glass.Feel
import app.nexsend.ui.glass.GlassOverlayHost
import app.nexsend.ui.glass.GlassOverlayLayer
import app.nexsend.ui.glass.GlassPanel
import app.nexsend.ui.glass.GlassPill
import app.nexsend.ui.glass.GlassStage
import app.nexsend.ui.glass.GlassTab
import app.nexsend.ui.glass.GlassTabs
import app.nexsend.ui.glass.HostWindowInsets
import app.nexsend.ui.glass.LocalBackdrop
import app.nexsend.ui.glass.LocalGlassOverlayHost
import app.nexsend.ui.glass.LocalHostWindowInsets
import app.nexsend.ui.glass.LocalRiseSeenKeys
import app.nexsend.ui.glass.LocalScreenChromeInsets
import app.nexsend.ui.glass.MotionSettings
import app.nexsend.ui.glass.ScreenChromeInsets
import app.nexsend.ui.glass.WashPanel
import app.nexsend.ui.glass.pressable
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import app.nexsend.ui.screens.ConnectScreen
import app.nexsend.ui.screens.FilesScreen
import app.nexsend.ui.screens.HomeScreen
import app.nexsend.ui.screens.SettingsScreen
import app.nexsend.ui.screens.TransferScreen
import app.nexsend.ui.sheets.AddManualPeerSheet
import app.nexsend.ui.sheets.AppInfoDialog
import app.nexsend.ui.sheets.AppsPickerSheet
import app.nexsend.ui.sheets.BrowserUploadApprovalDialog
import app.nexsend.ui.sheets.BrowserVisitorApprovalDialog
import app.nexsend.ui.sheets.CameraQrScannerSheet
import app.nexsend.ui.sheets.GlobalSearchSheet
import app.nexsend.ui.sheets.GroupRoomSheet
import app.nexsend.ui.sheets.HotspotAndBluetoothSheet
import app.nexsend.ui.sheets.IncomingTextDialog
import app.nexsend.ui.sheets.IncomingTransferConsentDialog
import app.nexsend.ui.sheets.LanConfigSheet
import app.nexsend.ui.sheets.LocalSendPinDialog
import app.nexsend.ui.sheets.PairDropSettingsDialog
import app.nexsend.ui.sheets.PhoneCloneSheet
import app.nexsend.ui.sheets.ProfileSheet
import app.nexsend.ui.sheets.ReceiveRadarSheet
import app.nexsend.ui.sheets.SafeVaultSheet
import app.nexsend.ui.sheets.SasPairingVerificationDialog
import app.nexsend.ui.sheets.SendPickerSheet
import app.nexsend.ui.sheets.TrashRestoreSheet
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.Jakarta
import app.nexsend.ui.theme.NexSendTheme
import app.nexsend.ui.theme.clear
import app.nexsend.ui.theme.resolve
import app.nexsend.ui.viewmodel.FiveScreenTab

@Composable
fun NexSendComposeRoot(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    currentTab: FiveScreenTab,
    searchQuery: String,
    onSelectTab: (FiveScreenTab) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPickAudio: () -> Unit,
    onPickDocuments: () -> Unit,
    onPickArchives: () -> Unit,
    onPickFilesForVault: () -> Unit,
    onPasteClipboard: () -> Unit,
    onPickCustomDownloadFolder: () -> Unit,
    onRequestMediaStoreTrash: (IntentSender, List<RecentFileUiModel>) -> Unit = { _, entries ->
        bridge.moveReceivedFilesToTrashBatch(entries)
    },
    onRequestContactsPermission: ((Boolean) -> Unit) -> Unit = { cb ->
        cb(bridge.hasContactsPermission())
    },
    onStopServiceAndExit: () -> Unit = { bridge.stopServiceAndExit() },
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("nexsend_ui_prefs", Context.MODE_PRIVATE) }
    var reduceMotion by rememberSaveable { mutableStateOf(prefs.getBoolean("reduce_motion", false)) }

    NexSendTheme(
        themeMode = state.themeMode,
        reduceMotionOverride = reduceMotion,
        enableHaptics = state.enableSoundAndHaptics,
    ) {
        val snackbarHostState = remember { SnackbarHostState() }
        val motionPolicy = LocalMotionPolicy.current
        val c = clear

        LaunchedEffect(state.statusToast) {
            val toast = state.statusToast
            if (!toast.isNullOrBlank()) {
                snackbarHostState.showSnackbar(
                    message = toast,
                    duration = SnackbarDuration.Short,
                )
                bridge.clearToast()
            }
        }

        var showSendSheet by rememberSaveable { mutableStateOf(false) }
        var showReceiveSheet by rememberSaveable { mutableStateOf(false) }
        var showQrScannerSheet by rememberSaveable { mutableStateOf(false) }
        var showHotspotSheet by rememberSaveable { mutableStateOf(false) }
        var showVaultSheet by rememberSaveable { mutableStateOf(false) }
        var showTrashSheet by rememberSaveable { mutableStateOf(false) }
        var showAppsSheet by rememberSaveable { mutableStateOf(false) }
        var showCloneSheet by rememberSaveable { mutableStateOf(false) }
        var showLanSheet by rememberSaveable { mutableStateOf(false) }
        var showPairDropSettingsDialog by rememberSaveable { mutableStateOf(false) }
        var showAddPeerSheet by rememberSaveable { mutableStateOf(false) }
        var showGroupSheet by rememberSaveable { mutableStateOf(false) }
        var showProfileSheet by rememberSaveable { mutableStateOf(false) }
        var showInfoDialog by rememberSaveable { mutableStateOf(false) }
        var showSearchSheet by rememberSaveable { mutableStateOf(false) }

        val anySheetOpen = showSendSheet || showReceiveSheet || showQrScannerSheet ||
            showHotspotSheet || showVaultSheet || showTrashSheet || showAppsSheet ||
            showCloneSheet || showLanSheet || showPairDropSettingsDialog || showAddPeerSheet ||
            showGroupSheet || showProfileSheet || showInfoDialog || showSearchSheet

        val hasActiveFilesSearch = currentTab == FiveScreenTab.FILES && searchQuery.isNotBlank()
        BackHandler(enabled = hasActiveFilesSearch || currentTab != FiveScreenTab.HOME) {
            if (hasActiveFilesSearch) {
                onSearchQueryChange("")
            } else {
                onSelectTab(FiveScreenTab.HOME)
            }
        }

        var previousTabOrdinal by remember { mutableIntStateOf(currentTab.ordinal) }
        val directionSign = if (currentTab.ordinal >= previousTabOrdinal) 1 else -1
        LaunchedEffect(currentTab) {
            previousTabOrdinal = currentTab.ordinal
        }

        val transferBadgeCount =
            state.stagedItems.size + state.incomingPrompts.size + state.browserUploadApprovals.size

        val currentMood = when (currentTab) {
            FiveScreenTab.HOME -> AuroraMoods.Home
            FiveScreenTab.FILES -> AuroraMoods.Files
            FiveScreenTab.TRANSFER -> AuroraMoods.Transfer
            FiveScreenTab.CONNECT -> AuroraMoods.Connect
            FiveScreenTab.SETTINGS -> AuroraMoods.Settings
        }

        fun handlePeerChosen(peer: PeerUiModel) {
            if (state.stagedItems.isEmpty()) {
                bridge.setPendingTargetPeer(peer)
                showSendSheet = true
            } else {
                bridge.sendStagedToPeer(peer)
                onSelectTab(FiveScreenTab.TRANSFER)
            }
        }

        fun handleOpenHistory(item: HistoryUiModel) {
            val firstPath = item.savedPaths.firstOrNull { it.isNotBlank() }
            if (!firstPath.isNullOrBlank()) {
                bridge.openFilePath(
                    firstPath,
                    displayNameHint = item.fileName,
                    transferIdHint = item.transferId,
                )
            } else {
                bridge.showToast("No saved local file path for ${item.fileName}")
            }
        }

        val effectiveLayoutDirection = if (state.isRtl || NexSendAndroidBridge.isRtlLocale(state.localeCode)) {
            LayoutDirection.Rtl
        } else {
            LayoutDirection.Ltr
        }

        val statusPad = WindowInsets.statusBars.asPaddingValues()
        val navPad = WindowInsets.navigationBars.asPaddingValues()
        val cutoutPad = WindowInsets.displayCutout.asPaddingValues()
        val hostWindowInsets = HostWindowInsets(
            statusTop = maxOf(statusPad.calculateTopPadding(), cutoutPad.calculateTopPadding()),
            navBottom = maxOf(navPad.calculateBottomPadding(), cutoutPad.calculateBottomPadding()),
            navStart = maxOf(
                navPad.calculateStartPadding(effectiveLayoutDirection),
                cutoutPad.calculateStartPadding(effectiveLayoutDirection),
            ),
            navEnd = maxOf(
                navPad.calculateEndPadding(effectiveLayoutDirection),
                cutoutPad.calculateEndPadding(effectiveLayoutDirection),
            ),
        )

        val overlayHost = remember { GlassOverlayHost() }
        val riseSeenKeys = remember { mutableSetOf<String>() }
        CompositionLocalProvider(
            LocalNexSendSnackbarHostState provides snackbarHostState,
            LocalLayoutDirection provides effectiveLayoutDirection,
            LocalHostWindowInsets provides hostWindowInsets,
            LocalGlassOverlayHost provides overlayHost,
            LocalRiseSeenKeys provides riseSeenKeys,
        ) {
            @OptIn(ExperimentalLayoutApi::class)
            val imeVisible = WindowInsets.isImeVisible

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useNavigationRail = maxWidth >= 600.dp && maxHeight >= 480.dp
                val useExpandedTabletPane = maxWidth >= 840.dp && maxHeight >= 520.dp
                val screenChromeInsets = ScreenChromeInsets(
                    top = hostWindowInsets.statusTop + 82.dp,
                    bottom = hostWindowInsets.navBottom + if (!useNavigationRail && !imeVisible) 98.dp else 18.dp,
                )

                GlassStage(
                    mood = currentMood,
                    overlayHost = overlayHost,
                    modifier = Modifier.fillMaxSize(),
                    overlayContent = {
                        GlassOverlayLayer(
                            host = overlayHost,
                            modifier = Modifier.fillMaxSize(),
                        )
                    },
                ) {
                    val wallBackdrop = LocalBackdrop.current
                    val screensBackdrop = rememberLayerBackdrop()
                    val chromeBackdrop = rememberCombinedBackdrop(wallBackdrop, screensBackdrop)

                    Row(modifier = Modifier.fillMaxSize()) {
                        if (useNavigationRail) {
                            CompositionLocalProvider(LocalBackdrop provides chromeBackdrop) {
                                ClearGlassRail(
                                    currentTab = currentTab,
                                    localeCode = state.localeCode,
                                    localizedStrings = state.localizedStrings,
                                    transferBadgeCount = transferBadgeCount,
                                    onSelectTab = onSelectTab,
                                )
                            }
                        }

                        val horizontalSafeSides = if (useNavigationRail) {
                            WindowInsetsSides.End
                        } else {
                            WindowInsetsSides.Horizontal
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        ) {
                            CompositionLocalProvider(LocalScreenChromeInsets provides screenChromeInsets) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .layerBackdrop(screensBackdrop)
                                        .windowInsetsPadding(WindowInsets.safeDrawing.only(horizontalSafeSides)),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1.35f)
                                            .fillMaxHeight(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        if (!state.nativeLibraryLoaded) {
                                            val warnTone = CardTone.Rose.resolve(c)
                                            Box(
                                                modifier = Modifier
                                                    .widthIn(max = 760.dp)
                                                    .fillMaxWidth()
                                                    .padding(
                                                        start = 16.dp,
                                                        end = 16.dp,
                                                        top = screenChromeInsets.top,
                                                        bottom = 6.dp,
                                                    )
                                                    .clip(RoundedCornerShape(18.dp))
                                                    .background(Candy.Tomato.copy(alpha = if (c.isDark) 0.24f else 0.14f))
                                                    .padding(14.dp),
                                            ) {
                                                Text(
                                                    text = state.nativeLoadError
                                                        ?: "Native engine (nexsend_ffi) failed to load on this device ABI. Discovery and transfers are unavailable.",
                                                    style = ClearType.sub,
                                                    color = if (c.isDark) warnTone.fill.first() else Candy.Tomato,
                                                )
                                            }
                                        }

                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .widthIn(max = if (useExpandedTabletPane) 820.dp else 760.dp)
                                                .fillMaxWidth(),
                                        ) {
                                            ClearTabHost(
                                                currentTab = currentTab,
                                                reduceMotion = motionPolicy.reduceMotion,
                                                modifier = Modifier.fillMaxSize(),
                                            ) { targetTab ->
                                                when (targetTab) {
                                                FiveScreenTab.HOME -> HomeScreen(
                                                    state = state,
                                                    onClickSend = {
                                                        bridge.setPendingTargetPeer(null)
                                                        showSendSheet = true
                                                    },
                                                    onClickReceive = { showReceiveSheet = true },
                                                    onScanNow = { bridge.scanNetwork() },
                                                    onAddManualPeer = { showAddPeerSheet = true },
                                                    onSelectRadarPeer = ::handlePeerChosen,
                                                    onWifiDirect = { showHotspotSheet = true },
                                                    onScanQr = { showQrScannerSheet = true },
                                                    onWebLink = { onSelectTab(FiveScreenTab.CONNECT) },
                                                    onCopyPairingCode = {
                                                        bridge.copyTextToClipboard("Pairing Code", state.browserShareCode)
                                                    },
                                                    onOpenHistoryItem = ::handleOpenHistory,
                                                    onMarkAsMyDevice = { deviceId ->
                                                        bridge.setPeerTrust(deviceId, "MyDevice")
                                                    },
                                                    onQueueForOfflinePeer = { deviceId, name ->
                                                        if (state.stagedItems.isEmpty()) {
                                                            showSendSheet = true
                                                            bridge.showToast("Pick files first, then Queue for When Online ($name)")
                                                        } else {
                                                            bridge.queueForOfflinePeer(deviceId, name)
                                                            onSelectTab(FiveScreenTab.TRANSFER)
                                                        }
                                                    },
                                                    onSyncClipboardToMyDevices = {
                                                        bridge.pushClipboardToMyDevices()
                                                    },
                                                )

                                                FiveScreenTab.FILES -> FilesScreen(
                                                    state = state,
                                                    bridge = bridge,
                                                    searchQuery = searchQuery,
                                                    onSearchChange = onSearchQueryChange,
                                                    onPickPhotos = onPickPhotos,
                                                    onPickVideos = onPickVideos,
                                                    onPickAudio = onPickAudio,
                                                    onPickDocuments = onPickDocuments,
                                                    onOpenApps = { showAppsSheet = true },
                                                    onPickArchives = onPickArchives,
                                                    onOpenSafeVault = { showVaultSheet = true },
                                                    onOpenTrash = { showTrashSheet = true },
                                                    onStageRecentFile = { rec ->
                                                        bridge.stageRecentItem(rec)
                                                        onSelectTab(FiveScreenTab.TRANSFER)
                                                    },
                                                    onBatchStaged = {
                                                        onSelectTab(FiveScreenTab.TRANSFER)
                                                    },
                                                    onOpenReceivedFile = { rec ->
                                                        bridge.openFilePath(
                                                            rec.contentUriString.ifBlank { rec.localPath },
                                                            displayNameHint = rec.name,
                                                        )
                                                    },
                                                    onMoveReceivedToVault = { rec ->
                                                        if (!state.vaultUnlocked) {
                                                            showVaultSheet = true
                                                            bridge.showToast("Unlock Safe Vault first to encrypt ${rec.name}")
                                                        } else {
                                                            bridge.moveReceivedFileToVault(rec)
                                                        }
                                                    },
                                                    onMoveReceivedToTrash = { rec ->
                                                        bridge.moveReceivedFileToTrash(rec)
                                                    },
                                                    onRequestMediaStoreTrash = onRequestMediaStoreTrash,
                                                )

                                                FiveScreenTab.TRANSFER -> TransferScreen(
                                                    state = state,
                                                    bridge = bridge,
                                                    onAddFiles = onPickFiles,
                                                    onAddFolder = onPickFolder,
                                                    onOpenQrScanner = { showQrScannerSheet = true },
                                                    onOpenManualPeer = { showAddPeerSheet = true },
                                                    onOpenWebShare = { onSelectTab(FiveScreenTab.CONNECT) },
                                                    onSendToPeer = { peer -> bridge.sendStagedToPeer(peer) },
                                                    onOpenHistoryItem = ::handleOpenHistory,
                                                )

                                                FiveScreenTab.CONNECT -> ConnectScreen(
                                                    state = state,
                                                    bridge = bridge,
                                                    onOpenQrSheet = { showQrScannerSheet = true },
                                                    onOpenLanConfig = { showAddPeerSheet = true },
                                                    onOpenGroupSheet = { showGroupSheet = true },
                                                    onManageSharedFiles = { onSelectTab(FiveScreenTab.TRANSFER) },
                                                    onSendToPeer = ::handlePeerChosen,
                                                )

                                                FiveScreenTab.SETTINGS -> SettingsScreen(
                                                    state = state,
                                                    bridge = bridge,
                                                    onOpenPhoneClone = { showCloneSheet = true },
                                                    onOpenLanConfig = { showLanSheet = true },
                                                    onOpenPairDropSettings = { showPairDropSettingsDialog = true },
                                                    onPickCustomDownloadFolder = onPickCustomDownloadFolder,
                                                    onStopServiceAndExit = onStopServiceAndExit,
                                                    reduceMotion = reduceMotion,
                                                    onToggleReduceMotion = { enabled ->
                                                        reduceMotion = enabled
                                                        MotionSettings.setReduceMotion(context, enabled)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                    }

                                    if (useExpandedTabletPane) {
                                        TabletCompanionSidePane(
                                            state = state,
                                            onScanQr = { showQrScannerSheet = true },
                                            onAddManualPeer = { showAddPeerSheet = true },
                                            onSelectPeer = ::handlePeerChosen,
                                            modifier = Modifier
                                                .weight(0.82f)
                                                .widthIn(max = 360.dp)
                                                .fillMaxHeight()
                                                .padding(
                                                    end = 16.dp,
                                                    top = screenChromeInsets.top,
                                                    bottom = screenChromeInsets.bottom,
                                                ),
                                        )
                                    }
                                }
                            }

                            CompositionLocalProvider(LocalBackdrop provides chromeBackdrop) {
                                FloatingGlassTopBar(
                                    title = NexSendAndroidBridge.localizedNavLabel(
                                        currentTab.name,
                                        state.localeCode,
                                        state.localizedStrings,
                                    ),
                                    alias = state.alias,
                                    useNavigationRail = useNavigationRail,
                                    onOpenSearch = { showSearchSheet = true },
                                    onOpenInfo = { showInfoDialog = true },
                                    modifier = Modifier.align(Alignment.TopCenter),
                                )

                                if (!anySheetOpen) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .padding(
                                                bottom = hostWindowInsets.navBottom +
                                                    if (!useNavigationRail && !imeVisible) 88.dp else 14.dp,
                                            ),
                                    ) {
                                        NexSendSnackbarHost(hostState = snackbarHostState)
                                    }
                                }

                                if (!useNavigationRail && !imeVisible) {
                                    Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                                        ClearBottomDock(
                                            currentTab = currentTab,
                                            localeCode = state.localeCode,
                                            localizedStrings = state.localizedStrings,
                                            transferBadgeCount = transferBadgeCount,
                                            onSelectTab = onSelectTab,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (showSendSheet) {
                SendPickerSheet(
                    targetPeerName = state.pendingTargetPeer?.displayName,
                    onPickFiles = onPickFiles,
                    onPickFolder = onPickFolder,
                    onPickPhotos = onPickPhotos,
                    onPickVideos = onPickVideos,
                    onPasteClipboard = onPasteClipboard,
                    onSendTextNote = { text ->
                        val target = state.pendingTargetPeer
                        if (target != null) {
                            bridge.sendTextToPeer(target, text)
                            bridge.setPendingTargetPeer(null)
                        } else {
                            bridge.stageTextSnippet(text)
                        }
                        onSelectTab(FiveScreenTab.TRANSFER)
                    },
                    onDismissForPicker = { showSendSheet = false },
                    onDismiss = {
                        showSendSheet = false
                        bridge.setPendingTargetPeer(null)
                    },
                )
            }
            if (showReceiveSheet) {
                ReceiveRadarSheet(
                    state = state,
                    bridge = bridge,
                    onDismiss = { showReceiveSheet = false },
                )
            }
            if (showQrScannerSheet) {
                val primaryIp = state.localIps.firstOrNull() ?: "127.0.0.1"
                val pkParam = if (state.publicKeyHex.isNotBlank()) "&pk=${state.publicKeyHex}" else ""
                val fallbackQr = "nexsend://pair?ip=$primaryIp&port=${state.transferPort}&id=${state.deviceId}$pkParam&name=${Uri.encode(state.alias)}&code=${state.browserShareCode}"
                val qrPayload = state.localPairingUri.ifBlank { fallbackQr }
                CameraQrScannerSheet(
                    localQrPayload = qrPayload,
                    localShortCode = state.browserShareCode,
                    onQrDetected = { raw ->
                        val trimmed = raw.trim()
                        val action = NexSendAndroidBridge.classifyScannedQrPayload(trimmed)
                        bridge.connectScannedQrPayload(trimmed)
                        showQrScannerSheet = false
                        if (action.kind == QrPayloadActionKind.NATIVE_PAIRING ||
                            action.kind == QrPayloadActionKind.MANUAL_IP_PEER
                        ) {
                            onSelectTab(
                                if (state.stagedItems.isNotEmpty()) FiveScreenTab.TRANSFER
                                else FiveScreenTab.CONNECT,
                            )
                        }
                    },
                    onCopyUrl = {
                        bridge.copyTextToClipboard("NexSend Pairing Link", qrPayload)
                    },
                    onDismiss = { showQrScannerSheet = false },
                )
            }
            if (showHotspotSheet) {
                HotspotAndBluetoothSheet(state = state, bridge = bridge, onDismiss = { showHotspotSheet = false })
            }
            if (showVaultSheet) {
                SafeVaultSheet(
                    state = state,
                    bridge = bridge,
                    onPickFilesForVault = onPickFilesForVault,
                    onDismiss = { showVaultSheet = false },
                )
            }
            if (showTrashSheet) {
                TrashRestoreSheet(state = state, bridge = bridge, onDismiss = { showTrashSheet = false })
            }
            if (showAppsSheet) {
                AppsPickerSheet(
                    state = state,
                    bridge = bridge,
                    onStagedApp = { onSelectTab(FiveScreenTab.TRANSFER) },
                    onDismiss = { showAppsSheet = false },
                )
            }
            if (showCloneSheet) {
                PhoneCloneSheet(
                    state = state,
                    bridge = bridge,
                    onRequestContactsPermission = onRequestContactsPermission,
                    onBundleCreated = { onSelectTab(FiveScreenTab.TRANSFER) },
                    onDismiss = { showCloneSheet = false },
                )
            }
            if (showLanSheet) {
                LanConfigSheet(state = state, bridge = bridge, onDismiss = { showLanSheet = false })
            }
            if (showPairDropSettingsDialog) {
                PairDropSettingsDialog(
                    state = state,
                    bridge = bridge,
                    onDismiss = { showPairDropSettingsDialog = false },
                )
            }
            if (showAddPeerSheet) {
                AddManualPeerSheet(state = state, bridge = bridge, onDismiss = { showAddPeerSheet = false })
            }
            if (showGroupSheet) {
                GroupRoomSheet(state = state, bridge = bridge, onDismiss = { showGroupSheet = false })
            }
            if (showProfileSheet) {
                ProfileSheet(
                    state = state,
                    bridge = bridge,
                    onPickCustomDownloadFolder = onPickCustomDownloadFolder,
                    onDismiss = { showProfileSheet = false },
                )
            }
            if (showInfoDialog) {
                AppInfoDialog(
                    state = state,
                    bridge = bridge,
                    onEditDeviceProfile = { showProfileSheet = true },
                    onDismiss = { showInfoDialog = false },
                )
            }
            if (showSearchSheet) {
                GlobalSearchSheet(
                    state = state,
                    bridge = bridge,
                    onStagedFromSearch = { onSelectTab(FiveScreenTab.TRANSFER) },
                    onSelectPeer = ::handlePeerChosen,
                    onDismiss = { showSearchSheet = false },
                )
            }

            // Single Prioritized Modal Queue — renders at most ONE modal dialog at a time.
            val topIncoming = state.incomingPrompts.firstOrNull()
            val topSas = state.sasPrompts.firstOrNull()
            val topLocalSendPin = state.localSendPinPrompts.firstOrNull()
            val topVisitor = state.browserVisitorApprovals.firstOrNull()
            val topUpload = state.browserUploadApprovals.firstOrNull()
            val topText = state.incomingTextAlert

            when {
                topIncoming != null -> {
                    val matchingSas = state.sasPrompts.firstOrNull {
                        topIncoming.senderDeviceId.isNotBlank() && it.deviceId == topIncoming.senderDeviceId
                    } ?: topSas
                    IncomingTransferConsentDialog(
                        prompt = topIncoming,
                        defaultDownloadDir = state.downloadDir,
                        storageFreeGb = state.storageFreeGb,
                        inlineSasPrompt = matchingSas,
                        onDecision = { decision, overrideTreeUri, overrideLabel, acceptedIds, acceptedPaths ->
                            bridge.respondToIncomingTransferWithOptions(
                                transferId = topIncoming.transferId,
                                decision = decision,
                                senderDeviceId = topIncoming.senderDeviceId.ifBlank { matchingSas?.deviceId },
                                overrideTreeUri = overrideTreeUri,
                                overrideSaveDirLabel = overrideLabel,
                                acceptedFileIds = acceptedIds,
                                acceptedRelativePaths = acceptedPaths,
                            )
                            if (decision != "Decline") {
                                onSelectTab(FiveScreenTab.TRANSFER)
                            }
                        },
                    )
                }

                topSas != null -> {
                    SasPairingVerificationDialog(
                        prompt = topSas,
                        onDecision = { confirmed, trustDevice ->
                            bridge.respondToSasVerification(topSas.deviceId, confirmed, trustDevice)
                        },
                    )
                }

                topLocalSendPin != null -> {
                    LocalSendPinDialog(
                        prompt = topLocalSendPin,
                        onRespond = { pin ->
                            bridge.respondToLocalSendPin(topLocalSendPin.transferId, pin)
                        },
                    )
                }

                topVisitor != null -> {
                    BrowserVisitorApprovalDialog(
                        approval = topVisitor,
                        onDecision = { allow, trustSession ->
                            bridge.respondToBrowserVisitorAccess(topVisitor.requestId, allow, trustSession)
                        },
                    )
                }

                topUpload != null -> {
                    BrowserUploadApprovalDialog(
                        approval = topUpload,
                        onDecision = { allow ->
                            bridge.respondToBrowserUpload(topUpload.requestId, allow)
                        },
                    )
                }

                topText != null -> {
                    IncomingTextDialog(
                        alert = topText,
                        onCopy = { bridge.copyTextToClipboard("NexSend Text", topText.textContent) },
                        onDismiss = { bridge.dismissIncomingText() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ClearTabHost(
    currentTab: FiveScreenTab,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (FiveScreenTab) -> Unit,
) {
    val holder = rememberSaveableStateHolder()
    var shown by remember { mutableStateOf(currentTab) }
    var leaving by remember { mutableStateOf<FiveScreenTab?>(null) }
    var forward by remember { mutableStateOf(true) }
    val p = remember { Animatable(1f) }

    LaunchedEffect(currentTab, reduceMotion) {
        if (currentTab == shown) return@LaunchedEffect
        val isReversal = leaving == currentTab
        val nextForward = currentTab.ordinal >= shown.ordinal
        leaving = shown
        shown = currentTab
        forward = nextForward
        if (reduceMotion) {
            p.snapTo(1f)
            leaving = null
        } else {
            val startP = if (isReversal) (1f - p.value).coerceIn(0.05f, 0.95f) else 0f
            p.snapTo(startP)
            p.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.96f,
                    stiffness = 460f,
                    visibilityThreshold = 0.0005f,
                ),
            )
            leaving = null
        }
    }

    var homeSeen by remember { mutableStateOf(currentTab == FiveScreenTab.HOME) }
    if (shown == FiveScreenTab.HOME) homeSeen = true

    val activeTabs = buildList {
        if (homeSeen && FiveScreenTab.HOME != leaving && FiveScreenTab.HOME != shown) {
            add(FiveScreenTab.HOME)
        }
        leaving?.let(::add)
        add(shown)
    }

    Box(modifier) {
        for (tab in activeTabs) {
            key(tab.name) {
                val isIncoming = tab == shown
                val hidden = tab != shown && tab != leaving
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (hidden) {
                                Modifier.pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                        }
                                    }
                                }
                            } else Modifier,
                        )
                        .graphicsLayer {
                            if (hidden) {
                                alpha = 0f
                                return@graphicsLayer
                            }
                            val v = p.value.coerceIn(0f, 1f)
                            val dir = if (forward) 1f else -1f
                            if (isIncoming) {
                                translationX = dir * size.width * 0.22f * (1f - v)
                                alpha = (v * 1.35f).coerceIn(0f, 1f)
                            } else {
                                translationX = -dir * size.width * 0.12f * v
                                alpha = (1f - v * 1.55f).coerceIn(0f, 1f)
                            }
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        },
                ) {
                    holder.SaveableStateProvider(tab.name) {
                        content(tab)
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingGlassTopBar(
    title: String,
    alias: String,
    useNavigationRail: Boolean,
    onOpenSearch: () -> Unit,
    onOpenInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val insetSides = if (useNavigationRail) {
        WindowInsetsSides.Top + WindowInsetsSides.End
    } else {
        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(insetSides))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        HeaderAvatarBar(
            title = title,
            alias = alias,
            onOpenSearch = onOpenSearch,
            onOpenInfo = onOpenInfo,
            modifier = Modifier.widthIn(max = 760.dp),
        )
    }
}

@Composable
private fun ClearGlassRail(
    currentTab: FiveScreenTab,
    localeCode: String,
    localizedStrings: Map<String, String>,
    transferBadgeCount: Int,
    onSelectTab: (FiveScreenTab) -> Unit,
) {
    val c = clear
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        GlassPanel(
            shape = RoundedCornerShape(30.dp),
            modifier = Modifier
                .width(86.dp)
                .fillMaxHeight(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 14.dp, horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NexSendBrandMark(size = 38.dp)
                Spacer(Modifier.height(6.dp))
                FiveScreenTab.entries.forEach { tab ->
                    val selected = currentTab == tab
                    val tint = tabAccent(tab)
                    val label = NexSendAndroidBridge.localizedNavLabel(tab.name, localeCode, localizedStrings)
                    val badge = if (tab == FiveScreenTab.TRANSFER && transferBadgeCount > 0) {
                        if (transferBadgeCount > 99) "99+" else transferBadgeCount.toString()
                    } else null

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (selected) tint.copy(alpha = if (c.isDark) 0.24f else 0.14f)
                                else Color.Transparent,
                                RoundedCornerShape(20.dp),
                            )
                            .pressable(onClick = { onSelectTab(tab) }, feel = Feel.Tap, role = Role.Tab)
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                this.selected = selected
                                contentDescription = if (badge != null) "$label ($badge)" else label
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Icon(
                                imageVector = tabIconVector(tab),
                                contentDescription = null,
                                tint = if (selected) tint else c.muted,
                                modifier = Modifier.size(21.dp),
                            )
                            if (badge != null) {
                                Box(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(tint)
                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                ) {
                                    Text(badge, style = ClearType.fine, color = Color.White)
                                }
                            }
                        }
                        Text(
                            text = label,
                            style = ClearType.hint.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 10.5.sp,
                            ),
                            color = if (selected) tint else c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ClearBottomDock(
    currentTab: FiveScreenTab,
    localeCode: String,
    localizedStrings: Map<String, String>,
    transferBadgeCount: Int,
    onSelectTab: (FiveScreenTab) -> Unit,
) {
    val tabs = FiveScreenTab.entries.map { tab ->
        val badge = if (tab == FiveScreenTab.TRANSFER && transferBadgeCount > 0) {
            if (transferBadgeCount > 99) "99+" else transferBadgeCount.toString()
        } else null
        GlassTab(
            icon = tabIconVector(tab),
            label = NexSendAndroidBridge.localizedNavLabel(tab.name, localeCode, localizedStrings),
            badge = badge,
            tint = tabAccent(tab),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        GlassTabs(
            tabs = tabs,
            selectedIndex = currentTab.ordinal,
            onSelected = { idx -> onSelectTab(FiveScreenTab.entries[idx]) },
            modifier = Modifier.widthIn(max = 560.dp),
        )
    }
}

@Composable
private fun TabletCompanionSidePane(
    state: AndroidUiState,
    onScanQr: () -> Unit,
    onAddManualPeer: () -> Unit,
    onSelectPeer: (PeerUiModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = clear
    GlassPanel(shape = RoundedCornerShape(28.dp), modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Quick Connect",
                style = ClearType.card,
                color = c.ink,
            )
            Text(
                text = "${state.alias} • ${state.localIps.firstOrNull() ?: "Offline"}:${state.transferPort}",
                style = ClearType.label.copy(fontFamily = Jakarta, color = c.muted),
            )
            SegmentedCodeStrip(code = state.browserShareCode)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassPill(label = "Scan QR", onClick = onScanQr, accent = Candy.Sky, modifier = Modifier.weight(1f))
                GlassPill(label = "Enter Code", onClick = onAddManualPeer, modifier = Modifier.weight(1f))
            }

            HorizontalDivider(color = c.hair)

            Text(
                text = "Nearby Devices (${state.nearbyPeers.size})",
                style = ClearType.item.copy(fontWeight = FontWeight.Bold),
                color = c.ink,
            )
            if (state.nearbyPeers.isEmpty()) {
                Text(
                    text = "Listening for NexSend peers on this Wi-Fi...",
                    style = ClearType.sub,
                    color = c.muted,
                )
            } else {
                state.nearbyPeers.take(8).forEach { peer ->
                    WashPanel(
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressable(onClick = { onSelectPeer(peer) }, role = Role.Button),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(Candy.Lime),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = peer.displayName,
                                    style = ClearType.item.copy(fontSize = 14.sp),
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${peer.platform} • ${peer.ipPort}",
                                    style = ClearType.hint,
                                    color = c.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun tabIconVector(tab: FiveScreenTab): ImageVector = when (tab) {
    FiveScreenTab.HOME -> LucideIcons.House
    FiveScreenTab.FILES -> LucideIcons.Folder
    FiveScreenTab.TRANSFER -> LucideIcons.ArrowLeftRight
    FiveScreenTab.CONNECT -> LucideIcons.TabletSmartphone
    FiveScreenTab.SETTINGS -> LucideIcons.Settings
}

private fun tabAccent(tab: FiveScreenTab): Color = when (tab) {
    FiveScreenTab.HOME -> Candy.Sky
    FiveScreenTab.FILES -> Candy.Grape
    FiveScreenTab.TRANSFER -> Candy.Mint
    FiveScreenTab.CONNECT -> Candy.Tangerine
    FiveScreenTab.SETTINGS -> Candy.InkBlue
}
