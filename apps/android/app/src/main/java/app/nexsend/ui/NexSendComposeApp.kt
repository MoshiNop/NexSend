package app.nexsend.ui

import android.content.Context
import android.content.IntentSender
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.QrPayloadActionKind
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.design.AuroraMood
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.LocalMotionPolicy
import app.nexsend.ui.design.LocalNexSendSnackbarHostState
import app.nexsend.ui.design.NexSendAuroraBackdrop
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.design.NexSendMotion
import app.nexsend.ui.design.NexSendSnackbarHost
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.screens.ConnectScreen
import app.nexsend.ui.screens.FilesScreen
import app.nexsend.ui.screens.HomeScreen
import app.nexsend.ui.screens.SettingsScreen
import app.nexsend.ui.screens.TransferScreen
import app.nexsend.ui.sheets.AddManualPeerSheet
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
import app.nexsend.ui.sheets.PhoneCloneSheet
import app.nexsend.ui.sheets.ProfileSheet
import app.nexsend.ui.sheets.ReceiveRadarSheet
import app.nexsend.ui.sheets.SafeVaultSheet
import app.nexsend.ui.sheets.SasPairingVerificationDialog
import app.nexsend.ui.sheets.SendPickerSheet
import app.nexsend.ui.sheets.TrashRestoreSheet
import app.nexsend.ui.theme.LocalNexSendColors
import app.nexsend.ui.theme.NexSendTheme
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
    onStopServiceAndExit: () -> Unit = { bridge.stopServiceAndExit() }
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("nexsend_ui_prefs", Context.MODE_PRIVATE) }
    var reduceMotion by rememberSaveable { mutableStateOf(prefs.getBoolean("reduce_motion", false)) }

    NexSendTheme(
        themeMode = state.themeMode,
        reduceMotionOverride = reduceMotion,
        enableHaptics = state.enableSoundAndHaptics
    ) {
        val snackbarHostState = remember { SnackbarHostState() }
        val motionPolicy = LocalMotionPolicy.current
        val ext = LocalNexSendColors.current
        val scheme = MaterialTheme.colorScheme

        LaunchedEffect(state.statusToast) {
            val toast = state.statusToast
            if (!toast.isNullOrBlank()) {
                snackbarHostState.showSnackbar(
                    message = toast,
                    duration = SnackbarDuration.Short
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
        var showAddPeerSheet by rememberSaveable { mutableStateOf(false) }
        var showGroupSheet by rememberSaveable { mutableStateOf(false) }
        var showProfileSheet by rememberSaveable { mutableStateOf(false) }
        var showSearchSheet by rememberSaveable { mutableStateOf(false) }

        val anySheetOpen = showSendSheet || showReceiveSheet || showQrScannerSheet ||
            showHotspotSheet || showVaultSheet || showTrashSheet || showAppsSheet ||
            showCloneSheet || showLanSheet || showAddPeerSheet || showGroupSheet ||
            showProfileSheet || showSearchSheet

        // Scope searchQuery BackHandler strictly to FiveScreenTab.FILES.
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
            FiveScreenTab.HOME -> AuroraMood.Home
            FiveScreenTab.FILES -> AuroraMood.Files
            FiveScreenTab.TRANSFER -> AuroraMood.Transfer
            FiveScreenTab.CONNECT -> AuroraMood.Connect
            FiveScreenTab.SETTINGS -> AuroraMood.Settings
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
                    transferIdHint = item.transferId
                )
            } else {
                bridge.showToast("No saved local file path for ${item.fileName}")
            }
        }

        // Apply RTL LayoutDirection dynamically when state.isRtl (`localeCode == "ar"`) is active.
        val effectiveLayoutDirection = if (state.isRtl || NexSendAndroidBridge.isRtlLocale(state.localeCode)) {
            LayoutDirection.Rtl
        } else {
            LayoutDirection.Ltr
        }
        CompositionLocalProvider(
            LocalNexSendSnackbarHostState provides snackbarHostState,
            LocalLayoutDirection provides effectiveLayoutDirection
        ) {
            @OptIn(ExperimentalLayoutApi::class)
            val imeVisible = WindowInsets.isImeVisible

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                // Only use NavigationRail when BOTH width >= 600.dp AND height >= 480.dp.
                val useNavigationRail = maxWidth >= 600.dp && maxHeight >= 480.dp
                val useExpandedTabletPane = maxWidth >= 840.dp && maxHeight >= 520.dp

                Box(modifier = Modifier.fillMaxSize()) {
                    NexSendAuroraBackdrop(
                        mood = currentMood,
                        isAmoled = ext.isAmoled,
                        modifier = Modifier.fillMaxSize()
                    )

                    Row(modifier = Modifier.fillMaxSize()) {
                        if (useNavigationRail) {
                            NavigationRail(
                                containerColor = if (ext.isAmoled) {
                                    Color.Black
                                } else {
                                    scheme.surfaceContainerLow.copy(alpha = 0.92f)
                                },
                                contentColor = scheme.onSurface,
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .windowInsetsPadding(
                                        WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
                                    )
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .verticalScroll(rememberScrollState()),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Spacer(Modifier.height(10.dp))
                                    NexSendBrandMark(size = 34.dp)
                                    Spacer(Modifier.height(10.dp))
                                    FiveScreenTab.entries.forEach { tab ->
                                        val selected = currentTab == tab
                                        val tabLabel = NexSendAndroidBridge.localizedNavLabel(
                                            tab.name,
                                            state.localeCode,
                                            state.localizedStrings
                                        )
                                        val iconVector = tabIconVector(tab)
                                        NavigationRailItem(
                                            selected = selected,
                                            onClick = { onSelectTab(tab) },
                                            icon = {
                                                TabIconWithBadge(
                                                    tab = tab,
                                                    badgeCount = transferBadgeCount,
                                                    iconVector = iconVector,
                                                    contentDescription = null
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = tabLabel,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        )
                                    }
                                    Spacer(Modifier.height(12.dp))
                                }
                            }
                        }

                        // Avoid double Start display-cutout insets when NavigationRail is active.
                        val scaffoldInsets = if (useNavigationRail) {
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Vertical + WindowInsetsSides.End
                            )
                        } else {
                            WindowInsets.safeDrawing
                        }

                        Scaffold(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            containerColor = Color.Transparent,
                            contentColor = scheme.onBackground,
                            contentWindowInsets = scaffoldInsets,
                            topBar = {
                                PinnedStatusScrimTopBar(
                                    title = NexSendAndroidBridge.localizedNavLabel(
                                        currentTab.name,
                                        state.localeCode,
                                        state.localizedStrings
                                    ),
                                    alias = state.alias,
                                    isAmoled = ext.isAmoled,
                                    useNavigationRail = useNavigationRail,
                                    onOpenSearch = { showSearchSheet = true },
                                    onOpenProfile = { showProfileSheet = true }
                                )
                            },
                            snackbarHost = {
                                if (!anySheetOpen) {
                                    NexSendSnackbarHost(hostState = snackbarHostState)
                                }
                            },
                            bottomBar = {
                                if (!useNavigationRail && !imeVisible) {
                                    ShowcaseFloatingBottomDock(
                                        currentTab = currentTab,
                                        localeCode = state.localeCode,
                                        localizedStrings = state.localizedStrings,
                                        transferBadgeCount = transferBadgeCount,
                                        isAmoled = ext.isAmoled,
                                        onSelectTab = onSelectTab
                                    )
                                }
                            }
                        ) { innerPadding ->
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1.35f)
                                        .fillMaxHeight(),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    if (!state.nativeLibraryLoaded) {
                                        Surface(
                                            modifier = Modifier
                                                .widthIn(max = 760.dp)
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 6.dp),
                                            shape = RoundedCornerShape(16.dp),
                                            color = scheme.errorContainer
                                        ) {
                                            Text(
                                                text = state.nativeLoadError
                                                    ?: "Native engine (nexsend_ffi) failed to load on this device ABI. Discovery and transfers are unavailable.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = scheme.onErrorContainer,
                                                modifier = Modifier.padding(12.dp)
                                            )
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .widthIn(max = if (useExpandedTabletPane) 820.dp else 760.dp)
                                            .fillMaxWidth()
                                    ) {
                                        AnimatedContent(
                                            targetState = currentTab,
                                            transitionSpec = {
                                                NexSendMotion.tabContentTransform(directionSign, motionPolicy.reduceMotion)
                                            },
                                            label = "tabScreenTransition",
                                            modifier = Modifier.fillMaxSize()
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
                                                    }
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
                                                            displayNameHint = rec.name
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
                                                    onRequestMediaStoreTrash = onRequestMediaStoreTrash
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
                                                    onOpenHistoryItem = ::handleOpenHistory
                                                )

                                                FiveScreenTab.CONNECT -> ConnectScreen(
                                                    state = state,
                                                    bridge = bridge,
                                                    onOpenQrSheet = { showQrScannerSheet = true },
                                                    onOpenLanConfig = { showAddPeerSheet = true },
                                                    onOpenGroupSheet = { showGroupSheet = true },
                                                    onManageSharedFiles = { onSelectTab(FiveScreenTab.TRANSFER) },
                                                    onSendToPeer = ::handlePeerChosen
                                                )

                                                FiveScreenTab.SETTINGS -> SettingsScreen(
                                                    state = state,
                                                    bridge = bridge,
                                                    onOpenPhoneClone = { showCloneSheet = true },
                                                    onOpenLanConfig = { showLanSheet = true },
                                                    onPickCustomDownloadFolder = onPickCustomDownloadFolder,
                                                    onStopServiceAndExit = onStopServiceAndExit,
                                                    reduceMotion = reduceMotion,
                                                    onToggleReduceMotion = { enabled ->
                                                        reduceMotion = enabled
                                                        prefs.edit().putBoolean("reduce_motion", enabled).apply()
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                // Wide Tablet / Desktop-Class Adaptive Companion Pane (`>= 840.dp`,).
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
                                            .padding(end = 16.dp, top = 10.dp, bottom = 16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Modal Bottom Sheets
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
                    }
                )
            }
            if (showReceiveSheet) {
                ReceiveRadarSheet(
                    state = state,
                    bridge = bridge,
                    onDismiss = { showReceiveSheet = false }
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
                                else FiveScreenTab.CONNECT
                            )
                        }
                    },
                    onCopyUrl = {
                        bridge.copyTextToClipboard("NexSend Pairing Link", qrPayload)
                    },
                    onDismiss = { showQrScannerSheet = false }
                )
            }
            if (showHotspotSheet) {
                HotspotAndBluetoothSheet(
                    state = state,
                    bridge = bridge,
                    onDismiss = { showHotspotSheet = false }
                )
            }
            if (showVaultSheet) {
                SafeVaultSheet(
                    state = state,
                    bridge = bridge,
                    onPickFilesForVault = onPickFilesForVault,
                    onDismiss = { showVaultSheet = false }
                )
            }
            if (showTrashSheet) {
                TrashRestoreSheet(
                    state = state,
                    bridge = bridge,
                    onDismiss = { showTrashSheet = false }
                )
            }
            if (showAppsSheet) {
                AppsPickerSheet(
                    state = state,
                    bridge = bridge,
                    onStagedApp = { onSelectTab(FiveScreenTab.TRANSFER) },
                    onDismiss = { showAppsSheet = false }
                )
            }
            if (showCloneSheet) {
                PhoneCloneSheet(
                    state = state,
                    bridge = bridge,
                    onRequestContactsPermission = onRequestContactsPermission,
                    onBundleCreated = { onSelectTab(FiveScreenTab.TRANSFER) },
                    onDismiss = { showCloneSheet = false }
                )
            }
            if (showLanSheet) {
                LanConfigSheet(
                    state = state,
                    bridge = bridge,
                    onDismiss = { showLanSheet = false }
                )
            }
            if (showAddPeerSheet) {
                AddManualPeerSheet(
                    state = state,
                    bridge = bridge,
                    onDismiss = { showAddPeerSheet = false }
                )
            }
            if (showGroupSheet) {
                GroupRoomSheet(
                    state = state,
                    bridge = bridge,
                    onDismiss = { showGroupSheet = false }
                )
            }
            if (showProfileSheet) {
                ProfileSheet(
                    state = state,
                    bridge = bridge,
                    onPickCustomDownloadFolder = onPickCustomDownloadFolder,
                    onDismiss = { showProfileSheet = false }
                )
            }
            if (showSearchSheet) {
                GlobalSearchSheet(
                    state = state,
                    bridge = bridge,
                    onStagedFromSearch = { onSelectTab(FiveScreenTab.TRANSFER) },
                    onSelectPeer = ::handlePeerChosen,
                    onDismiss = { showSearchSheet = false }
                )
            }

            // Single Prioritized Modal Queue — renders at most ONE modal dialog at a time.
            val topIncoming = state.incomingPrompts.firstOrNull()
            val topSas = state.sasPrompts.firstOrNull()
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
                                acceptedRelativePaths = acceptedPaths
                            )
                            if (decision != "Decline") {
                                onSelectTab(FiveScreenTab.TRANSFER)
                            }
                        }
                    )
                }

                topSas != null -> {
                    SasPairingVerificationDialog(
                        prompt = topSas,
                        onDecision = { confirmed, trustDevice ->
                            bridge.respondToSasVerification(topSas.deviceId, confirmed, trustDevice)
                        }
                    )
                }

                topVisitor != null -> {
                    BrowserVisitorApprovalDialog(
                        approval = topVisitor,
                        onDecision = { allow, trustSession ->
                            bridge.respondToBrowserVisitorAccess(topVisitor.requestId, allow, trustSession)
                        }
                    )
                }

                topUpload != null -> {
                    BrowserUploadApprovalDialog(
                        approval = topUpload,
                        onDecision = { allow ->
                            bridge.respondToBrowserUpload(topUpload.requestId, allow)
                        }
                    )
                }

                topText != null -> {
                    IncomingTextDialog(
                        alert = topText,
                        onCopy = { bridge.copyTextToClipboard("NexSend Text", topText.textContent) },
                        onDismiss = { bridge.dismissIncomingText() }
                    )
                }
            }
        }
    }
}

