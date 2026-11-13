package app.nexsend.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.StagedFileUiModel
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin

enum class FiveScreenTab(val label: String) {
    HOME("Home"),
    FILES("Files"),
    TRANSFER("Transfer"),
    CONNECT("Connect"),
    SETTINGS("Settings")
}

data class WarmTonalPalette(
    val bgSurface: Color,
    val cardSand: Color,
    val cardSandElevated: Color,
    val cardSoftBlue: Color,
    val slateBlue: Color,
    val tileBlue: Color,
    val terracotta: Color,
    val ochre: Color,
    val softGold: Color,
    val sageGreen: Color,
    val warmTaupe: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val navBarBg: Color,
    val navIndicator: Color,
    val isDark: Boolean
)

@Composable
fun rememberWarmTonalPalette(themeMode: String): WarmTonalPalette {
    val sysDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        "Dark", "Amoled" -> true
        "Light" -> false
        else -> sysDark
    }
    val isAmoled = themeMode == "Amoled"
    return if (useDark) {
        WarmTonalPalette(
            bgSurface = if (isAmoled) Color(0xFF000000) else Color(0xFF171513),
            cardSand = if (isAmoled) Color(0xFF141210) else Color(0xFF25211D),
            cardSandElevated = Color(0xFF312C27),
            cardSoftBlue = Color(0xFF1D2938),
            slateBlue = Color(0xFF6B93C6),
            tileBlue = Color(0xFF53759C),
            terracotta = Color(0xFFC86D55),
            ochre = Color(0xFFCC9258),
            softGold = Color(0xFFB89A67),
            sageGreen = Color(0xFF6E8D71),
            warmTaupe = Color(0xFF4A433C),
            textPrimary = Color(0xFFF5F0E9),
            textSecondary = Color(0xFFB7AEA4),
            navBarBg = if (isAmoled) Color(0xFF0B0A09) else Color(0xFF1F1C18),
            navIndicator = Color(0xFF433B32),
            isDark = true
        )
    } else {
        WarmTonalPalette(
            bgSurface = Color(0xFFFBF8F3),
            cardSand = Color(0xFFEAE3D9),
            cardSandElevated = Color(0xFFDFD6CA),
            cardSoftBlue = Color(0xFFDCE7F3),
            slateBlue = Color(0xFF486D9A),
            tileBlue = Color(0xFF8AA8C7),
            terracotta = Color(0xFFC86D55),
            ochre = Color(0xFFDDA36A),
            softGold = Color(0xFFE2C391),
            sageGreen = Color(0xFF93AE95),
            warmTaupe = Color(0xFFCEC4B8),
            textPrimary = Color(0xFF1F1C18),
            textSecondary = Color(0xFF625A52),
            navBarBg = Color(0xFFF4EFE7),
            navIndicator = Color(0xFFD7CBB8),
            isDark = false
        )
    }
}

