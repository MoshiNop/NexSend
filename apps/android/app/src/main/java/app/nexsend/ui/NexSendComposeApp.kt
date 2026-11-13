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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
    onPasteClipboard: () -> Unit
) {
    val palette = rememberWarmTonalPalette(state.themeMode)
    var currentTab by remember { mutableStateOf(FiveScreenTab.HOME) }
    var searchQuery by remember { mutableStateOf("") }

    // Modal Dialog states
    var showSendPickerDialog by remember { mutableStateOf(false) }
    var showReceiveRadarDialog by remember { mutableStateOf(false) }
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
            modifier = Modifier.fillMaxSize(),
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
                            onSelectRadarPeer = { peer ->
                                bridge.sendStagedToPeer(peer)
                                currentTab = FiveScreenTab.TRANSFER
                            },
                            onWifiDirect = {
                                val cmd = if (state.hotspotActive) """{"command":"stop_guided_hotspot"}"""
                                else """{"command":"start_guided_hotspot"}"""
                                bridge.dispatchCommand(cmd, if (state.hotspotActive) "Stopped Wi-Fi Direct Hotspot" else "Started Wi-Fi Direct Hotspot")
                                showReceiveRadarDialog = true
                            },
                            onBluetooth = {
                                bridge.scanNetwork()
                            },
                            onScanQr = { showQrScannerDialog = true },
                            onWebLink = { currentTab = FiveScreenTab.CONNECT }
                        )

                        FiveScreenTab.FILES -> BrowseExploreScreen(
                            state = state,
                            palette = palette,
                            searchQuery = searchQuery,
                            onSearchChange = { searchQuery = it },
                            onPickPhotos = onPickPhotos,
                            onPickVideos = onPickVideos,
                            onPickAudio = onPickAudio,
                            onPickDocuments = onPickDocuments,
                            onOpenApps = { showAppsPickerDialog = true },
                            onPickArchives = onPickArchives,
                            onOpenSafeVault = { showSafeVaultDialog = true },
                            onOpenTrash = { showTrashDialog = true },
                            onOpenStorageAnalyzer = { showStorageAnalyzerDialog = true },
                            onStageRecentFile = { recent ->
                                bridge.stageTextSnippet("Recent File: ${recent.name} (${recent.category})")
                                currentTab = FiveScreenTab.TRANSFER
                            }
                        )

                        FiveScreenTab.TRANSFER -> TransferStatusScreen(
                            state = state,
                            palette = palette,
                            onPauseAllToggle = { bridge.togglePauseAllTransfers() },
                            onSelectPeerToSend = { peer -> bridge.sendStagedToPeer(peer) },
                            onOpenManualPeer = { showLanShareDialog = true },
                            onToggleSpeedBoost = { enabled ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_transfer_options")
                                    put("speed_boost_enabled", enabled)
                                    put("auto_close_when_done", state.autoCloseWhenDone)
                                }
                                bridge.dispatchCommand(cmd.toString(), if (enabled) "Speed boost (Wi-Fi + Data) enabled" else "Speed boost disabled")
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
                            onRemoveFile = { item -> bridge.removeOrTrashQueueItem(item) },
                            onAddMoreFiles = { showSendPickerDialog = true }
                        )

                        FiveScreenTab.CONNECT -> CrossPlatformConnectScreen(
                            state = state,
                            palette = palette,
                            onScanPeers = { bridge.scanNetwork() },
                            onOpenLanSettings = { showLanShareDialog = true },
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
                            onCloudBridge = { provider -> bridge.shareViaCloudBridge(provider) }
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
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .clickable { bridge.clearToast() },
                        shape = RoundedCornerShape(999.dp),
                        color = palette.slateBlue,
                        shadowElevation = 8.dp
                    ) {
                        Text(
                            text = msg,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }

        // =========================================================================
        // MODALS & ADVANCED FEATURE DIALOGS
        // =========================================================================

        if (showSendPickerDialog) {
            var noteText by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showSendPickerDialog = false },
                title = { Text("Send Files & Media", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Select content to stage into the Transfer Queue:", fontSize = 13.sp, color = palette.textSecondary)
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
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(modifier = Modifier.size(160.dp), contentAlignment = Alignment.Center) {
                            QuickConnectRadarCanvas(
                                peers = state.nearbyPeers,
                                palette = palette,
                                onTapPeer = {}
                            )
                        }
                        Text(
                            text = "${state.alias} (${state.localIps.firstOrNull() ?: "192.168.1.100"}:${state.transferPort})",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            text = if (state.hotspotActive)
                                "Wi-Fi Direct Hotspot: ${state.hotspotSsid} • Pass: ${state.hotspotPass}"
                            else
                                "Listening on UDP ${state.discoveryPort} & TCP ${state.transferPort} • Quick Save: ${state.quickSaveMode}",
                            fontSize = 12.sp,
                            color = palette.textSecondary,
                            textAlign = TextAlign.Center
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    }
                },
                confirmButton = {
                    Button(onClick = { bridge.scanNetwork() }) { Text("Scan Now") }
                },
                dismissButton = {
                    TextButton(onClick = { showReceiveRadarDialog = false }) { Text("Done") }
                }
            )
        }

        if (showQrScannerDialog) {
            var manualCode by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showQrScannerDialog = false },
                title = { Text("Scan QR & Pairing Code", fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = Color.White,
                            modifier = Modifier.size(168.dp)
                        ) {
                            Box(modifier = Modifier.padding(14.dp)) {
                                QrMatrixCanvas(seedText = state.browserShareUrl)
                            }
                        }
                        Text(
                            text = "My Pairing Code: ${state.browserShareCode}",
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        OutlinedTextField(
                            value = manualCode,
                            onValueChange = { manualCode = it },
                            label = { Text("Enter Peer Code or IP (e.g. 192.168.1.105)") },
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
                                put("alias", "QR Peer ($manualCode)")
                                put("is_favorite", true)
                            }
                            bridge.dispatchCommand(cmd.toString(), "Connected to $manualCode")
                        } else if (manualCode.isNotBlank()) {
                            bridge.dispatchCommand(
                                """{"command":"create_or_join_room","room_code":"${manualCode.trim()}"}""",
                                "Joined Pairing Room ${manualCode.trim()}"
                            )
                        }
                        showQrScannerDialog = false
                    }) { Text("Connect") }
                },
                dismissButton = {
                    TextButton(onClick = { showQrScannerDialog = false }) { Text("Close") }
                }
            )
        }

        if (showSafeVaultDialog) {
            var pinInput by remember { mutableStateOf("1234") }
            var unlocked by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { showSafeVaultDialog = false },
                title = { Text("Safe Vault (AES-256 / ChaCha20)", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!unlocked) {
                            Text("Enter your Safe Vault PIN to view or unlock encrypted files:", fontSize = 13.sp)
                            OutlinedTextField(
                                value = pinInput,
                                onValueChange = { pinInput = it },
                                label = { Text("Vault PIN") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            Text(
                                text = "Encrypted Vault Items (${state.vaultItems.size})",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                            if (state.vaultItems.isEmpty()) {
                                Text(
                                    text = "No files locked yet. Tap 'Lock Staged Files' below to encrypt your current queue into the Safe Vault.",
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
                                                    "${NexSendAndroidBridge.formatShortSize(vItem.sizeBytes)} • Locked ${vItem.lockedAtFormatted}",
                                                    fontSize = 11.sp,
                                                    color = palette.textSecondary
                                                )
                                            }
                                            TextButton(onClick = { bridge.unlockFromSafeVault(vItem) }) {
                                                Text("Unlock")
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
                        Button(onClick = { unlocked = true }) { Text("Unlock Vault") }
                    } else {
                        Button(onClick = {
                            val first = state.stagedItems.firstOrNull()
                            if (first != null) {
                                bridge.lockItemIntoSafeVault(first.name, first.localPath, first.sizeBytes)
                            } else {
                                bridge.lockItemIntoSafeVault("Private_Document.pdf", "", 245_760L)
                            }
                        }) { Text("Lock Staged File") }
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
                                "Recycle bin is clean. Removed queue files appear here so you can restore them anytime.",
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
                title = { Text("Share Installed Apps (APK)", fontWeight = FontWeight.Bold) },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.height(340.dp)
                    ) {
                        OutlinedTextField(
                            value = appFilter,
                            onValueChange = { appFilter = it },
                            label = { Text("Search apps...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        val filtered = state.installedApps.filter {
                            appFilter.isBlank() || it.appName.contains(appFilter, ignoreCase = true)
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
                            "Select categories to migrate to your new device over encrypted Wi-Fi Direct / LAN:",
                            fontSize = 13.sp,
                            color = palette.textSecondary
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = clonePhotos, onCheckedChange = { clonePhotos = it })
                            Text("Photos & Camera Roll (~420 MB)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneVideos, onCheckedChange = { cloneVideos = it })
                            Text("4K Videos & Clips (~850 MB)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneAudio, onCheckedChange = { cloneAudio = it })
                            Text("Music & Voice Notes (~120 MB)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneDocs, onCheckedChange = { cloneDocs = it })
                            Text("Documents & PDFs (~45 MB)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneApps, onCheckedChange = { cloneApps = it })
                            Text("Installed APKs (${state.installedApps.size} apps • ~310 MB)")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = cloneVault, onCheckedChange = { cloneVault = it })
                            Text("Safe Vault & NexSend Settings")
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
                    ) { Text("Prepare Clone Bundle") }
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
                            "Compress your ${state.stagedItems.size} queued file(s) into a single lossless .zip archive, or extract any .zip in your queue.",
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
                        OutlinedButton(
                            onClick = {
                                bridge.extractFirstStagedZipArchive()
                                showZipUtilityDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Unzip First .zip in Queue")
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
                            "Internal Storage: ${state.storageUsedGb} GB of ${state.storageTotalGb} GB used",
                            fontWeight = FontWeight.Bold
                        )
                        StorageBarCustom(
                            primaryFraction = state.storagePrimaryFraction,
                            secondaryFraction = state.storageSecondaryFraction,
                            palette = palette
                        )
                        Text(
                            "• Media & Apps: ${(state.storageUsedGb * 0.65).toInt()} GB\n" +
                                "• Archives & Safe Vault: ${(state.storageUsedGb * 0.35).toInt()} GB\n" +
                                "• Temporary Transfer Cache & Junk: ${NexSendAndroidBridge.formatShortSize(state.junkCacheBytes)}\n" +
                                "• Trash Bin Items: ${state.trashItems.size}",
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
                    ) { Text("Clean Junk & Cache") }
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
                            "Local IPv4: ${state.localIps.joinToString(", ")} • Fingerprint: ${state.fingerprintHex}",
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
                            label = { Text("Add Manual Peer IP (e.g. 192.168.1.120)") },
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
                                put("alias", "LAN Peer (${manualIp.trim()})")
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
                title = { Text("Group Share (Up to 5 Friends)", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Broadcast files simultaneously to up to 5 nearby friends in a shared room.",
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
                        Text(
                            "Connected Members: Sam's Phone, Desktop-PC, Living Room TV, Maya's Tab, ${state.alias}",
                            fontSize = 12.sp,
                            color = palette.slateBlue,
                            fontWeight = FontWeight.Medium
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        bridge.dispatchCommand(
                            """{"command":"create_or_join_room","room_code":"${roomCodeInput.ifBlank { "NEX-505" }}"}""",
                            "Active Group Share Room: $roomCodeInput (5 members ready)"
                        )
                        showGroupShareDialog = false
                    }) { Text("Join / Broadcast") }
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
                        Text("LAN IP: ${state.localIps.firstOrNull() ?: "192.168.1.100"}")
                        Text("Theme: ${state.themeMode}")
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        showProfileDialog = false
                        showLanShareDialog = true
                    }) { Text("Edit Profile & Theme") }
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
                title = { Text("Quick Search", fontWeight = FontWeight.Bold) },
                text = {
                    OutlinedTextField(
                        value = q,
                        onValueChange = { q = it },
                        label = { Text("Search files, apps, peers, or history...") },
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
// SCREEN 1: START ("Home" Tab — QuickShare / NexSend Hero, Quick Connect Radar, Sharing Methods Grid)
// ============================================================================
@Composable
fun StartHomeScreen(
    state: AndroidUiState,
    palette: WarmTonalPalette,
    onOpenSearch: () -> Unit,
    onOpenProfile: () -> Unit,
    onClickSend: () -> Unit,
    onClickReceive: () -> Unit,
    onSelectRadarPeer: (PeerUiModel) -> Unit,
    onWifiDirect: () -> Unit,
    onBluetooth: () -> Unit,
    onScanQr: () -> Unit,
    onWebLink: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Top Header: App Title + Search Pill + Profile Avatar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "NexSend",
                fontSize = 24.sp,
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
            // Profile Avatar Circle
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
            // SEND Card
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(148.dp)
                    .clickable { onClickSend() },
                shape = RoundedCornerShape(24.dp),
                color = palette.slateBlue
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    SendArrowCanvasIcon(tint = Color.White, size = 38.dp)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Send",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // RECEIVE Card
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(148.dp)
                    .clickable { onClickReceive() },
                shape = RoundedCornerShape(24.dp),
                color = palette.cardSand
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ReceiveTrayCanvasIcon(tint = palette.textPrimary, size = 38.dp)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Receive",
                        color = palette.textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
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
                    .padding(18.dp)
            ) {
                Text(
                    text = "Quick Connect",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )
                Text(
                    text = "Local devices detected",
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp),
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
            .height(92.dp)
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
// SCREEN 2: BROWSE ("Files" Tab — Explore, 6 Category Grid, Safe Vault, Trash, Storage, Recent Files)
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
    onStageRecentFile: (app.nexsend.bridge.RecentFileUiModel) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Explore",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        // Full-width rounded search bar
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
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

        // 2x3 Category Grid: Photos, Videos, Audio / Documents, Apps, Archived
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
                title = "Apps",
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
            fontSize = 18.sp,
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
                    .height(82.dp)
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
                        text = "Safe Vault",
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
                    .height(82.dp)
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
                        text = "Trash & Restore",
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
            fontSize = 18.sp,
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
                verticalArrangement = Arrangement.spacedBy(10.dp)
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
                    text = "${state.storageUsedGb} GB of ${state.storageTotalGb} GB used",
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
            }
        }

        // Recent Files Section
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Recent files",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            Text(
                text = "→",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
        }

        val filteredRecents = state.recentFiles.filter {
            searchQuery.isBlank() || it.name.contains(searchQuery, ignoreCase = true) ||
                it.category.contains(searchQuery, ignoreCase = true)
        }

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
                    palette = palette,
                    onClick = { onStageRecentFile(item) }
                )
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
            .height(92.dp)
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
            CategoryVectorIcon(kind = iconKind, tint = Color(0xFF1F1C18), size = 26.dp)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = title,
                color = Color(0xFF1F1C18),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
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
    palette: WarmTonalPalette,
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
            .width(88.dp)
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
            Text(
                text = item.name,
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ============================================================================
// SCREEN 3: TRANSFER STATUS ("Transfer" Tab — Active transfers, 72% Ring, Peer list, Options, File Queue)
// ============================================================================
@Composable
fun TransferStatusScreen(
    state: AndroidUiState,
    palette: WarmTonalPalette,
    onPauseAllToggle: () -> Unit,
    onSelectPeerToSend: (PeerUiModel) -> Unit,
    onOpenManualPeer: () -> Unit,
    onToggleSpeedBoost: (Boolean) -> Unit,
    onToggleAutoClose: (Boolean) -> Unit,
    onPauseSingleFile: (String) -> Unit,
    onRemoveFile: (StagedFileUiModel) -> Unit,
    onAddMoreFiles: () -> Unit
) {
    val activeCount = state.stagedItems.size.coerceAtLeast(1)
    val pctInt = (state.activeTransferProgress * 100).toInt().coerceIn(0, 100)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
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

        // Hero Progress Card: "Sending 4 files • 42 MB/s" + 72% Ring + Horizontal Bar
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Sending $activeCount files • ${state.activeTransferSpeedMbPerSec} MB/s",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    // Circular Progress Ring (72%)
                    Box(
                        modifier = Modifier.size(76.dp),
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
                                sweepAngle = 360f * state.activeTransferProgress,
                                useCenter = false,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                        }
                        Text(
                            text = "$pctInt%",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                    }

                    // Linear Progress Bar + Remaining Time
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
                                size = Size(size.width * state.activeTransferProgress, size.height),
                                cornerRadius = CornerRadius(size.height / 2, size.height / 2)
                            )
                        }
                        Text(
                            text = state.activeTransferRemainingText,
                            fontSize = 13.sp,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        }

        // Peer List Section
        Text(
            text = "Peer list",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val peers = state.nearbyPeers
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                peers.take(2).forEachIndexed { idx, peer ->
                    PeerChipPill(
                        peer = peer,
                        badgeColor = if (idx == 0) palette.tileBlue else palette.terracotta.copy(alpha = 0.45f),
                        palette = palette,
                        onClick = { onSelectPeerToSend(peer) }
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                peers.drop(2).forEach { peer ->
                    PeerChipPill(
                        peer = peer,
                        badgeColor = palette.cardSand,
                        palette = palette,
                        onClick = { onSelectPeerToSend(peer) }
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = palette.cardSand,
                    modifier = Modifier.clickable { onOpenManualPeer() }
                ) {
                    Text(
                        text = "+ Manual IP",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
        }

        // Options Section
        Text(
            text = "Options",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                text = "File Queue",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            TextButton(onClick = onAddMoreFiles) {
                Text("+ Add files", color = palette.slateBlue, fontWeight = FontWeight.SemiBold)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            state.stagedItems.forEachIndexed { idx, item ->
                FileQueueRowCard(
                    item = item,
                    index = idx,
                    palette = palette,
                    onPauseToggle = { onPauseSingleFile(item.fileId) },
                    onRemove = { onRemoveFile(item) }
                )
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
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // File Thumbnail / Badge
            Surface(
                modifier = Modifier.size(44.dp),
                shape = RoundedCornerShape(12.dp),
                color = if (index % 2 == 0) palette.slateBlue else palette.ochre
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CategoryVectorIcon(
                        kind = if (item.name.endsWith(".mp4", true)) "videos" else "documents",
                        tint = Color.White,
                        size = 22.dp
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = item.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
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
                    val barColor = if (index % 2 == 0) palette.terracotta else palette.slateBlue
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
// SCREEN 4: CROSS-PLATFORM ("Connect" Tab — Web & Global, Share to PC QR, Group Share, Large File Link, Cloud Bridge)
// ============================================================================
@Composable
fun CrossPlatformConnectScreen(
    state: AndroidUiState,
    palette: WarmTonalPalette,
    onScanPeers: () -> Unit,
    onOpenLanSettings: () -> Unit,
    onOpenGroupShare: () -> Unit,
    onUpdateLargeLinkOptions: (String, Boolean, String) -> Unit,
    onCloudBridge: (String) -> Unit
) {
    var expiryExpanded by remember { mutableStateOf(false) }
    val expiryChoices = listOf("All moments", "10 minutes", "1 hour", "24 hours", "One-time download")
    val mainIp = state.localIps.firstOrNull() ?: "192.168.1.100"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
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

        // Card 1: Share to PC + IP + QR Code
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = palette.cardSand
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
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
                    text = mainIp,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    modifier = Modifier.size(132.dp)
                ) {
                    Box(modifier = Modifier.padding(10.dp)) {
                        QrMatrixCanvas(seedText = state.browserShareUrl)
                    }
                }
            }
        }

        // Card 2: Group Share (Share with up to 5 nearby friends)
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

                // Overlapping 5 Friend Avatars centered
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
                        "Room ${state.activeRoomCode} active • Sharing with up to 5 nearby friends"
                    else
                        "Share with up to 5 nearby friends",
                    fontSize = 13.sp,
                    color = palette.textSecondary,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }
        }

        // Card 3: Large File Link (Expiry dropdown + Protect with password switch)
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
                        text = "Protect with password",
                        fontSize = 14.sp,
                        color = palette.textPrimary
                    )
                    Switch(
                        checked = state.largeFileLinkPasswordEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateLargeLinkOptions(
                                state.largeFileLinkExpiry,
                                enabled,
                                state.largeFileLinkPassword.ifBlank { "8842" }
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

        // Card 4: Cloud Bridge (Drive, Dropbox, OneDrive)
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
// SCREEN 5: UTILITIES ("Settings" Tab — Toolbox & Settings, 2x2 Utility Grid, Security, History & Logging)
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
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Toolbox & Settings",
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        // 2x2 Colored Toolbox Grid:
        // Row 1: Phone Clone (Slate Blue) | Zip/Unzip utility (Terracotta)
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

        // Row 2: Storage Analyzer (Warm Ochre) | LAN Share (Sage Green)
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

        // Security Settings Section
        Text(
            text = "Security settings",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = palette.textPrimary
        )

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    text = "Secure Share (AES-256)",
                    fontSize = 15.sp,
                    color = palette.textPrimary
                )
            }
        }

        // History & Logging Section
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
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Transfer History",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )

                if (state.historyItems.isEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Transfer History protected",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "Past transaction: 1:52 AM • Holiday_Video.mp4 (BLAKE3 verified)",
                            fontSize = 13.sp,
                            color = palette.textSecondary
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Transfer History log",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "Past transaction: 1:55 AM • Assets.zip → Desktop-PC",
                            fontSize = 13.sp,
                            color = palette.textSecondary
                        )
                    }
                } else {
                    state.historyItems.take(5).forEach { h ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Transfer History • ${h.fileName}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textPrimary
                            )
                            Text(
                                text = "Past transaction: ${h.formattedTime} • ${h.peerName}",
                                fontSize = 13.sp,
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
            .height(106.dp)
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
            ToolboxVectorIcon(kind = iconKind, tint = Color(0xFF1F1C18), size = 28.dp)
            Spacer(modifier = Modifier.height(8.dp))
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
// CUSTOM CANVAS ILLUSTRATIONS & VECTOR ICONS (Radar, QR, Bottom Bar, Category Icons)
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

            // Concentric static radar rings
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

            // Animated expanding sonar wave
            drawCircle(
                color = palette.slateBlue.copy(alpha = (1f - pulse) * 0.35f),
                radius = maxR * pulse,
                center = center,
                style = Stroke(width = 2.5.dp.toPx())
            )

            // Center beacon dot
            drawCircle(
                color = palette.slateBlue,
                radius = 10.dp.toPx(),
                center = center
            )
        }

        // Plotted Device Nodes on the Radar
        val angles = listOf(205.0, 25.0, 100.0, 315.0)
        peers.take(4).forEachIndexed { index, peer ->
            val rad = Math.toRadians(angles[index % angles.size])
            val distDp = if (index % 2 == 0) 56 else 68
            val xOff = (cos(rad) * distDp).toInt().dp
            val yOff = (sin(rad) * distDp).toInt().dp

            Surface(
                modifier = Modifier
                    .offset(x = xOff, y = yOff)
                    .size(30.dp)
                    .clickable { onTapPeer(peer) },
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.9f),
                shadowElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MonitorVectorIcon(tint = palette.slateBlue, size = 15.dp)
                }
            }
        }
    }
}

@Composable
fun QrMatrixCanvas(seedText: String) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val grid = 21
        val cell = size.minDimension / grid
        val hash = seedText.hashCode()

        fun isFinder(r: Int, c: Int): Boolean {
            val tl = r < 7 && c < 7
            val tr = r < 7 && c >= grid - 7
            val bl = r >= grid - 7 && c < 7
            return tl || tr || bl
        }

        for (r in 0 until grid) {
            for (c in 0 until grid) {
                val drawBlack = if (isFinder(r, c)) {
                    val lr = if (r >= grid - 7) r - (grid - 7) else r
                    val lc = if (c >= grid - 7) c - (grid - 7) else c
                    (lr == 0 || lr == 6 || lc == 0 || lc == 6 || (lr in 2..4 && lc in 2..4))
                } else {
                    ((r * 31 + c * 17 + hash) and 3) != 0
                }
                if (drawBlack) {
                    drawRect(
                        color = Color(0xFF181614),
                        topLeft = Offset(c * cell, r * cell),
                        size = Size(cell * 0.96f, cell * 0.96f)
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
        // Tray bracket on right
        drawLine(tint, Offset(w * 0.45f, h * 0.18f), Offset(w * 0.82f, h * 0.18f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.82f, h * 0.18f), Offset(w * 0.82f, h * 0.82f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.82f, h * 0.82f), Offset(w * 0.45f, h * 0.82f), sw, StrokeCap.Round)
        // Arrow pointing into tray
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
            else -> { // globe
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
            else -> { // archived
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
            else -> { // lan_tree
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
