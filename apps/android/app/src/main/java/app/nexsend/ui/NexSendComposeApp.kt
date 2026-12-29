package app.nexsend.ui

import app.nexsend.ui.components.PageBarHost
import app.nexsend.ui.components.LocalPageBarHost
import app.nexsend.ui.components.DockTop
import android.content.IntentSender
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.QrPayloadActionKind
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.art.LocalScenery
import app.nexsend.ui.art.LocalSceneryPage
import app.nexsend.ui.art.PageScenery
import app.nexsend.ui.art.SceneryHost
import app.nexsend.ui.art.SceneryPage
import app.nexsend.ui.components.HistoryAction
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.VisibilityChoice
import app.nexsend.ui.components.trustLabel
import app.nexsend.ui.components.visibilityChoiceOf
import app.nexsend.ui.components.visibilitySummary
import app.nexsend.ui.screens.CONNECT_DEVICES
import app.nexsend.ui.screens.CONNECT_WEB_LINK
import app.nexsend.ui.screens.ConnectScreen
import app.nexsend.ui.screens.FilesScreen
import app.nexsend.ui.screens.HomeScreen
import app.nexsend.ui.screens.NetworkScreen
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
import app.nexsend.ui.sheets.QuickShareCodeDialog
import app.nexsend.ui.sheets.ReceiveRadarSheet
import app.nexsend.ui.sheets.SafeVaultSheet
import app.nexsend.ui.sheets.SasPairingVerificationDialog
import app.nexsend.ui.sheets.SendPickerSheet
import app.nexsend.ui.sheets.TrashRestoreSheet
import app.nexsend.ui.soft.LocalPageArrival
import app.nexsend.ui.soft.SoftBottomBar
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftCodeBoxes
import app.nexsend.ui.soft.SoftEase
import app.nexsend.ui.soft.SoftHeader
import app.nexsend.ui.soft.SoftNavRail
import app.nexsend.ui.soft.SoftNavTabItem
import app.nexsend.ui.soft.SoftToastBanner
import app.nexsend.ui.soft.rememberPageArrival
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.theme.LocalSoftMotion
import app.nexsend.ui.theme.LocalSoftWindowLayout
import app.nexsend.ui.theme.NexSendTheme
import app.nexsend.ui.theme.SoftMotionSettings
import app.nexsend.ui.theme.SoftNearbyView
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.resolveSoftWindowLayout
import app.nexsend.ui.theme.soft
import app.nexsend.ui.viewmodel.FiveScreenTab
import kotlinx.coroutines.delay

/** The width of the home page where it has two columns. */
private val TwoColumnWidth = 1080.dp