/**
 * Pinned top app bar with opaque/translucent status-bar scrim so scrolling cards
 * never collide with system clock, notification, or battery icons.
 */
@Composable
private fun PinnedStatusScrimTopBar(
    title: String,
    alias: String,
    isAmoled: Boolean,
    useNavigationRail: Boolean,
    onOpenSearch: () -> Unit,
    onOpenProfile: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val topBarContainer = if (isAmoled) {
        Color.Black.copy(alpha = 0.96f)
    } else {
        scheme.surface.copy(alpha = 0.92f)
    }
    val insetSides = if (useNavigationRail) {
        WindowInsetsSides.Top + WindowInsetsSides.End
    } else {
        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
    }

    Surface(
        color = topBarContainer,
        contentColor = scheme.onSurface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(insetSides))
        ) {
            HeaderAvatarBar(
                title = title,
                alias = alias,
                onOpenSearch = onOpenSearch,
                onOpenProfile = onOpenProfile,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            HorizontalDivider(
                thickness = 0.75.dp,
                color = scheme.outlineVariant.copy(alpha = 0.55f)
            )
        }
    }
}

/**
 * Companion pane rendered on expanded tablets/Chromebooks (`maxWidth >= 840.dp`,).
 */
@Composable
private fun TabletCompanionSidePane(
    state: AndroidUiState,
    onScanQr: () -> Unit,
    onAddManualPeer: () -> Unit,
    onSelectPeer: (PeerUiModel) -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme

    GlassPanel(
        shape = RoundedCornerShape(24.dp),
        containerColor = if (ext.isAmoled) scheme.surfaceContainerLow else scheme.surfaceContainer,
        elevation = 4.dp,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Quick Connect",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "${state.alias} • ${state.localIps.firstOrNull() ?: "Offline"}:${state.transferPort}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = scheme.onSurfaceVariant
            )
            SegmentedCodeStrip(code = state.browserShareCode)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onScanQr,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Scan QR", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(
                    onClick = onAddManualPeer,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Enter Code", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            HorizontalDivider(color = scheme.outlineVariant)

            Text(
                text = "Nearby Devices (${state.nearbyPeers.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            if (state.nearbyPeers.isEmpty()) {
                Text(
                    text = "Listening for NexSend peers on this Wi-Fi...",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            } else {
                state.nearbyPeers.take(8).forEach { peer ->
                    WashCard(
                        containerColor = scheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .nexSendPressable(onClick = { onSelectPeer(peer) })
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(ext.successFg)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = peer.displayName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${peer.platform} • ${peer.ipPort}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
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
    FiveScreenTab.HOME -> Icons.Rounded.Home
    FiveScreenTab.FILES -> NexSendIcons.Folder
    FiveScreenTab.TRANSFER -> NexSendIcons.SwapArrows
    FiveScreenTab.CONNECT -> NexSendIcons.Devices
    FiveScreenTab.SETTINGS -> Icons.Rounded.Settings
}

@Composable
private fun TabIconWithBadge(
    tab: FiveScreenTab,
    badgeCount: Int,
    iconVector: ImageVector,
    contentDescription: String?,
    tint: Color = Color.Unspecified
) {
    if (tab == FiveScreenTab.TRANSFER && badgeCount > 0) {
        BadgedBox(
            badge = {
                Badge {
                    Text(text = if (badgeCount > 99) "99+" else badgeCount.toString())
                }
            }
        ) {
            Icon(iconVector, contentDescription = contentDescription, tint = tint)
        }
    } else {
        Icon(iconVector, contentDescription = contentDescription, tint = tint)
    }
}

/**
 * Material 3 floating bottom navigation dock derived strictly from `MaterialTheme.colorScheme`.
 */
@Composable
private fun ShowcaseFloatingBottomDock(
    currentTab: FiveScreenTab,
    localeCode: String,
    localizedStrings: Map<String, String>,
    transferBadgeCount: Int,
    isAmoled: Boolean,
    onSelectTab: (FiveScreenTab) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val dockContainerColor = if (isAmoled) {
        scheme.surfaceContainerLow
    } else {
        scheme.surfaceContainerHigh.copy(alpha = 0.95f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        GlassPanel(
            shape = RoundedCornerShape(30.dp),
            containerColor = dockContainerColor,
            elevation = 8.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                FiveScreenTab.entries.forEach { tab ->
                    DockNavButton(
                        tab = tab,
                        selected = currentTab == tab,
                        badgeCount = transferBadgeCount,
                        label = NexSendAndroidBridge.localizedNavLabel(
                            tab.name,
                            localeCode,
                            localizedStrings
                        ),
                        onClick = { onSelectTab(tab) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun DockNavButton(
    tab: FiveScreenTab,
    selected: Boolean,
    badgeCount: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val activeBg = if (selected) scheme.secondaryContainer else Color.Transparent
    val tint = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    val a11yDescription = if (tab == FiveScreenTab.TRANSFER && badgeCount > 0) {
        "$label, $badgeCount queued or pending item(s)"
    } else {
        label
    }

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(activeBg)
            .nexSendPressable(onClick = onClick, role = Role.Tab)
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = selected
                contentDescription = a11yDescription
            }
            .padding(vertical = 7.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        TabIconWithBadge(
            tab = tab,
            badgeCount = badgeCount,
            iconVector = tabIconVector(tab),
            contentDescription = null,
            tint = tint
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