@Composable
fun NexSendComposeRoot(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onPickFiles: () -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPickAudio: () -> Unit,
    onPickDocuments: () -> Unit,
    onPickArchives: () -> Unit,
    onPickFilesForVault: () -> Unit,
    onPasteClipboard: () -> Unit
) {
    val palette = rememberWarmTonalPalette(state.themeMode)
    var currentTab by remember { mutableStateOf(FiveScreenTab.HOME) }
    var searchQuery by remember { mutableStateOf("") }

    // Modal Dialog states
    var showSendPickerDialog by remember { mutableStateOf(false) }
    var showReceiveRadarDialog by remember { mutableStateOf(false) }
    var showWifiDirectDialog by remember { mutableStateOf(false) }
    var showBluetoothDialog by remember { mutableStateOf(false) }
    var showQrScannerDialog by remember { mutableStateOf(false) }
    var showSafeVaultDialog by remember { mutableStateOf(false) }
    var showTrashDialog by remember { mutableStateOf(false) }
    var showAppsPickerDialog by remember { mutableStateOf(false) }
    var showPhoneCloneDialog by remember { mutableStateOf(false) }
    var showZipUtilityDialog by remember { mutableStateOf(false) }
    var showStorageAnalyzerDialog by remember { mutableStateOf(false) }
    var showLanShareDialog by remember { mutableStateOf(false) }
    var showGroupShareDialog by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }
    var showSearchDialog by remember { mutableStateOf(false) }
    var vaultPinState by remember { mutableStateOf("1234") }

    val colorScheme = if (palette.isDark) {
        darkColorScheme(
            primary = palette.slateBlue,
            secondary = palette.terracotta,
            background = palette.bgSurface,
            surface = palette.cardSand,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary
        )
    } else {
        lightColorScheme(
            primary = palette.slateBlue,
            secondary = palette.terracotta,
            background = palette.bgSurface,
            surface = palette.cardSand,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary
        )
    }

    MaterialTheme(colorScheme = colorScheme) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.bgSurface),
            containerColor = palette.bgSurface,
            bottomBar = {
                NavigationBar(
                    containerColor = palette.navBarBg,
                    tonalElevation = 0.dp
                ) {
                    FiveScreenTab.entries.forEach { tab ->
                        val selected = currentTab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { currentTab = tab },
                            icon = {
                                BottomNavVectorIcon(
                                    tab = tab,
                                    tint = if (selected) palette.textPrimary else palette.textSecondary
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) palette.textPrimary else palette.textSecondary
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = palette.navIndicator
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.bgSurface)
                    .padding(innerPadding)
            ) {
                AnimatedContent(targetState = currentTab, label = "five_screen_router") { tab ->
                    when (tab) {
                        FiveScreenTab.HOME -> StartHomeScreen(
                            state = state,
                            palette = palette,
                            onOpenSearch = { showSearchDialog = true },
                            onOpenProfile = { showProfileDialog = true },
                            onClickSend = { showSendPickerDialog = true },
                            onClickReceive = { showReceiveRadarDialog = true },
                            onScanNow = { bridge.scanNetwork() },
                            onAddManualPeer = { showLanShareDialog = true },
                            onSelectRadarPeer = { peer ->
                                bridge.sendStagedToPeer(peer)
                                currentTab = FiveScreenTab.TRANSFER
                            },
                            onWifiDirect = { showWifiDirectDialog = true },
                            onBluetooth = { showBluetoothDialog = true },
                            onScanQr = { showQrScannerDialog = true },
                            onWebLink = {
                                bridge.copyTextToClipboard("NexSend Web Link", state.browserShareUrl)
                                currentTab = FiveScreenTab.CONNECT
                            }
                        )

                        FiveScreenTab.FILES -> BrowseExploreScreen(
                            state = state,
                            palette = palette,
                            searchQuery = searchQuery,
                            onSearchChange = { searchQuery = it },
                            onPickPhotos = { onPickPhotos(); currentTab = FiveScreenTab.TRANSFER },
                            onPickVideos = { onPickVideos(); currentTab = FiveScreenTab.TRANSFER },
                            onPickAudio = { onPickAudio(); currentTab = FiveScreenTab.TRANSFER },
                            onPickDocuments = { onPickDocuments(); currentTab = FiveScreenTab.TRANSFER },
                            onOpenApps = { showAppsPickerDialog = true },
                            onPickArchives = { onPickArchives(); currentTab = FiveScreenTab.TRANSFER },
                            onOpenSafeVault = { showSafeVaultDialog = true },
                            onOpenTrash = { showTrashDialog = true },
                            onOpenStorageAnalyzer = { showStorageAnalyzerDialog = true },
                            onPickAnyFiles = onPickFiles,
                            onStageRecentFile = { recent ->
                                bridge.stageRecentItem(recent)
                                currentTab = FiveScreenTab.TRANSFER
                            }
                        )

                        FiveScreenTab.TRANSFER -> TransferStatusScreen(
                            state = state,
                            palette = palette,
                            onPauseAllToggle = { bridge.togglePauseAllTransfers() },
                            onSelectPeerToSend = { peer -> bridge.sendStagedToPeer(peer) },
                            onScanNetwork = { bridge.scanNetwork() },
                            onShareViaSystem = { bridge.shareViaSystemOrCloud("NexSend Direct Share") },
                            onOpenManualPeer = { showLanShareDialog = true },
                            onToggleSpeedBoost = { enabled ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_transfer_options")
                                    put("speed_boost_enabled", enabled)
                                    put("auto_close_when_done", state.autoCloseWhenDone)
                                }
                                bridge.dispatchCommand(cmd.toString(), if (enabled) "Speed boost enabled" else "Speed boost disabled")
                            },
                            onToggleAutoClose = { enabled ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_transfer_options")
                                    put("speed_boost_enabled", state.speedBoostEnabled)
                                    put("auto_close_when_done", enabled)
                                }
                                bridge.dispatchCommand(cmd.toString(), if (enabled) "Auto-close when done enabled" else "Auto-close disabled")
                            },
                            onPauseSingleFile = { fileId -> bridge.togglePauseSingleFile(fileId) },
                            onLockFileToVault = { item -> bridge.lockStagedFileIntoSafeVault(item, vaultPinState) },
                            onRemoveFile = { item -> bridge.removeOrTrashQueueItem(item) },
                            onAddMoreFiles = { showSendPickerDialog = true }
                        )

                        FiveScreenTab.CONNECT -> CrossPlatformConnectScreen(
                            state = state,
                            palette = palette,
                            onScanPeers = { bridge.scanNetwork() },
                            onOpenLanSettings = { showLanShareDialog = true },
                            onCopyWebUrl = { bridge.copyTextToClipboard("NexSend URL", state.browserShareUrl) },
                            onOpenWebUrlInBrowser = { bridge.openUrlInBrowser(state.browserShareUrl) },
                            onOpenGroupShare = { showGroupShareDialog = true },
                            onUpdateLargeLinkOptions = { expiry, passEnabled, pass ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_large_file_link_options")
                                    put("expiry", expiry)
                                    put("password_enabled", passEnabled)
                                    put("password", pass)
                                }
                                bridge.dispatchCommand(cmd.toString(), "Updated Large File Link ($expiry)")
                            },
                            onShareLargeLink = { bridge.shareViaSystemOrCloud("NexSend Large File Link") },
                            onCloudBridge = { provider -> bridge.shareViaSystemOrCloud(provider) }
                        )

                        FiveScreenTab.SETTINGS -> UtilitiesSettingsScreen(
                            state = state,
                            palette = palette,
                            onOpenPhoneClone = { showPhoneCloneDialog = true },
                            onOpenZipUtility = { showZipUtilityDialog = true },
                            onOpenStorageAnalyzer = { showStorageAnalyzerDialog = true },
                            onOpenLanShare = { showLanShareDialog = true },
                            onToggleEncryptBeforeSend = { enabled ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_security_options")
                                    put("encrypt_files_before_send", enabled)
                                    put("secure_share_aes256", state.secureShareAes256)
                                }
                                bridge.dispatchCommand(cmd.toString(), if (enabled) "Pre-send encryption enabled" else "Pre-send encryption disabled")
                            },
                            onOpenSecureShare = { showSafeVaultDialog = true },
                            onClearHistory = {
                                bridge.dispatchCommand("""{"command":"clear_history"}""", "Cleared transfer history")
                            }
                        )
                    }
                }

                // Floating Toast Banner
                state.statusToast?.let { msg ->
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .clickable { bridge.clearToast() },
                        shape = RoundedCornerShape(999.dp),
                        color = palette.slateBlue,
                        shadowElevation = 6.dp
                    ) {
                        Text(
                            text = msg,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }

        // =========================================================================
        // MODALS & WORKING FEATURE DIALOGS
        // =========================================================================

        if (showSendPickerDialog) {
            var noteText by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showSendPickerDialog = false },
                title = { Text("Send Files & Media", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Every selected item is added to your Transfer Queue AND immediately hosted on your local Web Share link (${state.browserShareUrl}):",
                            fontSize = 12.sp,
                            color = palette.textSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { showSendPickerDialog = false; onPickFiles(); currentTab = FiveScreenTab.TRANSFER },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = palette.slateBlue)
                            ) { Text("Any Files") }
                            Button(
                                onClick = { showSendPickerDialog = false; onPickPhotos(); currentTab = FiveScreenTab.TRANSFER },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = palette.terracotta)
                            ) { Text("Photos") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            FilledTonalButton(
                                onClick = { showSendPickerDialog = false; onPickVideos(); currentTab = FiveScreenTab.TRANSFER },
                                modifier = Modifier.weight(1f)
                            ) { Text("Videos") }
                            FilledTonalButton(
                                onClick = { showSendPickerDialog = false; onPickAudio(); currentTab = FiveScreenTab.TRANSFER },
                                modifier = Modifier.weight(1f)
                            ) { Text("Audio") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            FilledTonalButton(
                                onClick = { showSendPickerDialog = false; onPickDocuments(); currentTab = FiveScreenTab.TRANSFER },
                                modifier = Modifier.weight(1f)
                            ) { Text("Documents") }
                            FilledTonalButton(
                                onClick = { showSendPickerDialog = false; showAppsPickerDialog = true },
                                modifier = Modifier.weight(1f)
                            ) { Text("Apps (APK)") }
                        }
                        FilledTonalButton(
                            onClick = { showSendPickerDialog = false; onPasteClipboard(); currentTab = FiveScreenTab.TRANSFER },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Paste Clipboard Text") }
                        OutlinedTextField(
                            value = noteText,
                            onValueChange = { noteText = it },
                            label = { Text("Or type instant note / link") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    if (noteText.isNotBlank()) {
                        Button(onClick = {
                            bridge.stageTextSnippet(noteText)
                            showSendPickerDialog = false
                            currentTab = FiveScreenTab.TRANSFER
                        }) { Text("Stage Note") }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showSendPickerDialog = false }) { Text("Close") }
                }
            )
        }

        if (showReceiveRadarDialog) {
            AlertDialog(
                onDismissRequest = { showReceiveRadarDialog = false },
                title = { Text("Receive Mode Active", fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White,
                            modifier = Modifier.size(152.dp)
                        ) {
                            Box(modifier = Modifier.padding(10.dp)) {
                                RealQrCodeCanvas(payload = state.browserShareUrl)
                            }
                        }
                        Text(
                            text = "${state.alias} • ${state.localIps.firstOrNull() ?: "127.0.0.1"}:${state.transferPort}",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "Any PC or phone on Wi-Fi can also send files to this device by opening:\n${state.browserShareUrl}",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                            textAlign = TextAlign.Center
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = {
                                bridge.copyTextToClipboard("NexSend URL", state.browserShareUrl)
                            }) { Text("Copy URL") }
                            FilledTonalButton(onClick = {
                                bridge.openUrlInBrowser(state.browserShareUrl)
                            }) { Text("Open Portal") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("Off", "Favorites", "On").forEach { mode ->
                                val active = state.quickSaveMode == mode
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (active) palette.slateBlue else palette.cardSandElevated,
                                    modifier = Modifier.clickable {
                                        bridge.dispatchCommand(
                                            """{"command":"set_quick_save_mode","mode":"$mode"}""",
                                            "Quick Save: $mode"
                                        )
                                    }
                                ) {
                                    Text(
                                        text = "Quick Save: $mode",
                                        color = if (active) Color.White else palette.textPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                        if (state.receivedFiles.isNotEmpty()) {
                            HorizontalDivider()
                            Text(
                                "Received in Downloads/NexSend (${state.receivedFiles.size}):",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            )
                            state.receivedFiles.take(4).forEach { rx ->
                                Text(
                                    "✓ ${rx.name} (${NexSendAndroidBridge.formatShortSize(rx.sizeBytes)})",
                                    fontSize = 12.sp,
                                    color = palette.slateBlue
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = { bridge.scanNetwork() }) { Text("Scan LAN") }
                },
                dismissButton = {
                    TextButton(onClick = { showReceiveRadarDialog = false }) { Text("Done") }
                }
            )
        }

        if (showWifiDirectDialog) {
            AlertDialog(
                onDismissRequest = { showWifiDirectDialog = false },
                title = { Text("Wi-Fi Direct & Hotspot", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (state.hotspotActive)
                                "Hotspot Active:\nSSID: ${state.hotspotSsid}\nPassword: ${state.hotspotPass}\nPortal: ${state.browserShareUrl}"
                            else
                                "Use Wi-Fi Direct or a Local Hotspot for high-speed offline transfers without a router.",
                            fontSize = 13.sp
                        )
                        FilledTonalButton(
                            onClick = {
                                val cmd = if (state.hotspotActive) """{"command":"stop_guided_hotspot"}"""
                                else """{"command":"start_guided_hotspot"}"""
                                bridge.dispatchCommand(cmd, if (state.hotspotActive) "Stopped Hotspot" else "Started Guided Hotspot")
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (state.hotspotActive) "Stop Guided Hotspot" else "Start Guided Hotspot Session")
                        }
                        OutlinedButton(
                            onClick = {
                                showWifiDirectDialog = false
                                bridge.openAndroidWifiSettings()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Open Android Wi-Fi Direct Settings")
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        bridge.scanNetwork()
                        showWifiDirectDialog = false
                    }) { Text("Scan Wi-Fi Peers") }
                },
                dismissButton = {
                    TextButton(onClick = { showWifiDirectDialog = false }) { Text("Close") }
                }
            )
        }

        if (showBluetoothDialog) {
            AlertDialog(
                onDismissRequest = { showBluetoothDialog = false },
                title = { Text("Bluetooth & System Share", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Send your staged files or Web Share link over Bluetooth / Quick Share, or pair a new Bluetooth device:",
                            fontSize = 13.sp,
                            color = palette.textSecondary
                        )
                        Button(
                            onClick = {
                                showBluetoothDialog = false
                                bridge.shareViaSystemOrCloud("Bluetooth / Quick Share")
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.slateBlue)
                        ) {
                            Text("Share via Bluetooth / Quick Share")
                        }
                        OutlinedButton(
                            onClick = {
                                showBluetoothDialog = false
                                bridge.openAndroidBluetoothSettings()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Open Android Bluetooth Settings")
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showBluetoothDialog = false }) { Text("Close") }
                }
            )
        }

        if (showQrScannerDialog) {
            var manualCode by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showQrScannerDialog = false },
                title = { Text("QR Code & Direct Connect", fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White,
                            modifier = Modifier.size(164.dp)
                        ) {
                            Box(modifier = Modifier.padding(10.dp)) {
                                RealQrCodeCanvas(payload = state.browserShareUrl)
                            }
                        }
                        Text(
                            text = state.browserShareUrl,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "Scan this QR code with any phone camera to open the Web Share portal, or enter a peer's IP below:",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                            textAlign = TextAlign.Center
                        )
                        OutlinedTextField(
                            value = manualCode,
                            onValueChange = { manualCode = it },
                            label = { Text("Peer IP (e.g. 192.168.1.105) or Room Code") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        if (manualCode.contains(".")) {
                            val cmd = JSONObject().apply {
                                put("command", "add_manual_peer")
                                put("ip_address", manualCode.substringBefore(":"))
                                put("port", manualCode.substringAfter(":", "53319").toIntOrNull() ?: 53319)
                                put("alias", "Peer ($manualCode)")
                                put("is_favorite", true)
                            }
                            bridge.dispatchCommand(cmd.toString(), "Added peer $manualCode")
                            currentTab = FiveScreenTab.TRANSFER
                        } else if (manualCode.isNotBlank()) {
                            bridge.dispatchCommand(
                                """{"command":"create_or_join_room","room_code":"${manualCode.trim()}"}""",
                                "Joined Room ${manualCode.trim()}"
                            )
                        } else {
                            bridge.copyTextToClipboard("NexSend URL", state.browserShareUrl)
                        }
                        showQrScannerDialog = false
                    }) { Text(if (manualCode.isBlank()) "Copy Link" else "Connect") }
                },
                dismissButton = {
                    TextButton(onClick = { showQrScannerDialog = false }) { Text("Close") }
                }
            )
        }

        if (showSafeVaultDialog) {
            var unlocked by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { showSafeVaultDialog = false },
                title = { Text("Safe Vault (AES-256-GCM)", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = vaultPinState,
                            onValueChange = { vaultPinState = it },
                            label = { Text("Safe Vault Encryption PIN / Passphrase") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (!unlocked) {
                            Text(
                                "Files locked in Safe Vault are encrypted on disk using AES-256-GCM derived from your PIN.",
                                fontSize = 12.sp,
                                color = palette.textSecondary
                            )
                        } else {
                            Button(
                                onClick = { onPickFilesForVault() },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = palette.slateBlue)
                            ) {
                                Text("+ Pick File from Device to Encrypt")
                            }
                            if (state.stagedItems.isNotEmpty()) {
                                FilledTonalButton(
                                    onClick = {
                                        state.stagedItems.firstOrNull()?.let {
                                            bridge.lockStagedFileIntoSafeVault(it, vaultPinState)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Encrypt First Queued File (${state.stagedItems.first().name})")
                                }
                            }
                            Text(
                                text = "Locked Vault Files (${state.vaultItems.size}):",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                            if (state.vaultItems.isEmpty()) {
                                Text(
                                    text = "No encrypted files in Safe Vault yet.",
                                    fontSize = 12.sp,
                                    color = palette.textSecondary
                                )
                            } else {
                                state.vaultItems.forEach { vItem ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = palette.cardSandElevated,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(vItem.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                Text(
                                                    "${NexSendAndroidBridge.formatShortSize(vItem.sizeBytes)} • ${vItem.lockedAtFormatted}",
                                                    fontSize = 11.sp,
                                                    color = palette.textSecondary
                                                )
                                            }
                                            TextButton(onClick = { bridge.unlockFromSafeVault(vItem, vaultPinState) }) {
                                                Text("Decrypt")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    if (!unlocked) {
                        Button(onClick = { unlocked = true }) { Text("Open Vault") }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showSafeVaultDialog = false }) { Text("Close") }
                }
            )
        }

        if (showTrashDialog) {
            AlertDialog(
                onDismissRequest = { showTrashDialog = false },
                title = { Text("Trash & Restore", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.trashItems.isEmpty()) {
                            Text(
                                "Trash bin is empty. Any file removed from the Transfer Queue is saved here so you can restore it anytime.",
                                fontSize = 13.sp,
                                color = palette.textSecondary
                            )
                        } else {
                            state.trashItems.forEach { tItem ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = palette.cardSandElevated,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(tItem.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                            Text(
                                                "${NexSendAndroidBridge.formatShortSize(tItem.sizeBytes)} • ${tItem.deletedAtFormatted}",
                                                fontSize = 11.sp,
                                                color = palette.textSecondary
                                            )
                                        }
                                        TextButton(onClick = { bridge.restoreFromTrash(tItem) }) {
                                            Text("Restore")
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    if (state.trashItems.isNotEmpty()) {
                        Button(
                            onClick = { bridge.emptyTrash(); showTrashDialog = false },
                            colors = ButtonDefaults.buttonColors(containerColor = palette.terracotta)
                        ) { Text("Empty Trash") }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showTrashDialog = false }) { Text("Close") }
                }
            )
        }

        if (showAppsPickerDialog) {
            var appFilter by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showAppsPickerDialog = false },
                title = { Text("Installed Apps (${state.installedApps.size})", fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.height(360.dp)
                    ) {
                        OutlinedTextField(
                            value = appFilter,
                            onValueChange = { appFilter = it },
                            label = { Text("Search installed apps...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        val filtered = state.installedApps.filter {
                            appFilter.isBlank() || it.appName.contains(appFilter, ignoreCase = true) ||
                                it.packageName.contains(appFilter, ignoreCase = true)
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(filtered) { app ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = palette.cardSandElevated,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            bridge.stageInstalledApp(app)
                                            showAppsPickerDialog = false
                                            currentTab = FiveScreenTab.TRANSFER
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(app.appName, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                            Text(app.packageName, fontSize = 11.sp, color = palette.textSecondary, maxLines = 1)
                                        }
                                        Text(
                                            text = NexSendAndroidBridge.formatShortSize(app.sizeBytes),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = palette.slateBlue
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showAppsPickerDialog = false }) { Text("Close") }
                }
            )
        }

        if (showPhoneCloneDialog) {
            var clonePhotos by remember { mutableStateOf(true) }
            var cloneVideos by remember { mutableStateOf(true) }
            var cloneAudio by remember { mutableStateOf(true) }
            var cloneDocs by remember { mutableStateOf(true) }
            var cloneApps by remember { mutableStateOf(true) }
            var cloneVault by remember { mutableStateOf(true) }

            AlertDialog(
                onDismissRequest = { showPhoneCloneDialog = false },
                title = { Text("Phone Clone — Move Everything", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Creates a real .zip migration bundle in Downloads/NexSend containing your selected media, app manifest + APK, and Safe Vault:",
                            fontSize = 12.sp,
                            color = palette.textSecondary
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = clonePhotos, onCheckedChange = { clonePhotos = it })
                            Text("Recent Photos (${state.recentFiles.count { it.category == "Photos" }} items)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneVideos, onCheckedChange = { cloneVideos = it })
                            Text("Recent Videos (${state.recentFiles.count { it.category == "Videos" }} items)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneAudio, onCheckedChange = { cloneAudio = it })
                            Text("Audio & Recordings")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneDocs, onCheckedChange = { cloneDocs = it })
                            Text("Documents & Downloads")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneApps, onCheckedChange = { cloneApps = it })
                            Text("Installed Apps (${state.installedApps.size} apps)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneVault, onCheckedChange = { cloneVault = it })
                            Text("Safe Vault (${state.vaultItems.size} encrypted files)")
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            bridge.startPhoneCloneBundle(
                                clonePhotos, cloneVideos, cloneAudio, cloneDocs, cloneApps, cloneVault
                            )
                            showPhoneCloneDialog = false
                            currentTab = FiveScreenTab.TRANSFER
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.slateBlue)
                    ) { Text("Create Clone Bundle") }
                },
                dismissButton = {
                    TextButton(onClick = { showPhoneCloneDialog = false }) { Text("Cancel") }
                }
            )
        }

        if (showZipUtilityDialog) {
            var archiveName by remember { mutableStateOf("NexSend_Bundle.zip") }
            AlertDialog(
                onDismissRequest = { showZipUtilityDialog = false },
                title = { Text("Zip / Unzip Utility", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Queue has ${state.stagedItems.size} file(s). Compress them into a real .zip in Downloads/NexSend, or extract any .zip in the queue:",
                            fontSize = 13.sp,
                            color = palette.textSecondary
                        )
                        OutlinedTextField(
                            value = archiveName,
                            onValueChange = { archiveName = it },
                            label = { Text("Output .zip filename") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        FilledTonalButton(
                            onClick = {
                                showZipUtilityDialog = false
                                onPickArchives()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("+ Pick .zip File from Device to Extract")
                        }
                        OutlinedButton(
                            onClick = {
                                bridge.extractAllZipArchivesInQueue()
                                showZipUtilityDialog = false
                                currentTab = FiveScreenTab.TRANSFER
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Extract .zip Files in Queue")
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            bridge.createZipArchiveFromStaged(archiveName)
                            showZipUtilityDialog = false
                            currentTab = FiveScreenTab.TRANSFER
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.terracotta)
                    ) { Text("Create .ZIP") }
                },
                dismissButton = {
                    TextButton(onClick = { showZipUtilityDialog = false }) { Text("Close") }
                }
            )
        }

        if (showStorageAnalyzerDialog) {
            AlertDialog(
                onDismissRequest = { showStorageAnalyzerDialog = false },
                title = { Text("Storage Analyzer & Cleaner", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Internal Storage: ${state.storageUsedGb} GB used of ${state.storageTotalGb} GB (${state.storageFreeGb} GB free)",
                            fontWeight = FontWeight.Bold
                        )
                        StorageBarCustom(
                            primaryFraction = state.storagePrimaryFraction,
                            secondaryFraction = state.storageSecondaryFraction,
                            palette = palette
                        )
                        Text(
                            "• System & Apps (${state.installedApps.size} user apps): ${(state.storageUsedGb * 0.68).toInt()} GB\n" +
                                "• Media & Downloads: ${(state.storageUsedGb * 0.32).toInt()} GB\n" +
                                "• Safe Vault Encrypted Files: ${state.vaultItems.size} item(s)\n" +
                                "• Trash Bin: ${state.trashItems.size} item(s)\n" +
                                "• Temporary Staging Cache: ${NexSendAndroidBridge.formatShortSize(state.junkCacheBytes)}",
                            fontSize = 13.sp,
                            color = palette.textSecondary
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            bridge.cleanJunkAndTempCache()
                            showStorageAnalyzerDialog = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.ochre)
                    ) { Text("Clean Temp Cache") }
                },
                dismissButton = {
                    TextButton(onClick = { showStorageAnalyzerDialog = false }) { Text("Done") }
                }
            )
        }

        if (showLanShareDialog) {
            var aliasInput by remember { mutableStateOf(state.alias) }
            var manualIp by remember { mutableStateOf("") }
            var tcpPortInput by remember { mutableStateOf(state.transferPort.toString()) }
            var udpPortInput by remember { mutableStateOf(state.discoveryPort.toString()) }
            var webPortInput by remember { mutableStateOf(state.browserSharePort.toString()) }
            var multicastInput by remember { mutableStateOf(state.multicastAddress) }

            AlertDialog(
                onDismissRequest = { showLanShareDialog = false },
                title = { Text("LAN Share & Network Config", fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            "Local IPv4: ${state.localIps.joinToString(", ")}\nWeb Portal: ${state.browserShareUrl}",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = palette.textSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = aliasInput,
                                onValueChange = { aliasInput = it },
                                label = { Text("Device Alias") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(onClick = {
                                bridge.dispatchCommand("""{"command":"generate_random_alias"}""", "Randomized alias")
                                showLanShareDialog = false
                            }) { Text("Random") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = tcpPortInput,
                                onValueChange = { tcpPortInput = it },
                                label = { Text("TCP Port") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = udpPortInput,
                                onValueChange = { udpPortInput = it },
                                label = { Text("UDP Port") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = webPortInput,
                                onValueChange = { webPortInput = it },
                                label = { Text("Web Port") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = multicastInput,
                            onValueChange = { multicastInput = it },
                            label = { Text("Multicast Group Address") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        HorizontalDivider()
                        OutlinedTextField(
                            value = manualIp,
                            onValueChange = { manualIp = it },
                            label = { Text("Connect Manual Peer IP (e.g. 192.168.1.120)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Theme Mode:", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("Light", "Dark", "Amoled", "System").forEach { mode ->
                                val selected = state.themeMode == mode
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (selected) palette.slateBlue else palette.cardSandElevated,
                                    modifier = Modifier.clickable {
                                        bridge.dispatchCommand(
                                            """{"command":"set_theme_preference","theme":"$mode"}""",
                                            "Theme: $mode"
                                        )
                                    }
                                ) {
                                    Text(
                                        text = mode,
                                        color = if (selected) Color.White else palette.textPrimary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        if (aliasInput.isNotBlank() && aliasInput != state.alias) {
                            val cmdAlias = JSONObject().apply {
                                put("command", "set_device_alias")
                                put("alias", aliasInput.trim())
                            }
                            bridge.dispatchCommand(cmdAlias.toString())
                        }
                        if (manualIp.isNotBlank()) {
                            val cmdPeer = JSONObject().apply {
                                put("command", "add_manual_peer")
                                put("ip_address", manualIp.trim())
                                put("port", tcpPortInput.toIntOrNull() ?: 53319)
                                put("alias", "Peer (${manualIp.trim()})")
                                put("is_favorite", true)
                            }
                            bridge.dispatchCommand(cmdPeer.toString())
                        }
                        val netCmd = JSONObject().apply {
                            put("command", "update_network_config")
                            put("multicast_address", multicastInput.ifBlank { "224.0.0.167" })
                            put("discovery_port", udpPortInput.toIntOrNull() ?: 53318)
                            put("transfer_port", tcpPortInput.toIntOrNull() ?: 53319)
                            put("browser_share_port", webPortInput.toIntOrNull() ?: 53320)
                            put("ignore_vpn", state.ignoreVpn)
                            put("encryption_enabled", state.encryptionEnabled)
                        }
                        bridge.dispatchCommand(netCmd.toString(), "Saved LAN & Network configuration")
                        showLanShareDialog = false
                    }) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { showLanShareDialog = false }) { Text("Close") }
                }
            )
        }

        if (showGroupShareDialog) {
            var roomCodeInput by remember { mutableStateOf(state.activeRoomCode ?: "NEX-505") }
            AlertDialog(
                onDismissRequest = { showGroupShareDialog = false },
                title = { Text("Group Share Room", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Create or join a shared room code on Wi-Fi, or share your room link with up to 5 nearby friends:",
                            fontSize = 13.sp,
                            color = palette.textSecondary
                        )
                        OutlinedTextField(
                            value = roomCodeInput,
                            onValueChange = { roomCodeInput = it.uppercase() },
                            label = { Text("Group Room Code") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        FilledTonalButton(
                            onClick = {
                                bridge.shareViaSystemOrCloud("Join NexSend Group Room $roomCodeInput")
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Share Group Room Link with Friends")
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        bridge.dispatchCommand(
                            """{"command":"create_or_join_room","room_code":"${roomCodeInput.ifBlank { "NEX-505" }}"}""",
                            "Joined Group Share Room: $roomCodeInput"
                        )
                        showGroupShareDialog = false
                    }) { Text("Join Room") }
                },
                dismissButton = {
                    TextButton(onClick = { showGroupShareDialog = false }) { Text("Close") }
                }
            )
        }

        if (showProfileDialog) {
            AlertDialog(
                onDismissRequest = { showProfileDialog = false },
                title = { Text(state.alias, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Model: ${state.deviceModel}")
                        Text("Device ID: #${state.deviceId.take(8)}")
                        Text("Ed25519 Fingerprint: ${state.fingerprintHex}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        Text("LAN IP: ${state.localIps.firstOrNull() ?: "127.0.0.1"}")
                        Text("Web Portal: ${state.browserShareUrl}")
                        Text("Downloads: ${state.downloadDir}", fontSize = 11.sp, color = palette.textSecondary)
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        showProfileDialog = false
                        showLanShareDialog = true
                    }) { Text("Edit Alias & Theme") }
                },
                dismissButton = {
                    TextButton(onClick = { showProfileDialog = false }) { Text("Close") }
                }
            )
        }

        if (showSearchDialog) {
            var q by remember { mutableStateOf(searchQuery) }
            AlertDialog(
                onDismissRequest = { showSearchDialog = false },
                title = { Text("Search Files & Apps", fontWeight = FontWeight.Bold) },
                text = {
                    OutlinedTextField(
                        value = q,
                        onValueChange = { q = it },
                        label = { Text("Type filename or app name...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        searchQuery = q
                        showSearchDialog = false
                        currentTab = FiveScreenTab.FILES
                    }) { Text("Search in Explore") }
                },
                dismissButton = {
                    TextButton(onClick = { showSearchDialog = false }) { Text("Cancel") }
                }
            )
        }
    }
}

// ============================================================================
// SCREEN 1: START ("Home" Tab)
// ============================================================================
@Composable
fun StartHomeScreen(
    state: AndroidUiState,
    palette: WarmTonalPalette,
    onOpenSearch: () -> Unit,
    onOpenProfile: () -> Unit,
    onClickSend: () -> Unit,
    onClickReceive: () -> Unit,
    onScanNow: () -> Unit,
    onAddManualPeer: () -> Unit,
    onSelectRadarPeer: (PeerUiModel) -> Unit,
    onWifiDirect: () -> Unit,
    onBluetooth: () -> Unit,
    onScanQr: () -> Unit,
    onWebLink: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Top Header: App Title + Search Pill + Profile Avatar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "NexSend",
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clickable { onOpenSearch() },
                shape = RoundedCornerShape(999.dp),
                color = palette.cardSand
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SearchMagnifierIcon(tint = palette.textSecondary, size = 15.dp)
                    Text(
                        text = "Search",
                        color = palette.textSecondary,
                        fontSize = 14.sp
                    )
                }
            }
            Surface(
                modifier = Modifier
                    .size(38.dp)
                    .clickable { onOpenProfile() },
                shape = CircleShape,
                color = palette.terracotta
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = state.alias.take(1).uppercase(),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            }
        }

        // Dual Hero Action Cards: Send (Slate Blue) & Receive (Warm Sand)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(142.dp)
                    .clickable { onClickSend() },
                shape = RoundedCornerShape(24.dp),
                color = palette.slateBlue
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    SendArrowCanvasIcon(tint = Color.White, size = 36.dp)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Send",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (state.stagedItems.isNotEmpty()) {
                        Text(
                            text = "${state.stagedItems.size} file(s) staged",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 11.sp
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(142.dp)
                    .clickable { onClickReceive() },
                shape = RoundedCornerShape(24.dp),
                color = palette.cardSand
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ReceiveTrayCanvasIcon(tint = palette.textPrimary, size = 36.dp)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Receive",
                        color = palette.textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = state.localIps.firstOrNull() ?: "Ready",
                        color = palette.textSecondary,
                        fontSize = 11.sp
                    )
                }
            }
        }

        // Quick Connect Radar Card (Soft Blue Container)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            color = palette.cardSoftBlue
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Quick Connect",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                        Text(
                            text = if (state.nearbyPeers.isEmpty())
                                "Tap radar to scan Wi-Fi (${state.localIps.firstOrNull() ?: "LAN"})"
                            else
                                "Local devices detected (${state.nearbyPeers.size})",
                            fontSize = 12.sp,
                            color = palette.textSecondary
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.slateBlue.copy(alpha = 0.15f),
                        modifier = Modifier.clickable { onAddManualPeer() }
                    ) {
                        Text(
                            text = "+ Peer IP",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.slateBlue,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(178.dp)
                        .clickable { onScanNow() },
                    contentAlignment = Alignment.Center
                ) {
                    QuickConnectRadarCanvas(
                        peers = state.nearbyPeers,
                        palette = palette,
                        onTapPeer = onSelectRadarPeer
                    )
                }
            }
        }

        // Sharing Methods Grid Section
        Text(
            text = "Sharing Methods Grid",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SharingMethodTile(
                modifier = Modifier.weight(1f),
                title = "Wi-Fi\nDirect",
                bgColor = palette.cardSand,
                textColor = palette.textPrimary,
                iconType = "wifi",
                onClick = onWifiDirect
            )
            SharingMethodTile(
                modifier = Modifier.weight(1f),
                title = "Bluetooth",
                bgColor = palette.tileBlue.copy(alpha = 0.55f),
                textColor = palette.textPrimary,
                iconType = "bluetooth",
                onClick = onBluetooth
            )
            SharingMethodTile(
                modifier = Modifier.weight(1f),
                title = "Scan QR",
                bgColor = palette.cardSand,
                textColor = palette.textPrimary,
                iconType = "qr",
                onClick = onScanQr
            )
            SharingMethodTile(
                modifier = Modifier.weight(1f),
                title = "Web Link",
                bgColor = palette.sageGreen.copy(alpha = 0.55f),
                textColor = palette.textPrimary,
                iconType = "globe",
                onClick = onWebLink
            )
        }
    }
}

@Composable
private fun SharingMethodTile(
    modifier: Modifier,
    title: String,
    bgColor: Color,
    textColor: Color,
    iconType: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(90.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(18.dp),
        color = bgColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            SharingMethodVectorIcon(iconType = iconType, tint = textColor, size = 24.dp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = title,
                color = textColor,
                fontSize = 12.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
        }
    }
}

// ============================================================================
// SCREEN 2: BROWSE ("Files" Tab — Explore)
// ============================================================================
@Composable
fun BrowseExploreScreen(
    state: AndroidUiState,
    palette: WarmTonalPalette,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPickAudio: () -> Unit,
    onPickDocuments: () -> Unit,
    onOpenApps: () -> Unit,
    onPickArchives: () -> Unit,
    onOpenSafeVault: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenStorageAnalyzer: () -> Unit,
    onPickAnyFiles: () -> Unit,
    onStageRecentFile: (app.nexsend.bridge.RecentFileUiModel) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        Text(
            text = "Explore",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            shape = RoundedCornerShape(999.dp),
            color = palette.cardSand
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SearchMagnifierIcon(tint = palette.textSecondary, size = 16.dp)
                androidx.compose.foundation.text.BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = palette.textPrimary,
                        fontSize = 15.sp
                    ),
                    modifier = Modifier.weight(1f),
                    decorationBox = { innerTextField ->
                        if (searchQuery.isEmpty()) {
                            Text("Search", color = palette.textSecondary, fontSize = 15.sp)
                        }
                        innerTextField()
                    }
                )
            }
        }

        // 2x3 Category Grid
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ExploreCategoryCard(
                modifier = Modifier.weight(1f),
                title = "Photos",
                bgColor = palette.tileBlue,
                iconKind = "photos",
                onClick = onPickPhotos
            )
            ExploreCategoryCard(
                modifier = Modifier.weight(1f),
                title = "Videos",
                bgColor = palette.terracotta,
                iconKind = "videos",
                onClick = onPickVideos
            )
            ExploreCategoryCard(
                modifier = Modifier.weight(1f),
                title = "Audio",
                bgColor = palette.ochre,
                iconKind = "audio",
                onClick = onPickAudio
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ExploreCategoryCard(
                modifier = Modifier.weight(1f),
                title = "Documents",
                bgColor = palette.softGold,
                iconKind = "documents",
                onClick = onPickDocuments
            )
            ExploreCategoryCard(
                modifier = Modifier.weight(1f),
                title = "Apps (${state.installedApps.size})",
                bgColor = palette.sageGreen,
                iconKind = "apps",
                onClick = onOpenApps
            )
            ExploreCategoryCard(
                modifier = Modifier.weight(1f),
                title = "Archived",
                bgColor = palette.warmTaupe,
                iconKind = "archived",
                onClick = onPickArchives
            )
        }

        // Features: Safe Vault & Trash & Restore
        Text(
            text = "Features",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(80.dp)
                    .clickable { onOpenSafeVault() },
                shape = RoundedCornerShape(20.dp),
                color = palette.cardSand
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    FeatureVectorIcon(kind = "vault", tint = palette.textPrimary, size = 22.dp)
                    Text(
                        text = if (state.vaultItems.isEmpty()) "Safe Vault" else "Safe Vault (${state.vaultItems.size})",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(80.dp)
                    .clickable { onOpenTrash() },
                shape = RoundedCornerShape(20.dp),
                color = palette.cardSand
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    FeatureVectorIcon(kind = "trash", tint = palette.textPrimary, size = 22.dp)
                    Text(
                        text = if (state.trashItems.isEmpty()) "Trash & Restore" else "Trash (${state.trashItems.size})",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
            }
        }

        // Storage Section
        Text(
            text = "Storage",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenStorageAnalyzer() },
            shape = RoundedCornerShape(22.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Internal storage",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary
                )
                StorageBarCustom(
                    primaryFraction = state.storagePrimaryFraction,
                    secondaryFraction = state.storageSecondaryFraction,
                    palette = palette
                )
                Text(
                    text = "${state.storageUsedGb} GB of ${state.storageTotalGb} GB used • ${state.storageFreeGb} GB free",
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
            }
        }

        // Recent Files Section
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onPickAnyFiles() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Recent files",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            Text(
                text = "+ Browse →",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.slateBlue
            )
        }

        val filteredRecents = state.recentFiles.filter {
            searchQuery.isBlank() || it.name.contains(searchQuery, ignoreCase = true) ||
                it.category.contains(searchQuery, ignoreCase = true)
        }

        if (filteredRecents.isEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPickAnyFiles() },
                shape = RoundedCornerShape(16.dp),
                color = palette.cardSand
            ) {
                Text(
                    text = "Tap here to pick files or grant media access to view recent photos & videos",
                    fontSize = 13.sp,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                filteredRecents.forEachIndexed { idx, item ->
                    RecentFileThumbnailCard(
                        item = item,
                        index = idx,
                        onClick = { onStageRecentFile(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExploreCategoryCard(
    modifier: Modifier,
    title: String,
    bgColor: Color,
    iconKind: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(90.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(20.dp),
        color = bgColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CategoryVectorIcon(kind = iconKind, tint = Color(0xFF1F1C18), size = 25.dp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = title,
                color = Color(0xFF1F1C18),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
fun StorageBarCustom(
    primaryFraction: Float,
    secondaryFraction: Float,
    palette: WarmTonalPalette
) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(12.dp)
            .clip(RoundedCornerShape(999.dp))
    ) {
        val totalW = size.width
        val h = size.height
        drawRoundRect(
            color = palette.warmTaupe,
            size = Size(totalW, h),
            cornerRadius = CornerRadius(h / 2, h / 2)
        )
        val pW = (totalW * primaryFraction).coerceIn(0f, totalW)
        val sW = (totalW * secondaryFraction).coerceIn(0f, totalW - pW)
        if (pW + sW > 0f) {
            drawRoundRect(
                color = palette.terracotta,
                size = Size(pW + sW, h),
                cornerRadius = CornerRadius(h / 2, h / 2)
            )
        }
        if (pW > 0f) {
            drawRoundRect(
                color = palette.slateBlue,
                size = Size(pW, h),
                cornerRadius = CornerRadius(h / 2, h / 2)
            )
        }
    }
}

@Composable
private fun RecentFileThumbnailCard(
    item: app.nexsend.bridge.RecentFileUiModel,
    index: Int,
    onClick: () -> Unit
) {
    val gradients = listOf(
        listOf(Color(0xFF4A789C), Color(0xFF9AC1D9), Color(0xFF3E5B45)),
        listOf(Color(0xFF2B4C3F), Color(0xFF6BA38B), Color(0xFF182C25)),
        listOf(Color(0xFF54728C), Color(0xFFA7C4D4), Color(0xFF2F3E4E)),
        listOf(Color(0xFFD98A4E), Color(0xFFE6B87A), Color(0xFF6B442A))
    )
    val grad = gradients[index % gradients.size]
    Surface(
        modifier = Modifier
            .width(108.dp)
            .height(82.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(16.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(grad))
                .padding(8.dp),
            contentAlignment = Alignment.BottomStart
        ) {
            Column {
                Text(
                    text = item.name,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = NexSendAndroidBridge.formatShortSize(item.sizeBytes),
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 10.sp
                )
            }
        }
    }
}

// ============================================================================
// SCREEN 3: TRANSFER STATUS ("Transfer" Tab)
// ============================================================================
@Composable
fun TransferStatusScreen(
    state: AndroidUiState,
    palette: WarmTonalPalette,
    onPauseAllToggle: () -> Unit,
    onSelectPeerToSend: (PeerUiModel) -> Unit,
    onScanNetwork: () -> Unit,
    onShareViaSystem: () -> Unit,
    onOpenManualPeer: () -> Unit,
    onToggleSpeedBoost: (Boolean) -> Unit,
    onToggleAutoClose: (Boolean) -> Unit,
    onPauseSingleFile: (String) -> Unit,
    onLockFileToVault: (StagedFileUiModel) -> Unit,
    onRemoveFile: (StagedFileUiModel) -> Unit,
    onAddMoreFiles: () -> Unit
) {
    val totalStagedBytes = state.stagedItems.sumOf { it.sizeBytes }
    val ringProgress = if (state.stagedItems.isEmpty()) 0f
    else if (state.isTransferringNow) state.activeTransferProgress
    else 1.0f
    val pctInt = (ringProgress * 100).toInt().coerceIn(0, 100)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header: Active transfers (N) + Pause-all pill button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Active transfers (${state.stagedItems.size})",
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            if (state.stagedItems.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = palette.tileBlue.copy(alpha = 0.65f),
                    modifier = Modifier.clickable { onPauseAllToggle() }
                ) {
                    Text(
                        text = if (state.isAllPaused) "Resume-all" else "Pause-all",
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
                    )
                }
            }
        }

        // Hero Progress Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (state.stagedItems.isEmpty())
                        "Queue is empty — add files below to send"
                    else if (state.isTransferringNow)
                        "Sending ${state.stagedItems.size} file(s) • ${state.activeTransferSpeedMbPerSec} MB/s"
                    else
                        "${state.stagedItems.size} file(s) ready (${NexSendAndroidBridge.formatShortSize(totalStagedBytes)})",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Box(
                        modifier = Modifier.size(72.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val strokeW = 7.dp.toPx()
                            drawArc(
                                color = palette.warmTaupe,
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                            drawArc(
                                color = palette.slateBlue,
                                startAngle = -90f,
                                sweepAngle = 360f * ringProgress,
                                useCenter = false,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                        }
                        Text(
                            text = "$pctInt%",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                        ) {
                            drawRoundRect(
                                color = palette.warmTaupe,
                                size = Size(size.width, size.height),
                                cornerRadius = CornerRadius(size.height / 2, size.height / 2)
                            )
                            drawRoundRect(
                                color = palette.slateBlue,
                                size = Size(size.width * ringProgress, size.height),
                                cornerRadius = CornerRadius(size.height / 2, size.height / 2)
                            )
                        }
                        Text(
                            text = if (state.stagedItems.isEmpty())
                                "Tap '+ Add files' to stage photos, videos, apps, or documents"
                            else
                                "Hosted on ${state.browserShareUrl} • ${state.activeTransferRemainingText}",
                            fontSize = 12.sp,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        }

        // Peer List Section
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Peer list",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            TextButton(onClick = onScanNetwork) {
                Text("Scan Wi-Fi", color = palette.slateBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            state.nearbyPeers.forEachIndexed { idx, peer ->
                PeerChipPill(
                    peer = peer,
                    badgeColor = if (idx == 0) palette.tileBlue else palette.cardSand,
                    palette = palette,
                    onClick = { onSelectPeerToSend(peer) }
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.slateBlue,
                modifier = Modifier.clickable { onShareViaSystem() }
            ) {
                Text(
                    text = "Share via System / BT",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.cardSand,
                modifier = Modifier.clickable { onOpenManualPeer() }
            ) {
                Text(
                    text = "+ Add Peer IP",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }

        // Options Section
        Text(
            text = "Options",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("⇄", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = palette.textPrimary)
                    Text(
                        text = "Speed boost (Wi-Fi + Data)",
                        fontSize = 15.sp,
                        color = palette.textPrimary
                    )
                }
                Switch(
                    checked = state.speedBoostEnabled,
                    onCheckedChange = onToggleSpeedBoost,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = palette.slateBlue
                    )
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("⏱", fontSize = 17.sp, color = palette.textPrimary)
                    Text(
                        text = "Auto-close when done",
                        fontSize = 15.sp,
                        color = palette.textPrimary
                    )
                }
                Switch(
                    checked = state.autoCloseWhenDone,
                    onCheckedChange = onToggleAutoClose,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = palette.terracotta
                    )
                )
            }
        }

        // File Queue Header + Add Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "File Queue (${state.stagedItems.size})",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            Button(
                onClick = onAddMoreFiles,
                colors = ButtonDefaults.buttonColors(containerColor = palette.slateBlue)
            ) {
                Text("+ Add files", color = Color.White)
            }
        }

        if (state.stagedItems.isEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onAddMoreFiles() },
                shape = RoundedCornerShape(18.dp),
                color = palette.cardSand
            ) {
                Text(
                    text = "No files in queue yet. Tap '+ Add files' to select Photos, Videos, Apps, or Documents.",
                    fontSize = 13.sp,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.stagedItems.forEachIndexed { idx, item ->
                    FileQueueRowCard(
                        item = item,
                        index = idx,
                        palette = palette,
                        onPauseToggle = { onPauseSingleFile(item.fileId) },
                        onLockToVault = { onLockFileToVault(item) },
                        onRemove = { onRemoveFile(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PeerChipPill(
    peer: PeerUiModel,
    badgeColor: Color,
    palette: WarmTonalPalette,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = badgeColor,
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = palette.slateBlue,
                modifier = Modifier.size(22.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = peer.displayName.take(1).uppercase(),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                text = peer.displayName,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary
            )
        }
    }
}

@Composable
private fun FileQueueRowCard(
    item: StagedFileUiModel,
    index: Int,
    palette: WarmTonalPalette,
    onPauseToggle: () -> Unit,
    onLockToVault: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = palette.cardSand
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                modifier = Modifier
                    .size(42.dp)
                    .clickable { onLockToVault() },
                shape = RoundedCornerShape(12.dp),
                color = if (index % 2 == 0) palette.slateBlue else palette.ochre
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CategoryVectorIcon(
                        kind = if (item.name.endsWith(".mp4", true)) "videos" else "documents",
                        tint = Color.White,
                        size = 20.dp
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = item.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = NexSendAndroidBridge.formatShortSize(item.sizeBytes),
                    fontSize = 11.sp,
                    color = palette.textSecondary
                )
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                ) {
                    drawRoundRect(
                        color = palette.warmTaupe,
                        size = Size(size.width, size.height),
                        cornerRadius = CornerRadius(size.height / 2, size.height / 2)
                    )
                    val barColor = if (item.isPaused) palette.ochre else palette.slateBlue
                    drawRoundRect(
                        color = barColor,
                        size = Size(size.width * item.progressFraction, size.height),
                        cornerRadius = CornerRadius(size.height / 2, size.height / 2)
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.cardSandElevated,
                modifier = Modifier.clickable { onPauseToggle() }
            ) {
                Text(
                    text = if (item.isPaused) "Resume" else "Pause",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }

            Text(
                text = "✕",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textSecondary,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .clickable { onRemove() }
            )
        }
    }
}

// ============================================================================
// SCREEN 4: CROSS-PLATFORM ("Connect" Tab — Web & Global)
// ============================================================================
@Composable
fun CrossPlatformConnectScreen(
    state: AndroidUiState,
    palette: WarmTonalPalette,
    onScanPeers: () -> Unit,
    onOpenLanSettings: () -> Unit,
    onCopyWebUrl: () -> Unit,
    onOpenWebUrlInBrowser: () -> Unit,
    onOpenGroupShare: () -> Unit,
    onUpdateLargeLinkOptions: (String, Boolean, String) -> Unit,
    onShareLargeLink: () -> Unit,
    onCloudBridge: (String) -> Unit
) {
    var expiryExpanded by remember { mutableStateOf(false) }
    val expiryChoices = listOf("All moments", "10 minutes", "1 hour", "24 hours", "One-time download")
    val mainIp = state.localIps.firstOrNull() ?: "127.0.0.1"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        // Top Header: Web & Global + Shuffle + Globe buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Web & Global",
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = CircleShape,
                    color = palette.cardSand,
                    modifier = Modifier
                        .size(36.dp)
                        .clickable { onScanPeers() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("⇄", fontWeight = FontWeight.Bold, color = palette.textPrimary)
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = palette.cardSand,
                    modifier = Modifier
                        .size(36.dp)
                        .clickable { onOpenLanSettings() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        SharingMethodVectorIcon(iconType = "globe", tint = palette.textPrimary, size = 18.dp)
                    }
                }
            }
        }

        // Card 1: Share to PC + IP + Real Scannable QR Code + Copy/Open Buttons
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MonitorVectorIcon(tint = palette.textPrimary, size = 20.dp)
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "Share to PC",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Spacer(modifier = Modifier.width(20.dp))
                }
                Text(
                    text = "$mainIp:${state.browserSharePort}",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    modifier = Modifier.clickable { onCopyWebUrl() }
                )
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    modifier = Modifier
                        .size(144.dp)
                        .clickable { onOpenWebUrlInBrowser() }
                ) {
                    Box(modifier = Modifier.padding(10.dp)) {
                        RealQrCodeCanvas(payload = state.browserShareUrl)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.slateBlue,
                        modifier = Modifier.clickable { onCopyWebUrl() }
                    ) {
                        Text(
                            text = "Copy Link",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.cardSandElevated,
                        modifier = Modifier.clickable { onOpenWebUrlInBrowser() }
                    ) {
                        Text(
                            text = "Open in Browser",
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // Card 2: Group Share
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenGroupShare() },
            shape = RoundedCornerShape(22.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GroupPeopleVectorIcon(tint = palette.textPrimary, size = 20.dp)
                    Text(
                        text = "Group Share",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                }

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    val avatarColors = listOf(
                        Color(0xFF5D7A99),
                        Color(0xFFC86D55),
                        Color(0xFF7B9B7D),
                        Color(0xFFC9935B),
                        Color(0xFF8C6D9E)
                    )
                    val initials = listOf("S", "D", "L", "M", "A")
                    Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                        avatarColors.forEachIndexed { i, col ->
                            Surface(
                                shape = CircleShape,
                                color = col,
                                modifier = Modifier
                                    .size(34.dp)
                                    .border(2.dp, palette.cardSand, CircleShape)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = initials[i],
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                Text(
                    text = if (state.activeRoomCode != null)
                        "Room ${state.activeRoomCode} active • Tap to invite or broadcast"
                    else
                        "Share with up to 5 nearby friends (Tap to start room)",
                    fontSize = 13.sp,
                    color = palette.textSecondary,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }
        }

        // Card 3: Large File Link
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinkChainVectorIcon(tint = palette.textPrimary, size = 20.dp)
                        Text(
                            text = "Large File Link",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.slateBlue,
                        modifier = Modifier.clickable { onShareLargeLink() }
                    ) {
                        Text(
                            text = "Share Link",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Expiry",
                        fontSize = 14.sp,
                        color = palette.textPrimary
                    )
                    Box {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.bgSurface,
                            modifier = Modifier
                                .border(1.dp, palette.warmTaupe, RoundedCornerShape(10.dp))
                                .clickable { expiryExpanded = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(18.dp)
                            ) {
                                Text(
                                    text = state.largeFileLinkExpiry,
                                    fontSize = 13.sp,
                                    color = palette.textPrimary
                                )
                                Text("▾", fontSize = 13.sp, color = palette.textSecondary)
                            }
                        }
                        DropdownMenu(
                            expanded = expiryExpanded,
                            onDismissRequest = { expiryExpanded = false }
                        ) {
                            expiryChoices.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option) },
                                    onClick = {
                                        expiryExpanded = false
                                        onUpdateLargeLinkOptions(
                                            option,
                                            state.largeFileLinkPasswordEnabled,
                                            state.largeFileLinkPassword
                                        )
                                    }
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (state.largeFileLinkPasswordEnabled)
                            "Protected with PIN: ${state.largeFileLinkPassword.ifBlank { "8842" }}"
                        else
                            "Protect with password",
                        fontSize = 14.sp,
                        color = palette.textPrimary
                    )
                    Switch(
                        checked = state.largeFileLinkPasswordEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateLargeLinkOptions(
                                state.largeFileLinkExpiry,
                                enabled,
                                if (enabled) state.largeFileLinkPassword.ifBlank { "8842" } else ""
                            )
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = palette.terracotta
                        )
                    )
                }
            }
        }

        // Card 4: Cloud Bridge
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CloudVectorIcon(tint = palette.textPrimary, size = 20.dp)
                    Text(
                        text = "Cloud Bridge",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    CloudProviderBadge(
                        name = "Drive",
                        provider = "drive",
                        palette = palette,
                        onClick = { onCloudBridge("Google Drive") }
                    )
                    CloudProviderBadge(
                        name = "Dropbox",
                        provider = "dropbox",
                        palette = palette,
                        onClick = { onCloudBridge("Dropbox") }
                    )
                    CloudProviderBadge(
                        name = "OneDrive",
                        provider = "onedrive",
                        palette = palette,
                        onClick = { onCloudBridge("OneDrive") }
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudProviderBadge(
    name: String,
    provider: String,
    palette: WarmTonalPalette,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.clickable { onClick() }
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = palette.bgSurface,
            modifier = Modifier.size(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                CloudBrandCanvasIcon(provider = provider, size = 26.dp)
            }
        }
        Text(
            text = name,
            fontSize = 12.sp,
            color = palette.textSecondary
        )
    }
}

// ============================================================================
// SCREEN 5: UTILITIES ("Settings" Tab — Toolbox & Settings)
// ============================================================================
@Composable
fun UtilitiesSettingsScreen(
    state: AndroidUiState,
    palette: WarmTonalPalette,
    onOpenPhoneClone: () -> Unit,
    onOpenZipUtility: () -> Unit,
    onOpenStorageAnalyzer: () -> Unit,
    onOpenLanShare: () -> Unit,
    onToggleEncryptBeforeSend: (Boolean) -> Unit,
    onOpenSecureShare: () -> Unit,
    onClearHistory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        Text(
            text = "Toolbox & Settings",
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ToolboxTileCard(
                modifier = Modifier.weight(1f),
                title = "Phone Clone",
                subtitle = "(Move everything)",
                bgColor = palette.tileBlue,
                iconKind = "phone_clone",
                onClick = onOpenPhoneClone
            )
            ToolboxTileCard(
                modifier = Modifier.weight(1f),
                title = "Zip/Unzip",
                subtitle = "utility",
                bgColor = palette.terracotta,
                iconKind = "zip",
                onClick = onOpenZipUtility
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ToolboxTileCard(
                modifier = Modifier.weight(1f),
                title = "Storage Analyzer",
                subtitle = "(Clean junk)",
                bgColor = palette.ochre,
                iconKind = "storage_pie",
                onClick = onOpenStorageAnalyzer
            )
            ToolboxTileCard(
                modifier = Modifier.weight(1f),
                title = "LAN Share",
                subtitle = "",
                bgColor = palette.sageGreen,
                iconKind = "lan_tree",
                onClick = onOpenLanShare
            )
        }

        Text(
            text = "Security settings",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FeatureVectorIcon(kind = "vault", tint = palette.textPrimary, size = 20.dp)
                    Text(
                        text = "Encrypt files before send",
                        fontSize = 15.sp,
                        color = palette.textPrimary
                    )
                }
                Switch(
                    checked = state.encryptFilesBeforeSend,
                    onCheckedChange = onToggleEncryptBeforeSend,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = palette.slateBlue
                    )
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenSecureShare() }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FeatureVectorIcon(kind = "vault", tint = palette.textPrimary, size = 20.dp)
                Text(
                    text = "Secure Share (AES-256) • ${state.vaultItems.size} locked",
                    fontSize = 15.sp,
                    color = palette.textPrimary
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "History & Logging",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            if (state.historyItems.isNotEmpty()) {
                TextButton(onClick = onClearHistory) {
                    Text("Clear", color = palette.terracotta, fontSize = 12.sp)
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Transfer History",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )

                if (state.historyItems.isEmpty() && state.receivedFiles.isEmpty()) {
                    Text(
                        text = "No completed transfers yet. Files you send or receive over LAN or Web Share will be logged here with BLAKE3 verification.",
                        fontSize = 13.sp,
                        color = palette.textSecondary
                    )
                } else {
                    state.historyItems.take(6).forEach { h ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${h.fileName} (${NexSendAndroidBridge.formatShortSize(h.totalBytes)})",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary
                            )
                            Text(
                                text = "Transaction: ${h.formattedTime} • ${h.peerName} • ${h.status}",
                                fontSize = 12.sp,
                                color = palette.textSecondary
                            )
                        }
                    }
                    state.receivedFiles.take(4).forEach { rx ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Received: ${rx.name} (${NexSendAndroidBridge.formatShortSize(rx.sizeBytes)})",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary
                            )
                            Text(
                                text = "Saved in Downloads/NexSend",
                                fontSize = 12.sp,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolboxTileCard(
    modifier: Modifier,
    title: String,
    subtitle: String,
    bgColor: Color,
    iconKind: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(102.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(22.dp),
        color = bgColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ToolboxVectorIcon(kind = iconKind, tint = Color(0xFF1F1C18), size = 26.dp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = title,
                color = Color(0xFF1F1C18),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    color = Color(0xFF1F1C18).copy(alpha = 0.8f),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

// ============================================================================
// REAL ISO/IEC 18004 QR CODE GENERATOR IN PURE KOTLIN (Version 3: 29x29, ECC Level L, Byte Mode)
// ============================================================================
object QrEncoderIso18004 {
    fun encodeQrMatrix(text: String): Array<BooleanArray> {
        val raw = text.toByteArray(Charsets.ISO_8859_1)
        val payload = if (raw.size > 53) raw.copyOf(53) else raw
        val size = 29 // Version 3 (29x29 supports up to 53 bytes in Byte mode Level L)
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }

        fun setFunc(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                modules[r][c] = dark
                isFunction[r][c] = true
            }
        }

        fun drawFinder(topR: Int, leftC: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = topR + dr
                    val c = leftC + dc
                    if (r in 0 until size && c in 0 until size) {
                        val inOuter = dr in 0..6 && dc in 0..6 && (dr == 0 || dr == 6 || dc == 0 || dc == 6)
                        val inInner = dr in 2..4 && dc in 2..4
                        setFunc(r, c, inOuter || inInner)
                    }
                }
            }
        }

        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        // Timing patterns
        for (i in 8 until size - 8) {
            setFunc(6, i, i % 2 == 0)
            setFunc(i, 6, i % 2 == 0)
        }

        // Alignment pattern for Version 3 at (22, 22)
        for (dr in -2..2) {
            for (dc in -2..2) {
                val dark = dr == -2 || dr == 2 || dc == -2 || dc == 2 || (dr == 0 && dc == 0)
                setFunc(22 + dr, 22 + dc, dark)
            }
        }

        // Reserve Format Info areas
        for (i in 0..8) {
            if (!isFunction[8][i]) setFunc(8, i, false)
            if (!isFunction[i][8]) setFunc(i, 8, false)
        }
        for (i in 0..7) {
            if (!isFunction[8][size - 1 - i]) setFunc(8, size - 1 - i, false)
            if (!isFunction[size - 1 - i][8]) setFunc(size - 1 - i, 8, false)
        }
        setFunc(size - 8, 8, true) // Dark module

        // Build 55 data codewords for Version 3-L
        val bits = ArrayList<Int>(55 * 8)
        fun pushBits(value: Int, len: Int) {
            for (i in len - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        pushBits(0b0100, 4) // Byte mode
        pushBits(payload.size, 8)
        for (b in payload) pushBits(b.toInt() and 0xFF, 8)
        repeat(4) { if (bits.size < 55 * 8) bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)
        val padBytes = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        while (bits.size < 55 * 8) {
            pushBits(padBytes[padIdx % 2], 8)
            padIdx++
        }

        val dataCodewords = IntArray(55) { idx ->
            var v = 0
            for (b in 0..7) v = (v shl 1) or bits[idx * 8 + b]
            v
        }

        // Reed-Solomon 15 ECC codewords over GF(256) with primitive polynomial 0x11D
        val eccLen = 15
        val gen = IntArray(eccLen).apply { this[eccLen - 1] = 1 }
        var root = 1
        fun gfMul(x: Int, y: Int): Int {
            var res = 0
            var a = x
            var b = y
            for (i in 0..7) {
                if ((b and 1) != 0) res = res xor a
                val hi = a and 0x80
                a = (a shl 1) and 0xFF
                if (hi != 0) a = a xor 0x1D
                b = b ushr 1
            }
            return res
        }
        repeat(eccLen) {
            for (j in 0 until eccLen) {
                gen[j] = gfMul(gen[j], root)
                if (j + 1 < eccLen) gen[j] = gen[j] xor gen[j + 1]
            }
            root = gfMul(root, 2)
        }
        val ecc = IntArray(eccLen)
        for (b in dataCodewords) {
            val factor = b xor ecc[0]
            for (j in 0 until eccLen - 1) ecc[j] = ecc[j + 1] xor gfMul(gen[j], factor)
            ecc[eccLen - 1] = gfMul(gen[eccLen - 1], factor)
        }

        val allBytes = IntArray(70)
        System.arraycopy(dataCodewords, 0, allBytes, 0, 55)
        System.arraycopy(ecc, 0, allBytes, 55, 15)

        // Place bits in upward/downward 2-column zig-zag
        var bitIdx = 0
        var right = size - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                val r = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val c = right - j
                    if (!isFunction[r][c]) {
                        val dark = if (bitIdx < allBytes.size * 8) {
                            ((allBytes[bitIdx / 8] ushr (7 - (bitIdx % 8))) and 1) != 0
                        } else false
                        // Apply Mask 0: (r + c) % 2 == 0
                        modules[r][c] = dark xor ((r + c) % 2 == 0)
                        bitIdx++
                    }
                }
            }
            upward = !upward
            right -= 2
        }

        // Write Format Information for Level L (01) + Mask 0 (000) -> 0x77C4
        val formatBits = 0x77C4
        for (i in 0..5) setFunc(8, i, ((formatBits ushr i) and 1) != 0)
        setFunc(8, 7, ((formatBits ushr 6) and 1) != 0)
        setFunc(8, 8, ((formatBits ushr 7) and 1) != 0)
        setFunc(7, 8, ((formatBits ushr 8) and 1) != 0)
        for (i in 9..14) setFunc(14 - i, 8, ((formatBits ushr i) and 1) != 0)
        for (i in 0..7) setFunc(size - 1 - i, 8, ((formatBits ushr i) and 1) != 0)
        for (i in 8..14) setFunc(8, size - 15 + i, ((formatBits ushr i) and 1) != 0)

        return modules
    }
}

@Composable
fun RealQrCodeCanvas(payload: String) {
    val matrix = remember(payload) { QrEncoderIso18004.encodeQrMatrix(payload) }
    Canvas(modifier = Modifier.fillMaxSize()) {
        val grid = matrix.size
        val cell = size.minDimension / grid
        for (r in 0 until grid) {
            for (c in 0 until grid) {
                if (matrix[r][c]) {
                    drawRect(
                        color = Color(0xFF181614),
                        topLeft = Offset(c * cell, r * cell),
                        size = Size(cell * 1.02f, cell * 1.02f)
                    )
                }
            }
        }
    }
}

// ============================================================================
// CUSTOM CANVAS ILLUSTRATIONS & VECTOR ICONS
// ============================================================================

@Composable
fun QuickConnectRadarCanvas(
    peers: List<PeerUiModel>,
    palette: WarmTonalPalette,
    onTapPeer: (PeerUiModel) -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "radar_wave")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_ring"
    )

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = (size.minDimension / 2f) * 0.92f

            listOf(0.32f, 0.56f, 0.80f, 1.0f).forEach { frac ->
                drawCircle(
                    color = palette.slateBlue.copy(alpha = 0.14f),
                    radius = maxR * frac,
                    center = center
                )
                drawCircle(
                    color = palette.slateBlue.copy(alpha = 0.25f),
                    radius = maxR * frac,
                    center = center,
                    style = Stroke(width = 1.2.dp.toPx())
                )
            }

            drawCircle(
                color = palette.slateBlue.copy(alpha = (1f - pulse) * 0.35f),
                radius = maxR * pulse,
                center = center,
                style = Stroke(width = 2.5.dp.toPx())
            )

            drawCircle(
                color = palette.slateBlue,
                radius = 10.dp.toPx(),
                center = center
            )
        }

        val angles = listOf(205.0, 25.0, 100.0, 315.0)
        peers.take(4).forEachIndexed { index, peer ->
            val rad = Math.toRadians(angles[index % angles.size])
            val distDp = if (index % 2 == 0) 54 else 64
            val xOff = (cos(rad) * distDp).toInt().dp
            val yOff = (sin(rad) * distDp).toInt().dp

            Surface(
                modifier = Modifier
                    .offset(x = xOff, y = yOff)
                    .clickable { onTapPeer(peer) },
                shape = RoundedCornerShape(999.dp),
                color = Color.White,
                shadowElevation = 3.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MonitorVectorIcon(tint = palette.slateBlue, size = 13.dp)
                    Text(
                        text = peer.displayName,
                        color = Color(0xFF1F1C18),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun SendArrowCanvasIcon(tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 3.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(
            color = tint,
            start = Offset(w * 0.18f, h * 0.5f),
            end = Offset(w * 0.82f, h * 0.5f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.55f, h * 0.24f),
            end = Offset(w * 0.82f, h * 0.5f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.55f, h * 0.76f),
            end = Offset(w * 0.82f, h * 0.5f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun ReceiveTrayCanvasIcon(tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.8.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        drawLine(tint, Offset(w * 0.45f, h * 0.18f), Offset(w * 0.82f, h * 0.18f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.82f, h * 0.18f), Offset(w * 0.82f, h * 0.82f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.82f, h * 0.82f), Offset(w * 0.45f, h * 0.82f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.14f, h * 0.5f), Offset(w * 0.64f, h * 0.5f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.44f, h * 0.30f), Offset(w * 0.64f, h * 0.5f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.44f, h * 0.70f), Offset(w * 0.64f, h * 0.5f), sw, StrokeCap.Round)
    }
}

@Composable
fun SearchMagnifierIcon(tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.dp.toPx()
        val r = this.size.minDimension * 0.34f
        val c = Offset(this.size.width * 0.42f, this.size.height * 0.42f)
        drawCircle(tint, radius = r, center = c, style = Stroke(width = sw))
        drawLine(
            tint,
            Offset(c.x + r * 0.7f, c.y + r * 0.7f),
            Offset(this.size.width * 0.88f, this.size.height * 0.88f),
            sw,
            StrokeCap.Round
        )
    }
}

@Composable
fun SharingMethodVectorIcon(iconType: String, tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.2.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        when (iconType) {
            "wifi" -> {
                drawArc(tint, -145f, 110f, false, Offset(w * 0.1f, h * 0.2f), Size(w * 0.8f, h * 0.8f), style = Stroke(sw, cap = StrokeCap.Round))
                drawArc(tint, -145f, 110f, false, Offset(w * 0.25f, h * 0.4f), Size(w * 0.5f, h * 0.5f), style = Stroke(sw, cap = StrokeCap.Round))
                drawCircle(tint, radius = sw, center = Offset(w * 0.5f, h * 0.78f))
            }
            "bluetooth" -> {
                val p = Path().apply {
                    moveTo(w * 0.32f, h * 0.28f)
                    lineTo(w * 0.68f, h * 0.72f)
                    lineTo(w * 0.5f, h * 0.88f)
                    lineTo(w * 0.5f, h * 0.12f)
                    lineTo(w * 0.68f, h * 0.28f)
                    lineTo(w * 0.32f, h * 0.72f)
                }
                drawPath(p, tint, style = Stroke(sw, cap = StrokeCap.Round))
            }
            "qr" -> {
                val box = w * 0.34f
                drawRect(tint, Offset(w * 0.12f, h * 0.12f), Size(box, box), style = Stroke(sw))
                drawRect(tint, Offset(w * 0.54f, h * 0.12f), Size(box, box), style = Stroke(sw))
                drawRect(tint, Offset(w * 0.12f, h * 0.54f), Size(box, box), style = Stroke(sw))
                drawRect(tint, Offset(w * 0.58f, h * 0.58f), Size(box * 0.7f, box * 0.7f))
            }
            else -> {
                val r = w * 0.40f
                val c = Offset(w * 0.5f, h * 0.5f)
                drawCircle(tint, r, c, style = Stroke(sw))
                drawOval(tint, Offset(w * 0.30f, h * 0.10f), Size(w * 0.40f, h * 0.80f), style = Stroke(sw * 0.85f))
                drawLine(tint, Offset(w * 0.12f, h * 0.5f), Offset(w * 0.88f, h * 0.5f), sw * 0.85f)
            }
        }
    }
}

@Composable
fun CategoryVectorIcon(kind: String, tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.2.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        when (kind) {
            "photos" -> {
                drawRoundRect(tint, Offset(w * 0.12f, h * 0.16f), Size(w * 0.76f, h * 0.68f), CornerRadius(6f, 6f), style = Stroke(sw))
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.34f, h * 0.36f))
                val m = Path().apply {
                    moveTo(w * 0.18f, h * 0.76f)
                    lineTo(w * 0.45f, h * 0.48f)
                    lineTo(w * 0.62f, h * 0.64f)
                    lineTo(w * 0.72f, h * 0.54f)
                    lineTo(w * 0.84f, h * 0.76f)
                }
                drawPath(m, tint, style = Stroke(sw, cap = StrokeCap.Round))
            }
            "videos" -> {
                drawRoundRect(tint, Offset(w * 0.10f, h * 0.24f), Size(w * 0.56f, h * 0.52f), CornerRadius(6f, 6f))
                val tri = Path().apply {
                    moveTo(w * 0.66f, h * 0.40f)
                    lineTo(w * 0.90f, h * 0.26f)
                    lineTo(w * 0.90f, h * 0.74f)
                    close()
                }
                drawPath(tri, tint)
            }
            "audio" -> {
                drawCircle(tint, radius = w * 0.14f, center = Offset(w * 0.36f, h * 0.72f))
                drawLine(tint, Offset(w * 0.48f, h * 0.72f), Offset(w * 0.48f, h * 0.20f), sw * 1.2f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.48f, h * 0.20f), Offset(w * 0.76f, h * 0.30f), sw * 1.4f, StrokeCap.Round)
            }
            "documents" -> {
                drawRoundRect(tint, Offset(w * 0.20f, h * 0.12f), Size(w * 0.60f, h * 0.76f), CornerRadius(5f, 5f), style = Stroke(sw))
                drawLine(tint, Offset(w * 0.32f, h * 0.38f), Offset(w * 0.68f, h * 0.38f), sw)
                drawLine(tint, Offset(w * 0.32f, h * 0.54f), Offset(w * 0.68f, h * 0.54f), sw)
                drawLine(tint, Offset(w * 0.32f, h * 0.70f), Offset(w * 0.54f, h * 0.70f), sw)
            }
            "apps" -> {
                for (r in 0..2) {
                    for (c in 0..2) {
                        drawCircle(
                            color = tint,
                            radius = w * 0.08f,
                            center = Offset(w * (0.25f + c * 0.25f), h * (0.25f + r * 0.25f))
                        )
                    }
                }
            }
            else -> {
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.18f), Size(w * 0.72f, h * 0.20f), CornerRadius(4f, 4f), style = Stroke(sw))
                drawRoundRect(tint, Offset(w * 0.18f, h * 0.38f), Size(w * 0.64f, h * 0.44f), CornerRadius(4f, 4f), style = Stroke(sw))
                drawLine(tint, Offset(w * 0.40f, h * 0.54f), Offset(w * 0.60f, h * 0.54f), sw, StrokeCap.Round)
            }
        }
    }
}

@Composable
fun FeatureVectorIcon(kind: String, tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        if (kind == "vault") {
            drawRoundRect(tint, Offset(w * 0.20f, h * 0.44f), Size(w * 0.60f, h * 0.44f), CornerRadius(5f, 5f), style = Stroke(sw))
            drawArc(tint, 180f, 180f, false, Offset(w * 0.30f, h * 0.16f), Size(w * 0.40f, h * 0.50f), style = Stroke(sw))
        } else {
            drawLine(tint, Offset(w * 0.20f, h * 0.26f), Offset(w * 0.80f, h * 0.26f), sw, StrokeCap.Round)
            drawRoundRect(tint, Offset(w * 0.26f, h * 0.26f), Size(w * 0.48f, h * 0.58f), CornerRadius(4f, 4f), style = Stroke(sw))
            drawLine(tint, Offset(w * 0.42f, h * 0.40f), Offset(w * 0.42f, h * 0.70f), sw)
            drawLine(tint, Offset(w * 0.58f, h * 0.40f), Offset(w * 0.58f, h * 0.70f), sw)
        }
    }
}

@Composable
fun ToolboxVectorIcon(kind: String, tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.2.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        when (kind) {
            "phone_clone" -> {
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.14f), Size(w * 0.38f, h * 0.62f), CornerRadius(5f, 5f), style = Stroke(sw))
                drawRoundRect(tint, Offset(w * 0.48f, h * 0.26f), Size(w * 0.38f, h * 0.62f), CornerRadius(5f, 5f), style = Stroke(sw))
            }
            "zip" -> {
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.22f), Size(w * 0.68f, h * 0.60f), CornerRadius(6f, 6f), style = Stroke(sw))
                drawLine(tint, Offset(w * 0.50f, h * 0.22f), Offset(w * 0.50f, h * 0.62f), sw, StrokeCap.Round)
            }
            "storage_pie" -> {
                drawArc(tint, 10f, 260f, true, Offset(w * 0.14f, h * 0.14f), Size(w * 0.72f, h * 0.72f))
                drawArc(tint, -85f, 85f, true, Offset(w * 0.20f, h * 0.08f), Size(w * 0.72f, h * 0.72f), style = Stroke(sw))
            }
            else -> {
                drawRect(tint, Offset(w * 0.38f, h * 0.14f), Size(w * 0.24f, h * 0.20f), style = Stroke(sw))
                drawRect(tint, Offset(w * 0.14f, h * 0.64f), Size(w * 0.24f, h * 0.20f), style = Stroke(sw))
                drawRect(tint, Offset(w * 0.62f, h * 0.64f), Size(w * 0.24f, h * 0.20f), style = Stroke(sw))
                drawLine(tint, Offset(w * 0.50f, h * 0.34f), Offset(w * 0.50f, h * 0.50f), sw)
                drawLine(tint, Offset(w * 0.26f, h * 0.50f), Offset(w * 0.74f, h * 0.50f), sw)
                drawLine(tint, Offset(w * 0.26f, h * 0.50f), Offset(w * 0.26f, h * 0.64f), sw)
                drawLine(tint, Offset(w * 0.74f, h * 0.50f), Offset(w * 0.74f, h * 0.64f), sw)
            }
        }
    }
}

@Composable
fun MonitorVectorIcon(tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(tint, Offset(w * 0.12f, h * 0.16f), Size(w * 0.76f, h * 0.52f), CornerRadius(4f, 4f), style = Stroke(sw))
        drawLine(tint, Offset(w * 0.34f, h * 0.82f), Offset(w * 0.66f, h * 0.82f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.50f, h * 0.68f), Offset(w * 0.50f, h * 0.82f), sw)
    }
}

@Composable
fun GroupPeopleVectorIcon(tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        drawCircle(tint, radius = w * 0.15f, center = Offset(w * 0.36f, h * 0.34f))
        drawCircle(tint, radius = w * 0.13f, center = Offset(w * 0.68f, h * 0.38f))
        drawArc(tint, 180f, 180f, true, Offset(w * 0.14f, h * 0.54f), Size(w * 0.44f, h * 0.36f))
        drawArc(tint, 180f, 180f, true, Offset(w * 0.48f, h * 0.58f), Size(w * 0.38f, h * 0.32f))
    }
}

@Composable
fun LinkChainVectorIcon(tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(tint, Offset(w * 0.10f, h * 0.32f), Size(w * 0.46f, h * 0.36f), CornerRadius(12f, 12f), style = Stroke(sw))
        drawRoundRect(tint, Offset(w * 0.44f, h * 0.32f), Size(w * 0.46f, h * 0.36f), CornerRadius(12f, 12f), style = Stroke(sw))
    }
}

@Composable
fun CloudVectorIcon(tint: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 2.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(tint, Offset(w * 0.16f, h * 0.36f), Size(w * 0.68f, h * 0.40f), CornerRadius(16f, 16f), style = Stroke(sw))
        drawCircle(tint, radius = w * 0.18f, center = Offset(w * 0.44f, h * 0.38f))
    }
}

@Composable
fun CloudBrandCanvasIcon(provider: String, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        when (provider) {
            "drive" -> {
                val p1 = Path().apply {
                    moveTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.86f, h * 0.72f)
                    lineTo(w * 0.68f, h * 0.72f)
                    lineTo(w * 0.32f, h * 0.14f)
                    close()
                }
                drawPath(p1, Color(0xFFFBBC04))
                drawLine(Color(0xFF34A853), Offset(w * 0.42f, h * 0.22f), Offset(w * 0.18f, h * 0.72f), 5.dp.toPx(), StrokeCap.Round)
                drawLine(Color(0xFF4285F4), Offset(w * 0.22f, h * 0.76f), Offset(w * 0.80f, h * 0.76f), 5.dp.toPx(), StrokeCap.Round)
            }
            "dropbox" -> {
                drawRect(Color(0xFF0061FF), Offset(w * 0.20f, h * 0.22f), Size(w * 0.28f, h * 0.26f))
                drawRect(Color(0xFF0061FF), Offset(w * 0.52f, h * 0.22f), Size(w * 0.28f, h * 0.26f))
                drawRect(Color(0xFF0061FF), Offset(w * 0.36f, h * 0.52f), Size(w * 0.28f, h * 0.26f))
            }
            else -> {
                drawCircle(Color(0xFF0078D4), radius = w * 0.24f, center = Offset(w * 0.42f, h * 0.52f))
                drawCircle(Color(0xFF28A8EA), radius = w * 0.20f, center = Offset(w * 0.62f, h * 0.56f))
            }
        }
    }
}

@Composable
fun BottomNavVectorIcon(tab: FiveScreenTab, tint: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val sw = 2.dp.toPx()
        val w = size.width
        val h = size.height
        when (tab) {
            FiveScreenTab.HOME -> {
                val roof = Path().apply {
                    moveTo(w * 0.14f, h * 0.48f)
                    lineTo(w * 0.50f, h * 0.16f)
                    lineTo(w * 0.86f, h * 0.48f)
                }
                drawPath(roof, tint, style = Stroke(sw, cap = StrokeCap.Round))
                drawRect(tint, Offset(w * 0.24f, h * 0.46f), Size(w * 0.52f, h * 0.38f), style = Stroke(sw))
            }
            FiveScreenTab.FILES -> {
                drawRoundRect(tint, Offset(w * 0.20f, h * 0.14f), Size(w * 0.60f, h * 0.72f), CornerRadius(4f, 4f), style = Stroke(sw))
                drawLine(tint, Offset(w * 0.34f, h * 0.42f), Offset(w * 0.66f, h * 0.42f), sw)
                drawLine(tint, Offset(w * 0.34f, h * 0.60f), Offset(w * 0.66f, h * 0.60f), sw)
            }
            FiveScreenTab.TRANSFER -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.36f), Offset(w * 0.82f, h * 0.36f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.64f, h * 0.20f), Offset(w * 0.82f, h * 0.36f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.82f, h * 0.64f), Offset(w * 0.18f, h * 0.64f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.36f, h * 0.80f), Offset(w * 0.18f, h * 0.64f), sw, StrokeCap.Round)
            }
            FiveScreenTab.CONNECT -> {
                drawRoundRect(tint, Offset(w * 0.10f, h * 0.34f), Size(w * 0.46f, h * 0.32f), CornerRadius(10f, 10f), style = Stroke(sw))
                drawRoundRect(tint, Offset(w * 0.44f, h * 0.34f), Size(w * 0.46f, h * 0.32f), CornerRadius(10f, 10f), style = Stroke(sw))
            }
            FiveScreenTab.SETTINGS -> {
                drawCircle(tint, radius = w * 0.26f, center = Offset(w * 0.50f, h * 0.50f), style = Stroke(sw))
                drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.50f, h * 0.50f))
            }
        }
    }
}
