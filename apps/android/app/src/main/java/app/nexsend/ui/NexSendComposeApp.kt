package app.nexsend.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.design.AuroraMood
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.LocalMotionPolicy
import app.nexsend.ui.design.NexSendAuroraBackdrop
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.design.NexSendMotion
import app.nexsend.ui.design.NexSendSnackbarHost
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
    onPickCustomDownloadFolder: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("nexsend_ui_prefs", Context.MODE_PRIVATE) }
    var reduceMotion by rememberSaveable { mutableStateOf(prefs.getBoolean("reduce_motion", false)) }

    NexSendTheme(
        themeMode = state.themeMode,
        reduceMotionOverride = reduceMotion
    ) {
        val snackbarHostState = remember { SnackbarHostState() }
        val motionPolicy = LocalMotionPolicy.current
        val ext = LocalNexSendColors.current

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

        BackHandler(enabled = searchQuery.isNotBlank() || currentTab != FiveScreenTab.HOME) {
            if (searchQuery.isNotBlank()) {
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

        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            @OptIn(ExperimentalLayoutApi::class)
            val imeVisible = WindowInsets.isImeVisible

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useNavigationRail = maxWidth >= 600.dp

                Box(modifier = Modifier.fillMaxSize()) {
                    NexSendAuroraBackdrop(
                        mood = currentMood,
                        isAmoled = ext.isAmoled,
                        modifier = Modifier.fillMaxSize()
                    )

                    Row(modifier = Modifier.fillMaxSize()) {
                        if (useNavigationRail) {
                            NavigationRail(
                                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .windowInsetsPadding(
                                        WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
                                    )
                            ) {
                                Spacer(Modifier.height(12.dp))
                                NexSendBrandMark(size = 36.dp)
                                Spacer(Modifier.height(14.dp))
                                FiveScreenTab.entries.forEach { tab ->
                                    val selected = currentTab == tab
                                    val tabLabel = tab.label
                                    val iconVector = tabIconVector(tab)
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = { onSelectTab(tab) },
                                        icon = {
                                            TabIconWithBadge(
                                                tab = tab,
                                                badgeCount = transferBadgeCount,
                                                iconVector = iconVector,
                                                label = tabLabel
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
                            }
                        }

                        Scaffold(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            containerColor = Color.Transparent,
                            contentColor = MaterialTheme.colorScheme.onBackground,
                            contentWindowInsets = WindowInsets.safeDrawing,
                            snackbarHost = { NexSendSnackbarHost(hostState = snackbarHostState) },
                            bottomBar = {
                                if (!useNavigationRail && !imeVisible) {
                                    ShowcaseFloatingBottomDock(
                                        currentTab = currentTab,
                                        transferBadgeCount = transferBadgeCount,
                                        isDark = ext.isDark,
                                        isAmoled = ext.isAmoled,
                                        onSelectTab = onSelectTab
                                    )
                                }
                            }
                        ) { innerPadding ->
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            ) {
                                if (!state.nativeLibraryLoaded) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 6.dp),
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.errorContainer
                                    ) {
                                        Text(
                                            text = "Native engine (nexsend_ffi) failed to load on this device ABI. Discovery and transfers are unavailable.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    }
                                }

                                AnimatedContent(
                                    targetState = currentTab,
                                    transitionSpec = {
                                        NexSendMotion.tabContentTransform(directionSign, motionPolicy.reduceMotion)
                                    },
                                    label = "tabScreenTransition",
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                ) { targetTab ->
                                    when (targetTab) {
                                        FiveScreenTab.HOME -> HomeScreen(
                                            state = state,
                                            onOpenSearch = { showSearchSheet = true },
                                            onOpenProfile = { showProfileSheet = true },
                                            onClickSend = {
                                                bridge.setPendingTargetPeer(null)
                                                showSendSheet = true
                                            },
                                            onClickReceive = { showReceiveSheet = true },
                                            onScanNow = { bridge.scanNetwork() },
                                            onAddManualPeer = { showAddPeerSheet = true },
                                            onSelectRadarPeer = { peer ->
                                                if (state.stagedItems.isEmpty()) {
                                                    bridge.setPendingTargetPeer(peer)
                                                    showSendSheet = true
                                                } else {
                                                    bridge.sendStagedToPeer(peer)
                                                    onSelectTab(FiveScreenTab.TRANSFER)
                                                }
                                            },
                                            onWifiDirect = { showHotspotSheet = true },
                                            onBluetooth = { showHotspotSheet = true },
                                            onScanQr = { showQrScannerSheet = true },
                                            onWebLink = { onSelectTab(FiveScreenTab.CONNECT) }
                                        )

                                        FiveScreenTab.FILES -> FilesScreen(
                                            state = state,
                                            searchQuery = searchQuery,
                                            onSearchChange = onSearchQueryChange,
                                            onOpenProfile = { showProfileSheet = true },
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
                                            onOpenReceivedFile = { rec ->
                                                bridge.openFileWithSystemViewer(
                                                    rec.contentUriString.ifBlank { rec.localPath }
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
                                            }
                                        )

                                        FiveScreenTab.TRANSFER -> TransferScreen(
                                            state = state,
                                            bridge = bridge,
                                            onOpenProfile = { showProfileSheet = true },
                                            onAddFiles = onPickFiles,
                                            onAddFolder = onPickFolder,
                                            onSendToPeer = { peer -> bridge.sendStagedToPeer(peer) },
                                            onOpenHistoryItem = { item ->
                                                val firstPath = item.savedPaths.firstOrNull { it.isNotBlank() }
                                                if (!firstPath.isNullOrBlank()) {
                                                    bridge.openFileWithSystemViewer(firstPath)
                                                } else {
                                                    bridge.showToast("No saved local file path for ${item.fileName}")
                                                }
                                            }
                                        )

                                        FiveScreenTab.CONNECT -> ConnectScreen(
                                            state = state,
                                            bridge = bridge,
                                            onOpenProfile = { showProfileSheet = true },
                                            onOpenQrSheet = { showQrScannerSheet = true },
                                            onOpenLanConfig = { showAddPeerSheet = true },
                                            onOpenGroupSheet = { showGroupSheet = true },
                                            onSendToPeer = { peer ->
                                                if (state.stagedItems.isEmpty()) {
                                                    bridge.setPendingTargetPeer(peer)
                                                    showSendSheet = true
                                                } else {
                                                    bridge.sendStagedToPeer(peer)
                                                    onSelectTab(FiveScreenTab.TRANSFER)
                                                }
                                            }
                                        )

                                        FiveScreenTab.SETTINGS -> SettingsScreen(
                                            state = state,
                                            bridge = bridge,
                                            onOpenProfile = { showProfileSheet = true },
                                            onOpenPhoneClone = { showCloneSheet = true },
                                            onOpenLanConfig = { showLanSheet = true },
                                            onPickCustomDownloadFolder = onPickCustomDownloadFolder,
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
                        bridge.connectScannedQrPayload(raw)
                        showQrScannerSheet = false
                        if (state.stagedItems.isNotEmpty() &&
                            raw.trim().startsWith("nexsend://", ignoreCase = true)
                        ) {
                            onSelectTab(FiveScreenTab.TRANSFER)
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
                    bridge = bridge,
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
                    onDismiss = { showSearchSheet = false }
                )
            }

            // Security-critical incoming consent dialogs
            state.sasPrompts.firstOrNull()?.let { prompt ->
                SasPairingVerificationDialog(
                    prompt = prompt,
                    onDecision = { confirmed, trustDevice ->
                        bridge.respondToSasVerification(prompt.deviceId, confirmed, trustDevice)
                    }
                )
            }

            state.incomingPrompts.firstOrNull()?.let { prompt ->
                IncomingTransferConsentDialog(
                    prompt = prompt,
                    onDecision = { decision ->
                        bridge.respondToIncomingTransfer(prompt.transferId, decision)
                    }
                )
            }

            state.browserVisitorApprovals.firstOrNull()?.let { visitor ->
                BrowserVisitorApprovalDialog(
                    approval = visitor,
                    onDecision = { allow, trustSession ->
                        bridge.respondToBrowserVisitorAccess(visitor.requestId, allow, trustSession)
                    }
                )
            }

            state.browserUploadApprovals.firstOrNull()?.let { approval ->
                BrowserUploadApprovalDialog(
                    approval = approval,
                    onDecision = { allow ->
                        bridge.respondToBrowserUpload(approval.requestId, allow)
                    }
                )
            }

            state.incomingTextAlert?.let { alert ->
                IncomingTextDialog(
                    alert = alert,
                    onCopy = { bridge.copyTextToClipboard("NexSend Text", alert.textContent) },
                    onDismiss = { bridge.dismissIncomingText() }
                )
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
    label: String,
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
            Icon(iconVector, contentDescription = label, tint = tint)
        }
    } else {
        Icon(iconVector, contentDescription = label, tint = tint)
    }
}

/**
 * Showcase frosted floating dock with consistent 5 navigation tabs.
 */
@Composable
private fun ShowcaseFloatingBottomDock(
    currentTab: FiveScreenTab,
    transferBadgeCount: Int,
    isDark: Boolean,
    isAmoled: Boolean,
    onSelectTab: (FiveScreenTab) -> Unit
) {
    val dockContainerColor = when {
        isAmoled -> Color(0xFF0A0B0F).copy(alpha = 0.96f)
        isDark -> Color(0xFF0F1936).copy(alpha = 0.94f)
        else -> Color(0xFFFAFDFD).copy(alpha = 0.95f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        GlassPanel(
            shape = RoundedCornerShape(30.dp),
            containerColor = dockContainerColor,
            elevation = 12.dp,
            modifier = Modifier.fillMaxWidth()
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
                        label = tab.label,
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
    val activeBg = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f) else Color.Transparent
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(activeBg)
            .nexSendPressable(onClick = onClick)
            .semantics {
                role = Role.Tab
                this.selected = selected
                contentDescription = label
            }
            .padding(vertical = 7.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        TabIconWithBadge(
            tab = tab,
            badgeCount = badgeCount,
            iconVector = tabIconVector(tab),
            label = label,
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