/** Material 3 emphasized easing: quick to start, long to settle. */
private val EmphasizedEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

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
    onRequestMediaStoreTrash: (IntentSender, List<RecentFileUiModel>) -> Unit = { _, _ -> },
    onRequestContactsPermission: ((Boolean) -> Unit) -> Unit = { cb -> cb(bridge.hasContactsPermission()) },
    onStopServiceAndExit: () -> Unit
) {
    val context = LocalContext.current

    var lastMainTabName by rememberSaveable { mutableStateOf(FiveScreenTab.HOME.name) }
    LaunchedEffect(currentTab) {
        if (currentTab == FiveScreenTab.HOME ||
            currentTab == FiveScreenTab.FILES ||
            currentTab == FiveScreenTab.TRANSFER ||
            currentTab == FiveScreenTab.CONNECT
        ) {
            lastMainTabName = currentTab.name
        }
    }
    val lastMainTab = remember(lastMainTabName) {
        FiveScreenTab.entries.firstOrNull { it.name == lastMainTabName } ?: FiveScreenTab.HOME
    }

    var showSendSheet by rememberSaveable { mutableStateOf(false) }
    var showReceiveSheet by rememberSaveable { mutableStateOf(false) }
    var showQrSheet by rememberSaveable { mutableStateOf(false) }
    var qrSheetInitialTab by rememberSaveable { mutableIntStateOf(0) }
    var showManualPeerSheet by rememberSaveable { mutableStateOf(false) }
    var showHotspotSheet by rememberSaveable { mutableStateOf(false) }
    var showLanConfigSheet by rememberSaveable { mutableStateOf(false) }
    var showPairDropSettingsDialog by rememberSaveable { mutableStateOf(false) }
    var showQuickShareCodeDialog by rememberSaveable { mutableStateOf(false) }
    var showGroupSheet by rememberSaveable { mutableStateOf(false) }
    var showVaultSheet by rememberSaveable { mutableStateOf(false) }
    var showTrashSheet by rememberSaveable { mutableStateOf(false) }
    var showAppsSheet by rememberSaveable { mutableStateOf(false) }
    var showPhoneCloneSheet by rememberSaveable { mutableStateOf(false) }
    var showProfileSheet by rememberSaveable { mutableStateOf(false) }
    var showSearchSheet by rememberSaveable { mutableStateOf(false) }
    var showInfoDialog by rememberSaveable { mutableStateOf(false) }
    var connectSection by rememberSaveable { mutableIntStateOf(CONNECT_WEB_LINK) }

    // A visitor or an upload waits for an answer: Connect opens on the web link.
    val webRequests = state.browserVisitorApprovals.size + state.browserUploadApprovals.size
    LaunchedEffect(webRequests) {
        if (webRequests > 0) connectSection = CONNECT_WEB_LINK
    }
    val openConnect: (Int) -> Unit = { section ->
        connectSection = section
        onSelectTab(FiveScreenTab.CONNECT)
    }

    val reduceMotion = SoftMotionSettings.reduceMotion

    val openHistoryItem: (HistoryUiModel) -> Unit = { item ->
        val path = item.savedPaths.firstOrNull()
        if (!path.isNullOrBlank()) {
            bridge.openFilePath(path, displayNameHint = item.fileName, transferIdHint = item.transferId)
        } else {
            onSelectTab(FiveScreenTab.TRANSFER)
        }
    }
    val onHistoryAction: (HistoryUiModel, HistoryAction) -> Unit = { item, action ->
        when (action) {
            HistoryAction.Retry -> bridge.retryOutgoingTransfer(item.transferId)
            HistoryAction.Open -> openHistoryItem(item)
            HistoryAction.ShowInFolder -> bridge.showInFolder(item)
            HistoryAction.Share -> bridge.shareHistoryItem(item)
            HistoryAction.Remove -> bridge.removeHistoryItem(item.transferId)
        }
    }

    // Auto-dismiss transient toast banner
    LaunchedEffect(state.statusToast) {
        if (!state.statusToast.isNullOrBlank()) {
            delay(3200L)
            bridge.clearToast()
        }
    }

    // Auto-navigate to Transfers when a transfer starts
    LaunchedEffect(state.activeTransfers.size) {
        if (state.activeTransfers.isNotEmpty() && currentTab == FiveScreenTab.HOME) {
            onSelectTab(FiveScreenTab.TRANSFER)
        }
    }

    // Back handling for pushed screens and sheets
    BackHandler(enabled = currentTab == FiveScreenTab.NETWORK || currentTab == FiveScreenTab.SETTINGS) {
        when (currentTab) {
            FiveScreenTab.NETWORK -> onSelectTab(FiveScreenTab.SETTINGS)
            FiveScreenTab.SETTINGS -> onSelectTab(lastMainTab)
            else -> Unit
        }
    }

    NexSendTheme(
        themeMode = state.themeMode,
        systemDark = isSystemInDarkTheme(),
        skin = state.uiSkin,
        accent = state.uiAccent,
    ) {
        CompositionLocalProvider(
            // The interface is English only, so it reads left to right whatever the system language.
            LocalLayoutDirection provides LayoutDirection.Ltr,
            LocalPageBarHost provides remember { PageBarHost() },
        ) {
            val s = soft
            val pageBar = LocalPageBarHost.current.current
            val isSubScreen = currentTab == FiveScreenTab.SETTINGS || currentTab == FiveScreenTab.NETWORK
            val transferBadgeCount = state.activeTransfers.size + state.stagedItems.size

            val homeLabel = "Home"
            val filesLabel = "Files"
            val transferLabel = "Transfer"
            val connectLabel = "Connect"
            val badgeText = if (transferBadgeCount > 0) {
                if (transferBadgeCount > 99) "99+" else transferBadgeCount.toString()
            } else null

            val leftTabs = remember(homeLabel, filesLabel) {
                listOf(
                    SoftNavTabItem(FiveScreenTab.HOME.name, homeLabel, LucideIcons.House),
                    SoftNavTabItem(FiveScreenTab.FILES.name, filesLabel, LucideIcons.Folder),
                )
            }
            val rightTabs = remember(transferLabel, connectLabel, badgeText) {
                listOf(
                    SoftNavTabItem(FiveScreenTab.TRANSFER.name, transferLabel, LucideIcons.ArrowLeftRight, badgeText),
                    SoftNavTabItem(FiveScreenTab.CONNECT.name, connectLabel, LucideIcons.Radio),
                )
            }
            val allPrimaryTabs = remember(leftTabs, rightTabs) { leftTabs + rightTabs }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(s.canvas)
                    .testTag("nexsend_soft_root"),
            ) {
                val windowLayout = remember(maxWidth, maxHeight) {
                    resolveSoftWindowLayout(maxWidth = maxWidth, maxHeight = maxHeight)
                }
                val useNavigationRail = windowLayout.useNavigationRail
                // The home page has two columns of its own there.
                val showTabletSidePane = windowLayout.showCompanionPane && !isSubScreen &&
                    currentTab != FiveScreenTab.HOME
                val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()

                val primaryBottomPadding = if (!useNavigationRail) {
                    maxOf(navBarBottom + windowLayout.bottomBarClearance, imeBottom + 24.dp)
                } else {
                    maxOf(navBarBottom, imeBottom) + 28.dp
                }
                val screenPadding = PaddingValues(
                    start = windowLayout.horizontalMargin,
                    end = windowLayout.horizontalMargin,
                    top = 8.dp,
                    bottom = primaryBottomPadding,
                )
                val subScreenPadding = PaddingValues(
                    start = windowLayout.horizontalMargin,
                    end = windowLayout.horizontalMargin,
                    top = 10.dp,
                    bottom = maxOf(navBarBottom, imeBottom) + 28.dp,
                )
                fun contentWidth(tab: FiveScreenTab) =
                    if (tab == FiveScreenTab.HOME && windowLayout.twoColumnHome) TwoColumnWidth else windowLayout.maxContentWidth
                val contentFrameMaxWidth = contentWidth(currentTab) + windowLayout.horizontalMargin * 2

                CompositionLocalProvider(LocalSoftWindowLayout provides windowLayout) {
                // The landscape behind every page. It stands under the page's title and leaves with it.
                val scenery = remember { SceneryHost() }
                val density = LocalDensity.current
                PageScenery(host = scenery, page = currentTab.scenery)

                Row(modifier = Modifier.fillMaxSize()) {
                    if (useNavigationRail) {
                        SoftNavRail(
                            tabs = allPrimaryTabs,
                            selectedTabId = if (isSubScreen) lastMainTab.name else currentTab.name,
                            alias = state.alias,
                            onSelectTab = { id ->
                                FiveScreenTab.entries.firstOrNull { it.name == id }?.let(onSelectTab)
                            },
                            onSendFabClick = {
                                bridge.setPendingTargetPeer(null)
                                showSendSheet = true
                            },
                            onOpenSettings = { onSelectTab(FiveScreenTab.SETTINGS) },
                            modifier = Modifier
                                .fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        val saveableHolder = rememberSaveableStateHolder()
                        val motionReduced = LocalSoftMotion.current.reduced

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(
                                    WindowInsets.safeDrawing.only(
                                        when {
                                            useNavigationRail && showTabletSidePane -> WindowInsetsSides.Top
                                            useNavigationRail -> WindowInsetsSides.Top + WindowInsetsSides.End
                                            else -> WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                                        }
                                    )
                                ),
                        ) {
                            // Persistent SoftHeader on the 4 primary tabs, aligned cleanly with content margins
                            if (!isSubScreen) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            horizontal = windowLayout.horizontalMargin,
                                            vertical = if (windowLayout.isCompactHeight) 6.dp else 10.dp,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    SoftHeader(
                                        alias = state.alias,
                                        status = visibilitySummary(state.visibilityMode, state.timerRemainingSecs),
                                        live = visibilityChoiceOf(state.visibilityMode, state.timerRemainingSecs) != VisibilityChoice.Hidden,
                                        onOpenStatus = { showReceiveSheet = true },
                                        onOpenSearch = { showSearchSheet = true },
                                        onOpenSettings = { onSelectTab(FiveScreenTab.SETTINGS) },
                                        modifier = Modifier
                                            .widthIn(max = contentWidth(currentTab))
                                            .fillMaxWidth(),
                                    )
                                }
                            }

                            if (!state.nativeLibraryLoaded) {
                                SoftCard(
                                    backgroundColor = soft.badSoft,
                                    shape = RoundedCornerShape(18.dp),
                                    contentPadding = PaddingValues(14.dp),
                                    modifier = Modifier
                                        .widthIn(max = windowLayout.maxContentWidth)
                                        .fillMaxWidth()
                                        .padding(horizontal = windowLayout.horizontalMargin, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = state.nativeLoadError ?: "NexSend could not start its transfer engine on this phone.",
                                        style = SoftType.meta,
                                        color = soft.bad,
                                    )
                                }
                            }

                            AnimatedContent(
                                targetState = currentTab,
                                transitionSpec = {
                                    if (motionReduced) {
                                        fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                                    } else {
                                        val pushingSub = targetState == FiveScreenTab.SETTINGS || targetState == FiveScreenTab.NETWORK
                                        val poppingSub = initialState == FiveScreenTab.SETTINGS || initialState == FiveScreenTab.NETWORK
                                        // Material motion. A pushed screen and the one beneath it
                                        // travel together along one axis; tabs fade through.
                                        // Everything is transform and alpha, so no frame lays out.
                                        val glide = tween<IntOffset>(durationMillis = 320, easing = EmphasizedEasing)
                                        when {
                                            pushingSub && !poppingSub -> {
                                                (slideInHorizontally(glide) { it / 6 } + fadeIn(tween(200, delayMillis = 50))) togetherWith
                                                    (slideOutHorizontally(glide) { -it / 6 } + fadeOut(tween(100)))
                                            }
                                            poppingSub && !pushingSub -> {
                                                (slideInHorizontally(glide) { -it / 6 } + fadeIn(tween(200, delayMillis = 50))) togetherWith
                                                    (slideOutHorizontally(glide) { it / 6 } + fadeOut(tween(100)))
                                            }
                                            else -> {
                                                (
                                                    fadeIn(tween(210, delayMillis = 70, easing = LinearOutSlowInEasing)) +
                                                        scaleIn(tween(280, delayMillis = 70, easing = EmphasizedEasing), initialScale = 0.97f)
                                                    ) togetherWith fadeOut(tween(90))
                                            }
                                        }
                                    }
                                },
                                label = "soft_screen_transition",
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .onGloballyPositioned { at ->
                                        val origin = at.positionInRoot()
                                        val frame = minOf(at.size.width.toFloat(), with(density) { contentFrameMaxWidth.toPx() })
                                        scenery.pageTop = origin.y
                                        scenery.pageStart = origin.x + (at.size.width - frame) / 2f +
                                            with(density) { windowLayout.horizontalMargin.toPx() }
                                    },
                            ) { targetTab ->
                                CompositionLocalProvider(
                                    LocalScenery provides scenery,
                                    LocalSceneryPage provides targetTab.scenery,
                                    LocalPageArrival provides rememberPageArrival(),
                                ) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .widthIn(max = contentWidth(targetTab) + windowLayout.horizontalMargin * 2)
                                            .fillMaxSize(),
                                    ) {
                                        saveableHolder.SaveableStateProvider(targetTab.name) {
                                            when (targetTab) {
                                                FiveScreenTab.HOME -> HomeScreen(
                                                    state = state,
                                                    contentPadding = screenPadding,
                                                onClickSend = {
                                                    bridge.setPendingTargetPeer(null)
                                                    showSendSheet = true
                                                },
                                                onClickReceive = { showReceiveSheet = true },
                                                onScanNow = { bridge.scanNetwork() },
                                                onAddManualPeer = { showManualPeerSheet = true },
                                                onSelectRadarPeer = { peer ->
                                                    if (state.stagedItems.isNotEmpty()) {
                                                        bridge.sendStagedToPeer(peer)
                                                        onSelectTab(FiveScreenTab.TRANSFER)
                                                    } else {
                                                        bridge.setPendingTargetPeer(peer)
                                                        showSendSheet = true
                                                    }
                                                },
                                                onWifiDirect = { showHotspotSheet = true },
                                                onScanQr = {
                                                    qrSheetInitialTab = 0
                                                    showQrSheet = true
                                                },
                                                onWebLink = { openConnect(CONNECT_WEB_LINK) },
                                                onOpenTransfers = { onSelectTab(FiveScreenTab.TRANSFER) },
                                                onCopyPairingCode = {
                                                    bridge.copyTextToClipboard("Pairing Code", state.browserShareCode)
                                                },
                                                onOpenHistoryItem = openHistoryItem,
                                                onRemoveStaged = bridge::removeOrTrashQueueItem,
                                                onSendStaged = { devices ->
                                                    bridge.sendStagedToPeers(devices)
                                                    onSelectTab(FiveScreenTab.TRANSFER)
                                                },
                                                onShareStagedAsLink = {
                                                    if (!state.browserShareRunning) bridge.setBrowserShareStatus(true)
                                                    openConnect(CONNECT_WEB_LINK)
                                                },
                                                onHistoryAction = onHistoryAction,
                                                nearbyAsList = SoftNearbyView.asList,
                                                onSetNearbyAsList = { SoftNearbyView.setAsList(context, it) },
                                                onOpenDevices = { openConnect(CONNECT_DEVICES) },
                                                onQueueForOfflinePeer = { deviceId, displayName ->
                                                    if (state.stagedItems.isNotEmpty()) {
                                                        bridge.queueForOfflinePeer(deviceId, displayName)
                                                        onSelectTab(FiveScreenTab.TRANSFER)
                                                    } else {
                                                        showSendSheet = true
                                                    }
                                                },
                                                onSyncClipboardToMyDevices = {
                                                    bridge.pushClipboardToMyDevices()
                                                },
                                            )

                                            FiveScreenTab.FILES -> FilesScreen(
                                                state = state,
                                                bridge = bridge,
                                                contentPadding = screenPadding,
                                                searchQuery = searchQuery,
                                                onSearchChange = onSearchQueryChange,
                                                onOpenSafeVault = { showVaultSheet = true },
                                                onOpenTrash = { showTrashSheet = true },
                                                onOpenTransfers = { onSelectTab(FiveScreenTab.TRANSFER) },
                                                onOpenWebShare = { openConnect(CONNECT_WEB_LINK) },
                                                onOpenQrScanner = {
                                                    qrSheetInitialTab = 0
                                                    showQrSheet = true
                                                },
                                                onOpenReceivedFile = { item ->
                                                    bridge.openFilePath(
                                                        item.contentUriString.ifBlank { item.localPath },
                                                        displayNameHint = item.name,
                                                    )
                                                },
                                                onMoveReceivedToVault = { item ->
                                                    bridge.moveReceivedFileToVault(item)
                                                },
                                                onMoveReceivedToTrash = { item ->
                                                    bridge.moveReceivedFileToTrash(item)
                                                },
                                                onRequestMediaStoreTrash = onRequestMediaStoreTrash,
                                            )

                                            FiveScreenTab.TRANSFER -> TransferScreen(
                                                state = state,
                                                bridge = bridge,
                                                contentPadding = screenPadding,
                                                onAddFiles = onPickFiles,
                                                onAddFolder = onPickFolder,
                                                onOpenQrScanner = {
                                                    qrSheetInitialTab = 0
                                                    showQrSheet = true
                                                },
                                                onOpenManualPeer = { showManualPeerSheet = true },
                                                onOpenWebShare = { openConnect(CONNECT_WEB_LINK) },
                                                onSendToPeer = { peer -> bridge.sendStagedToPeer(peer) },
                                                onHistoryAction = onHistoryAction,
                                                onOpenHistoryItem = { item ->
                                                    val path = item.savedPaths.firstOrNull()
                                                    if (!path.isNullOrBlank()) {
                                                        bridge.openFilePath(
                                                            path,
                                                            displayNameHint = item.fileName,
                                                            transferIdHint = item.transferId,
                                                        )
                                                    } else {
                                                        bridge.copyTextToClipboard("Transfer Record", item.fileName)
                                                    }
                                                },
                                            )

                                            FiveScreenTab.CONNECT -> ConnectScreen(
                                                state = state,
                                                bridge = bridge,
                                                contentPadding = screenPadding,
                                                section = connectSection,
                                                onSectionChange = { connectSection = it },
                                                onScanQr = {
                                                    qrSheetInitialTab = 0
                                                    showQrSheet = true
                                                },
                                                onOpenQrSheet = {
                                                    qrSheetInitialTab = 1
                                                    showQrSheet = true
                                                },
                                                onOpenLanConfig = { showLanConfigSheet = true },
                                                onOpenGroupSheet = { showGroupSheet = true },
                                                onManageSharedFiles = { onSelectTab(FiveScreenTab.TRANSFER) },
                                                onSendToPeer = { peer ->
                                                    if (state.stagedItems.isNotEmpty()) {
                                                        bridge.sendStagedToPeer(peer)
                                                        onSelectTab(FiveScreenTab.TRANSFER)
                                                    } else {
                                                        bridge.setPendingTargetPeer(peer)
                                                        showSendSheet = true
                                                    }
                                                },
                                            )

                                                FiveScreenTab.SETTINGS -> SettingsScreen(
                                                    state = state,
                                                    bridge = bridge,
                                                    contentPadding = subScreenPadding,
                                                    onBack = { onSelectTab(lastMainTab) },
                                                    onOpenProfile = { showProfileSheet = true },
                                                    onOpenNetwork = { onSelectTab(FiveScreenTab.NETWORK) },
                                                    onOpenPhoneClone = { showPhoneCloneSheet = true },
                                                    onOpenInfo = { showInfoDialog = true },
                                                    onPickCustomDownloadFolder = onPickCustomDownloadFolder,
                                                    onStopServiceAndExit = onStopServiceAndExit,
                                                    reduceMotion = reduceMotion,
                                                    onToggleReduceMotion = { enabled ->
                                                        SoftMotionSettings.setReduceMotion(context, enabled)
                                                    },
                                                )

                                                FiveScreenTab.NETWORK -> NetworkScreen(
                                                    state = state,
                                                    bridge = bridge,
                                                    contentPadding = subScreenPadding,
                                                    onBack = { onSelectTab(FiveScreenTab.SETTINGS) },
                                                    onOpenLanConfig = { showLanConfigSheet = true },
                                                    onOpenPairDropSettings = { showPairDropSettingsDialog = true },
                                                    onOpenQuickShareCode = { showQuickShareCodeDialog = true },
                                                )
                                            }
                                        }
                                    }
                                }
                                }
                            }
                        }

                        val stillDock = LocalSoftMotion.current.reduced
                        // While files are chosen, the bar for them has the place of the dock.
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !useNavigationRail && !isSubScreen &&
                                !(currentTab == FiveScreenTab.FILES && pageBar?.replacesDock == true),
                            enter = when {
                                stillDock -> fadeIn(tween(1))
                                else -> slideInVertically(tween(260, easing = SoftEase)) { it } + fadeIn(tween(160))
                            },
                            exit = when {
                                stillDock -> fadeOut(tween(1))
                                else -> slideOutVertically(tween(220, easing = SoftEase)) { it } + fadeOut(tween(160))
                            },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth(),
                        ) {
                            SoftBottomBar(
                                leftTabs = leftTabs,
                                rightTabs = rightTabs,
                                selectedTabId = currentTab.name,
                                onSelectTab = { id ->
                                    FiveScreenTab.entries.firstOrNull { it.name == id }?.let(onSelectTab)
                                },
                                onSendFabClick = {
                                    bridge.setPendingTargetPeer(null)
                                    showSendSheet = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    // Tablet / Wide-screen Soft Companion Side Pane
                    if (showTabletSidePane) {
                        SoftTabletCompanionPane(
                            state = state,
                            onScanQr = {
                                qrSheetInitialTab = 0
                                showQrSheet = true
                            },
                            onAddManualPeer = { showManualPeerSheet = true },
                            onSelectPeer = { peer ->
                                if (state.stagedItems.isNotEmpty()) {
                                    bridge.sendStagedToPeer(peer)
                                    onSelectTab(FiveScreenTab.TRANSFER)
                                } else {
                                    bridge.setPendingTargetPeer(peer)
                                    showSendSheet = true
                                }
                            },
                            modifier = Modifier
                                .width(windowLayout.companionPaneWidth)
                                .fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
                                .padding(end = 16.dp, top = 12.dp, bottom = 12.dp),
                        )
                    }
                }

                // The toast: a black pill that rises just above the dock, clear of titles and lists.
                val toastMessage = state.statusToast?.takeIf { it.isNotBlank() }
                var shownToast by remember { mutableStateOf("") }
                if (toastMessage != null) shownToast = toastMessage
                val overDock = !useNavigationRail && !isSubScreen && imeBottom <= navBarBottom
                AnimatedVisibility(
                    visible = toastMessage != null,
                    enter = if (LocalSoftMotion.current.reduced) {
                        fadeIn(tween(1))
                    } else {
                        slideInVertically(spring(stiffness = 380f, dampingRatio = 0.78f)) { it + it / 2 } +
                            scaleIn(tween(320, easing = SoftEase), initialScale = 0.92f) +
                            fadeIn(tween(160))
                    },
                    exit = if (LocalSoftMotion.current.reduced) {
                        fadeOut(tween(1))
                    } else {
                        slideOutVertically(tween(260, easing = SoftEase)) { it } + fadeOut(tween(180))
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(
                            bottom = when {
                                imeBottom > navBarBottom -> 18.dp
                                pageBar != null && !isSubScreen -> pageBar.top + 12.dp
                                overDock -> DockTop + 12.dp
                                else -> 18.dp
                            },
                            start = windowLayout.horizontalMargin,
                            end = windowLayout.horizontalMargin,
                        )
                        .widthIn(max = 520.dp)
                        .zIndex(20f),
                ) {
                    SoftToastBanner(
                        message = shownToast,
                        onDismiss = { bridge.clearToast() },
                    )
                }

                // Secondary Sheets
                if (showSendSheet) {
                    SendPickerSheet(
                        targetPeerName = state.pendingTargetPeer?.displayName,
                        onPickFiles = onPickFiles,
                        onPickFolder = onPickFolder,
                        onPickPhotos = onPickPhotos,
                        onPickVideos = onPickVideos,
                        onPickAudio = onPickAudio,
                        onPickDocuments = onPickDocuments,
                        onPickApps = { showAppsSheet = true },
                        onPickArchives = onPickArchives,
                        onPasteClipboard = onPasteClipboard,
                        onSendTextNote = { text ->
                            val pending = state.pendingTargetPeer
                            if (pending != null) {
                                bridge.sendTextToPeer(pending, text)
                                bridge.setPendingTargetPeer(null)
                            } else {
                                bridge.stageTextSnippet(text)
                                onSelectTab(FiveScreenTab.TRANSFER)
                            }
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

                if (showQrSheet) {
                    val primaryIp = state.localIps.firstOrNull() ?: "127.0.0.1"
                    val pkParam = if (state.publicKeyHex.isNotBlank()) "&pk=${state.publicKeyHex}" else ""
                    val fallbackQr =
                        "nexsend://pair?ip=$primaryIp&port=${state.transferPort}&id=${state.deviceId}$pkParam&name=${Uri.encode(state.alias)}&code=${state.browserShareCode}"
                    CameraQrScannerSheet(
                        localQrPayload = state.localPairingUri.ifBlank { fallbackQr },
                        localShortCode = state.browserShareCode,
                        localAlias = state.alias,
                        initialTab = qrSheetInitialTab,
                        onScannedPayload = { raw ->
                            val trimmed = raw.trim()
                            val action = NexSendAndroidBridge.classifyScannedQrPayload(trimmed)
                            bridge.connectScannedQrPayload(trimmed)
                            when (action.kind) {
                                QrPayloadActionKind.NATIVE_PAIRING,
                                QrPayloadActionKind.MANUAL_IP_PEER,
                                -> if (state.stagedItems.isNotEmpty()) {
                                    onSelectTab(FiveScreenTab.TRANSFER)
                                }
                                QrPayloadActionKind.WEB_SHARE_BROWSER -> openConnect(CONNECT_WEB_LINK)
                                QrPayloadActionKind.WIFI_HOTSPOT,
                                QrPayloadActionKind.UNSUPPORTED,
                                -> Unit
                            }
                        },
                        onManualCodeConnect = { code ->
                            bridge.addManualPeerChecked(code, null, favorite = true)
                        },
                        onCopyCode = {
                            bridge.copyTextToClipboard("Pairing Code", state.browserShareCode)
                        },
                        onDismiss = { showQrSheet = false },
                    )
                }

                if (showManualPeerSheet) {
                    AddManualPeerSheet(
                        state = state,
                        bridge = bridge,
                        onDismiss = { showManualPeerSheet = false },
                    )
                }

                if (showHotspotSheet) {
                    HotspotAndBluetoothSheet(
                        state = state,
                        bridge = bridge,
                        onDismiss = { showHotspotSheet = false },
                    )
                }

                if (showLanConfigSheet) {
                    LanConfigSheet(
                        state = state,
                        bridge = bridge,
                        onDismiss = { showLanConfigSheet = false },
                    )
                }

                if (showPairDropSettingsDialog) {
                    PairDropSettingsDialog(
                        state = state,
                        bridge = bridge,
                        onDismiss = { showPairDropSettingsDialog = false },
                    )
                }

                if (showQuickShareCodeDialog) {
                    QuickShareCodeDialog(
                        qrUrl = state.quickShareQrUrl,
                        onNewCode = { bridge.showQuickShareQr() },
                        onDismiss = { showQuickShareCodeDialog = false },
                    )
                }

                if (showGroupSheet) {
                    GroupRoomSheet(
                        state = state,
                        bridge = bridge,
                        onDismiss = { showGroupSheet = false },
                    )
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
                    TrashRestoreSheet(
                        state = state,
                        bridge = bridge,
                        onDismiss = { showTrashSheet = false },
                    )
                }

                if (showAppsSheet) {
                    AppsPickerSheet(
                        state = state,
                        bridge = bridge,
                        onStagedApp = { onSelectTab(FiveScreenTab.TRANSFER) },
                        onDismiss = { showAppsSheet = false },
                    )
                }

                if (showPhoneCloneSheet) {
                    PhoneCloneSheet(
                        state = state,
                        bridge = bridge,
                        onRequestContactsPermission = onRequestContactsPermission,
                        onBundleCreated = { onSelectTab(FiveScreenTab.TRANSFER) },
                        onDismiss = { showPhoneCloneSheet = false },
                    )
                }

                if (showProfileSheet) {
                    ProfileSheet(
                        state = state,
                        bridge = bridge,
                        onPickCustomDownloadFolder = onPickCustomDownloadFolder,
                        onDismiss = { showProfileSheet = false },
                    )
                }

                if (showSearchSheet) {
                    GlobalSearchSheet(
                        state = state,
                        bridge = bridge,
                        onStagedFromSearch = { onSelectTab(FiveScreenTab.TRANSFER) },
                        onSelectPeer = { peer ->
                            if (state.stagedItems.isNotEmpty()) {
                                bridge.sendStagedToPeer(peer)
                                onSelectTab(FiveScreenTab.TRANSFER)
                            } else {
                                bridge.setPendingTargetPeer(peer)
                                showSendSheet = true
                            }
                        },
                        onDismiss = { showSearchSheet = false },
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

                // Prioritized Security & Consent Modal Queue (1 active modal at a time)
                val incomingPrompt = state.incomingPrompts.firstOrNull()
                val sasPrompt = state.sasPrompts.firstOrNull()
                val localSendPinPrompt = state.localSendPinPrompts.firstOrNull()
                val visitorApproval = state.browserVisitorApprovals.firstOrNull()
                val uploadApproval = state.browserUploadApprovals.firstOrNull()
                val incomingText = state.incomingTextAlert

                when {
                    incomingPrompt != null -> {
                        val inlineSas = sasPrompt?.takeIf {
                            it.deviceId.equals(incomingPrompt.senderDeviceId, ignoreCase = true)
                        }
                        IncomingTransferConsentDialog(
                            prompt = incomingPrompt,
                            senderPlatform = state.nearbyPeers.firstOrNull { it.deviceId == incomingPrompt.senderDeviceId }
                                ?.platform
                                ?: state.trustedDevices.firstOrNull { it.deviceId == incomingPrompt.senderDeviceId }?.platform,
                            defaultDownloadDir = state.downloadDir,
                            storageFreeGb = state.storageFreeGb,
                            inlineSasPrompt = inlineSas,
                            onDecision = { decision, overrideTreeUri, overrideLabel, acceptedIds ->
                                bridge.respondToIncomingTransferWithOptions(
                                    transferId = incomingPrompt.transferId,
                                    decision = decision,
                                    senderDeviceId = incomingPrompt.senderDeviceId,
                                    overrideTreeUri = overrideTreeUri,
                                    overrideSaveDirLabel = overrideLabel,
                                    acceptedFileIds = acceptedIds,
                                )
                            },
                        )
                    }

                    sasPrompt != null -> {
                        SasPairingVerificationDialog(
                            prompt = sasPrompt,
                            onDecision = { confirmed, trustDevice ->
                                bridge.respondToSasVerification(
                                    deviceId = sasPrompt.deviceId,
                                    confirmed = confirmed,
                                    trustDevice = trustDevice,
                                )
                            },
                        )
                    }

                    localSendPinPrompt != null -> {
                        LocalSendPinDialog(
                            prompt = localSendPinPrompt,
                            onRespond = { pin ->
                                bridge.respondToLocalSendPin(localSendPinPrompt.transferId, pin)
                            },
                        )
                    }

                    visitorApproval != null -> {
                        BrowserVisitorApprovalDialog(
                            approval = visitorApproval,
                            onDecision = { allow, trustSession ->
                                bridge.respondToBrowserVisitorAccess(
                                    requestId = visitorApproval.requestId,
                                    allow = allow,
                                    trustSession = trustSession,
                                )
                            },
                        )
                    }

                    uploadApproval != null -> {
                        BrowserUploadApprovalDialog(
                            approval = uploadApproval,
                            onDecision = { allow ->
                                bridge.respondToBrowserUpload(
                                    requestId = uploadApproval.requestId,
                                    allow = allow,
                                )
                            },
                        )
                    }

                    incomingText != null -> {
                        IncomingTextDialog(
                            alert = incomingText,
                            onCopy = {
                                bridge.copyTextToClipboard("Message from ${incomingText.senderName}", incomingText.textContent)
                            },
                            onDismiss = { bridge.dismissIncomingText() },
                        )
                    }
                }
                }
            }
        }
    }
}

/** The part of the landscape that a page looks out on. */
private val FiveScreenTab.scenery: SceneryPage
    get() = when (this) {
        FiveScreenTab.HOME -> SceneryPage.Home
        FiveScreenTab.FILES -> SceneryPage.Files
        FiveScreenTab.TRANSFER -> SceneryPage.Transfer
        FiveScreenTab.CONNECT -> SceneryPage.Connect
        FiveScreenTab.SETTINGS -> SceneryPage.Settings
        FiveScreenTab.NETWORK -> SceneryPage.Network
    }

@Composable
private fun SoftTabletCompanionPane(
    state: AndroidUiState,
    onScanQr: () -> Unit,
    onAddManualPeer: () -> Unit,
    onSelectPeer: (PeerUiModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    SoftCard(
        modifier = modifier,
        backgroundColor = s.card,
        shape = RoundedCornerShape(28.dp),
        contentPadding = PaddingValues(18.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Connect",
                style = SoftType.sectionTitle,
                color = s.ink,
            )
            Text(
                text = "Type this code on the other device, or scan its QR code.",
                style = SoftType.meta,
                color = s.ink2,
            )
            SoftCodeBoxes(code = state.browserShareCode)
            SoftButtonRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 8.dp,
            ) {
                SoftButton(
                    label = "Scan QR",
                    onClick = onScanQr,
                    variant = SoftButtonVariant.Primary,
                )
                SoftButton(
                    label = "Code",
                    onClick = onAddManualPeer,
                    variant = SoftButtonVariant.Soft,
                )
            }

            HorizontalDivider(color = s.line)

            Text(
                text = "Nearby devices",
                style = SoftType.itemTitle,
                color = s.ink,
            )
            if (state.nearbyPeers.isEmpty()) {
                Text(
                    text = "Looking for devices. Open NexSend on the other device, on the same Wi-Fi.",
                    style = SoftType.meta,
                    color = s.ink2,
                )
            } else {
                state.nearbyPeers.take(8).forEach { peer ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(s.canvas, RoundedCornerShape(16.dp))
                            .softPressable(onClick = { onSelectPeer(peer) })
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        DevicePicture(peer.platform, peer.displayName, size = 40.dp, form = peer.formFactor)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = peer.displayName,
                                style = SoftType.itemTitle,
                                color = s.ink,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${peer.platform} · ${trustLabel(peer.trustLevel)}",
                                style = SoftType.meta,
                                color = s.ink2,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
