package app.nexsend.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.screens.ConnectScreen
import app.nexsend.ui.screens.FilesScreen
import app.nexsend.ui.screens.HomeScreen
import app.nexsend.ui.screens.SettingsScreen
import app.nexsend.ui.screens.TransferScreen
import app.nexsend.ui.sheets.AppsPickerSheet
import app.nexsend.ui.sheets.BrowserUploadApprovalDialog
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
import app.nexsend.ui.sheets.SendPickerSheet
import app.nexsend.ui.sheets.StorageAnalyzerSheet
import app.nexsend.ui.sheets.TrashRestoreSheet
import app.nexsend.ui.sheets.ZipUtilitySheet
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
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPickAudio: () -> Unit,
    onPickDocuments: () -> Unit,
    onPickArchives: () -> Unit,
    onPickFilesForVault: () -> Unit,
    onPasteClipboard: () -> Unit,
    onPickCustomDownloadFolder: () -> Unit
) {
    NexSendTheme(themeMode = state.themeMode) {
        val snackbarHostState = remember { SnackbarHostState() }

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
        var showZipSheet by rememberSaveable { mutableStateOf(false) }
        var showStorageSheet by rememberSaveable { mutableStateOf(false) }
        var showLanSheet by rememberSaveable { mutableStateOf(false) }
        var showGroupSheet by rememberSaveable { mutableStateOf(false) }
        var showProfileSheet by rememberSaveable { mutableStateOf(false) }
        var showSearchSheet by rememberSaveable { mutableStateOf(false) }

        val transferBadgeCount =
            state.stagedItems.size + state.incomingPrompts.size + state.browserUploadApprovals.size

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ) {
                    FiveScreenTab.entries.forEach { tab ->
                        val selected = currentTab == tab
                        val iconVector = when (tab) {
                            FiveScreenTab.HOME -> Icons.Rounded.Home
                            FiveScreenTab.FILES -> NexSendIcons.Folder
                            FiveScreenTab.TRANSFER -> NexSendIcons.SwapArrows
                            FiveScreenTab.CONNECT -> NexSendIcons.Devices
                            FiveScreenTab.SETTINGS -> Icons.Rounded.Settings
                        }
                        NavigationBarItem(
                            selected = selected,
                            onClick = { onSelectTab(tab) },
                            icon = {
                                if (tab == FiveScreenTab.TRANSFER && transferBadgeCount > 0) {
                                    BadgedBox(
                                        badge = {
                                            Badge {
                                                Text(
                                                    text = if (transferBadgeCount > 99) "99+" else transferBadgeCount.toString()
                                                )
                                            }
                                        }
                                    ) {
                                        Icon(iconVector, contentDescription = tab.label)
                                    }
                                } else {
                                    Icon(iconVector, contentDescription = tab.label)
                                }
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            ) {
                when (currentTab) {
                    FiveScreenTab.HOME -> HomeScreen(
                        state = state,
                        onOpenSearch = { showSearchSheet = true },
                        onOpenProfile = { showProfileSheet = true },
                        onClickSend = { showSendSheet = true },
                        onClickReceive = { showReceiveSheet = true },
                        onScanNow = { bridge.scanNetwork() },
                        onAddManualPeer = { showLanSheet = true },
                        onSelectRadarPeer = { peer ->
                            bridge.sendStagedToPeer(peer)
                            onSelectTab(FiveScreenTab.TRANSFER)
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
                        onOpenStorageAnalyzer = { showStorageSheet = true },
                        onStageRecentFile = { rec ->
                            bridge.stageRecentItem(rec)
                            onSelectTab(FiveScreenTab.TRANSFER)
                        },
                        onOpenReceivedFile = { rec ->
                            bridge.openFileWithSystemViewer(
                                rec.contentUriString.ifBlank { rec.localPath }
                            )
                        }
                    )

                    FiveScreenTab.TRANSFER -> TransferScreen(
                        state = state,
                        bridge = bridge,
                        onOpenProfile = { showProfileSheet = true },
                        onAddFiles = onPickFiles,
                        onSendToPeer = { peer -> bridge.sendStagedToPeer(peer) },
                        onOpenHistoryItem = { item ->
                            val firstPath = item.savedPaths.firstOrNull()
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
                        onOpenLanConfig = { showLanSheet = true },
                        onOpenGroupSheet = { showGroupSheet = true },
                        onSendToPeer = { peer ->
                            bridge.sendStagedToPeer(peer)
                            onSelectTab(FiveScreenTab.TRANSFER)
                        }
                    )

                    FiveScreenTab.SETTINGS -> SettingsScreen(
                        state = state,
                        bridge = bridge,
                        onOpenProfile = { showProfileSheet = true },
                        onOpenZipTool = { showZipSheet = true },
                        onOpenPhoneClone = { showCloneSheet = true },
                        onOpenStorageAnalyzer = { showStorageSheet = true },
                        onOpenLanConfig = { showLanSheet = true },
                        onPickCustomDownloadFolder = onPickCustomDownloadFolder
                    )
                }
            }
        }

        // Modal Bottom Sheets
        if (showSendSheet) {
            SendPickerSheet(
                onPickFiles = onPickFiles,
                onPickPhotos = onPickPhotos,
                onPickVideos = onPickVideos,
                onPasteClipboard = onPasteClipboard,
                onSendTextNote = { text ->
                    bridge.stageTextSnippet(text)
                    onSelectTab(FiveScreenTab.TRANSFER)
                },
                onDismiss = { showSendSheet = false }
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
            val qrPayload = "nexsend://$primaryIp:${state.transferPort}?id=${state.deviceId}"
            CameraQrScannerSheet(
                localQrPayload = qrPayload,
                localShortCode = state.browserShareCode,
                onQrDetected = { raw ->
                    bridge.connectScannedQrPayload(raw)
                    showQrScannerSheet = false
                },
                onCopyUrl = {
                    bridge.copyTextToClipboard("NexSend QR Payload", qrPayload)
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
        if (showZipSheet) {
            ZipUtilitySheet(
                state = state,
                bridge = bridge,
                onDismiss = { showZipSheet = false }
            )
        }
        if (showStorageSheet) {
            StorageAnalyzerSheet(
                state = state,
                bridge = bridge,
                onPickCustomDownloadFolder = onPickCustomDownloadFolder,
                onDismiss = { showStorageSheet = false }
            )
        }
        if (showLanSheet) {
            LanConfigSheet(
                state = state,
                bridge = bridge,
                onDismiss = { showLanSheet = false }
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
        state.incomingPrompts.firstOrNull()?.let { prompt ->
            IncomingTransferConsentDialog(
                prompt = prompt,
                onDecision = { decision ->
                    bridge.respondToIncomingTransfer(prompt.transferId, decision)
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
