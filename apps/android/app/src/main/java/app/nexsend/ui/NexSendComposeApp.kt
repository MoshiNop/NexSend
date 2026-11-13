package app.nexsend.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.PeerUiModel

private val NexSendDarkScheme = darkColorScheme(
    primary = Color(0xFF4FD8EB),
    onPrimary = Color(0xFF00363D),
    primaryContainer = Color(0xFF004F58),
    onPrimaryContainer = Color(0xFF97F0FF),
    secondary = Color(0xFFB1CBD0),
    surface = Color(0xFF0E1415),
    onSurface = Color(0xFFDEE3E5),
    surfaceVariant = Color(0xFF1A2122),
    onSurfaceVariant = Color(0xFFBFC8CA)
)

private val NexSendAmoledScheme = darkColorScheme(
    primary = Color(0xFF4FD8EB),
    onPrimary = Color(0xFF00363D),
    primaryContainer = Color(0xFF004F58),
    onPrimaryContainer = Color(0xFF97F0FF),
    secondary = Color(0xFFB1CBD0),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF101415),
    onSurfaceVariant = Color(0xFFCFD8DC)
)

private val NexSendLightScheme = lightColorScheme(
    primary = Color(0xFF006874),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF97F0FF),
    onPrimaryContainer = Color(0xFF001F24),
    secondary = Color(0xFF4A6267),
    surface = Color(0xFFF5FAFB),
    onSurface = Color(0xFF171D1E),
    surfaceVariant = Color(0xFFE7EFF0),
    onSurfaceVariant = Color(0xFF3F484A)
)

@Composable
fun NexSendComposeRoot(
    state: AndroidUiState,
    onPickFiles: () -> Unit,
    onPickMedia: () -> Unit,
    onPasteClipboard: () -> Unit,
    onStageText: (String) -> Unit,
    onStageApk: () -> Unit,
    onScanNetwork: () -> Unit,
    onSendToPeer: (PeerUiModel) -> Unit,
    onDispatchCommand: (String, String?) -> Unit,
    onDismissToast: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    var showServerInfoDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showAliasDialog by remember { mutableStateOf(false) }
    var showTextDialog by remember { mutableStateOf(false) }
    var showManualPeerDialog by remember { mutableStateOf(false) }
    var showTroubleshootDialog by remember { mutableStateOf(false) }
    var showFavoritesOnly by remember { mutableStateOf(false) }

    // Editable Settings Drafts
    var aliasDraft by remember(state.alias) { mutableStateOf(state.alias) }
    var textDraft by remember { mutableStateOf("") }
    var manualIpDraft by remember {
        mutableStateOf(state.localIps.firstOrNull()?.substringBeforeLast('.', "192.168.1") + ".")
    }
    var manualPortDraft by remember(state.transferPort) { mutableStateOf(state.transferPort.toString()) }
    var manualAliasDraft by remember { mutableStateOf("") }
    var manualFavDraft by remember { mutableStateOf(true) }

    var netMulticastDraft by remember(state.multicastAddress) { mutableStateOf(state.multicastAddress) }
    var netDiscPortDraft by remember(state.discoveryPort) { mutableStateOf(state.discoveryPort.toString()) }
    var netTxPortDraft by remember(state.transferPort) { mutableStateOf(state.transferPort.toString()) }
    var netWebPortDraft by remember(state.browserSharePort) { mutableStateOf(state.browserSharePort.toString()) }
    var netIgnoreVpnDraft by remember(state.ignoreVpn) { mutableStateOf(state.ignoreVpn) }
    var netEncryptDraft by remember(state.encryptionEnabled) { mutableStateOf(state.encryptionEnabled) }
    var roomCodeDraft by remember { mutableStateOf(state.activeRoomCode ?: "TEAM-42") }
    var pinDraft by remember(state.browserSharePin) { mutableStateOf(state.browserSharePin) }

    val systemDark = isSystemInDarkTheme()
    val colorScheme = when (state.themeMode) {
        "Dark" -> NexSendDarkScheme
        "Amoled" -> NexSendAmoledScheme
        "Light" -> NexSendLightScheme
        else -> if (systemDark) NexSendDarkScheme else NexSendLightScheme
    }

    MaterialTheme(colorScheme = colorScheme) {
        Scaffold(
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    val tabs = listOf(
                        Triple("Receive", "◉", 0),
                        Triple("Send", "⬆", 1),
                        Triple("Rooms & Web", "⇄", 2),
                        Triple("Settings", "⚙", 3)
                    )
                    tabs.forEach { (title, symbol, idx) ->
                        NavigationBarItem(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            icon = {
                                Text(
                                    text = symbol,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            label = { Text(title, fontWeight = FontWeight.SemiBold) }
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(innerPadding)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Top App Bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "N",
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 18.sp
                                )
                            }
                            Column {
                                Text(
                                    "NexSend",
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    "${state.localIps.firstOrNull() ?: "127.0.0.1"}:${state.transferPort}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilledTonalButton(
                                onClick = { showHistoryDialog = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("History (${state.historyItems.size})", fontSize = 12.sp)
                            }
                            FilledTonalButton(
                                onClick = { showServerInfoDialog = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("Info (i)", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    val nextTheme = when (state.themeMode) {
                                        "System" -> "Dark"
                                        "Dark" -> "Amoled"
                                        "Amoled" -> "Light"
                                        else -> "System"
                                    }
                                    onDispatchCommand(
                                        """{"command":"set_theme_preference","theme":"$nextTheme"}""",
                                        "Theme: $nextTheme"
                                    )
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(state.themeMode, fontSize = 12.sp)
                            }
                        }
                    }

                    when (selectedTab) {
                        // ====================================================
                        // TAB 0: RECEIVE (LocalSend Standby Hub)
                        // ====================================================
                        0 -> {
                            Card(
                                shape = RoundedCornerShape(24.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    // Animated Concentric Sonar Radar
                                    SonarRadarEmblem(
                                        active = state.serverRunning && state.visibilityMode != "Hidden",
                                        primaryColor = MaterialTheme.colorScheme.primary,
                                        onPrimaryColor = MaterialTheme.colorScheme.onPrimary
                                    )

                                    Text(
                                        text = state.alias,
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        textAlign = TextAlign.Center
                                    )

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                text = "#${state.deviceId.takeLast(4)}",
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.sp,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.surface
                                        ) {
                                            Text(
                                                text = state.deviceModel,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                                fontSize = 12.sp
                                            )
                                        }
                                    }

                                    // Alias Quick Actions (Randomize & Edit)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                onDispatchCommand(
                                                    """{"command":"generate_random_alias"}""",
                                                    "Generated new alias"
                                                )
                                            }
                                        ) {
                                            Text("Random Alias")
                                        }
                                        OutlinedButton(onClick = { showAliasDialog = true }) {
                                            Text("Rename")
                                        }
                                    }
                                }
                            }

                            // Quick Save Segmented Card (Off / Favorites / On)
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        "Quick Save (Auto-Accept)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf(
                                            "Off" to "Ask Every Time",
                                            "Favorites" to "Favorites Only",
                                            "On" to "Everyone"
                                        ).forEach { (modeKey, label) ->
                                            val selected = state.quickSaveMode == modeKey
                                            FilterChip(
                                                selected = selected,
                                                onClick = {
                                                    onDispatchCommand(
                                                        """{"command":"set_quick_save_mode","mode":"$modeKey"}""",
                                                        "Quick Save: $label"
                                                    )
                                                },
                                                label = { Text(label, fontSize = 12.sp) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }

                            // Live Network & Visibility Control Card
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                if (state.serverRunning) "Server Online" else "Server Stopped",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 16.sp
                                            )
                                            Text(
                                                "IP: ${state.localIps.joinToString(", ")} • Port ${state.transferPort}",
                                                fontSize = 12.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = state.serverRunning,
                                            onCheckedChange = { running ->
                                                onDispatchCommand(
                                                    """{"command":"set_server_running","running":$running}""",
                                                    if (running) "Server started" else "Server stopped"
                                                )
                                            }
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf("Everyone", "ContactsOnly", "Hidden").forEach { mode ->
                                            FilterChip(
                                                selected = state.visibilityMode == mode,
                                                onClick = {
                                                    onDispatchCommand(
                                                        """{"command":"set_visibility_mode","mode":"$mode"}""",
                                                        "Visibility: $mode"
                                                    )
                                                },
                                                label = { Text(mode, fontSize = 12.sp) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // ====================================================
                        // TAB 1: SEND (LocalSend Selection + Nearby Radar)
                        // ====================================================
                        1 -> {
                            // 1. Selection Section (File, Media, Text, App APK, Clipboard)
                            Text(
                                "Selection",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SelectionTile(
                                    title = "File",
                                    subtitle = "Any document",
                                    symbol = "📄",
                                    modifier = Modifier.weight(1f),
                                    onClick = onPickFiles
                                )
                                SelectionTile(
                                    title = "Media",
                                    subtitle = "Photos & video",
                                    symbol = "🖼",
                                    modifier = Modifier.weight(1f),
                                    onClick = onPickMedia
                                )
                                SelectionTile(
                                    title = "Text",
                                    subtitle = "Note or URL",
                                    symbol = "✎",
                                    modifier = Modifier.weight(1f),
                                    onClick = { showTextDialog = true }
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SelectionTile(
                                    title = "Clipboard",
                                    subtitle = "Paste instant",
                                    symbol = "📋",
                                    modifier = Modifier.weight(1f),
                                    onClick = onPasteClipboard
                                )
                                SelectionTile(
                                    title = "App (APK)",
                                    subtitle = "Share NexSend",
                                    symbol = "📦",
                                    modifier = Modifier.weight(1f),
                                    onClick = onStageApk
                                )
                            }

                            // 2. Staged Items Tray
                            AnimatedVisibility(visible = state.stagedItems.isNotEmpty()) {
                                Card(
                                    shape = RoundedCornerShape(20.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val totalBytes = state.stagedItems.sumOf { it.sizeBytes }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column {
                                                Text(
                                                    "${state.stagedItems.size} item(s) selected",
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                                Text(
                                                    "Total size: ${formatBytes(totalBytes)}",
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                            }
                                            TextButton(
                                                onClick = {
                                                    onDispatchCommand(
                                                        """{"command":"clear_staged_items"}""",
                                                        "Cleared selection"
                                                    )
                                                }
                                            ) {
                                                Text(
                                                    "Clear All",
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }

                                        state.stagedItems.forEach { item ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(MaterialTheme.colorScheme.surface)
                                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        item.name,
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 13.sp,
                                                        maxLines = 1
                                                    )
                                                    Text(
                                                        "${formatBytes(item.sizeBytes)} • ${item.kind}",
                                                        fontSize = 11.sp,
                                                        fontFamily = FontFamily.Monospace
                                                    )
                                                }
                                                TextButton(
                                                    onClick = {
                                                        onDispatchCommand(
                                                            """{"command":"remove_staged_item","file_id":"${item.fileId}"}""",
                                                            null
                                                        )
                                                    }
                                                ) {
                                                    Text("✕")
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // 3. Send Mode Selector (Single, Multiple, Share via Link)
                            Card(
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        "Send Mode",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        listOf(
                                            "SingleRecipient" to "Single",
                                            "MultipleRecipients" to "Multi-Cast",
                                            "ShareViaLink" to "Web Link"
                                        ).forEach { (modeKey, label) ->
                                            FilterChip(
                                                selected = state.sendMode == modeKey,
                                                onClick = {
                                                    onDispatchCommand(
                                                        """{"command":"set_send_mode","mode":"$modeKey"}""",
                                                        "Send Mode: $label"
                                                    )
                                                },
                                                label = { Text(label, fontSize = 12.sp) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }

                                    if (state.sendMode == "ShareViaLink") {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 8.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            QrMatrixCanvas(payload = state.browserShareUrl)
                                            Text(
                                                state.browserShareUrl,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                "Open this URL in any browser on the same Wi-Fi to download",
                                                fontSize = 12.sp,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    }
                                }
                            }

                            // 4. Nearby Devices Header + Action Toolbar (Scan, Manual IP, Favorites, Troubleshoot)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (state.isScanning) "Scanning Subnet..."
                                    else "Nearby Devices (${state.nearbyPeers.size})",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilledTonalButton(
                                        onClick = onScanNetwork,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Text(if (state.isScanning) "..." else "↻ Scan", fontSize = 12.sp)
                                    }
                                    FilledTonalButton(
                                        onClick = { showManualPeerDialog = true },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Text("+ IP / Code", fontSize = 12.sp)
                                    }
                                    OutlinedButton(
                                        onClick = { showFavoritesOnly = !showFavoritesOnly },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text(if (showFavoritesOnly) "★ All" else "★ Fav", fontSize = 12.sp)
                                    }
                                }
                            }

                            val displayedPeers = if (showFavoritesOnly) {
                                state.nearbyPeers.filter { it.isFavorite }
                            } else {
                                state.nearbyPeers
                            }

                            if (displayedPeers.isEmpty()) {
                                Card(
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(18.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            "No other NexSend devices detected on ${state.localIps.firstOrNull() ?: "Wi-Fi"} yet.",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp
                                        )
                                        Text(
                                            "Make sure both devices are on the same Wi-Fi or Hotspot, or add a peer directly by IP address.",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = { showManualPeerDialog = true }) {
                                                Text("Add Peer by IP / Port")
                                            }
                                            OutlinedButton(onClick = { showTroubleshootDialog = true }) {
                                                Text("Troubleshoot")
                                            }
                                        }
                                    }
                                }
                            } else {
                                displayedPeers.forEach { peer ->
                                    Card(
                                        shape = RoundedCornerShape(18.dp),
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onSendToPeer(peer) }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(16.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        peer.displayName,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 16.sp
                                                    )
                                                    Text(
                                                        if (peer.isFavorite) "★" else "☆",
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.clickable {
                                                            onDispatchCommand(
                                                                """{"command":"set_peer_favorite","device_id":"${peer.deviceId}","is_favorite":${!peer.isFavorite}}""",
                                                                if (!peer.isFavorite) "Pinned to Favorites" else "Removed from Favorites"
                                                            )
                                                        }
                                                    )
                                                }
                                                Text(
                                                    "${peer.platform} • ${peer.ipPort} • ${peer.transportLabel}",
                                                    fontSize = 12.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Button(onClick = { onSendToPeer(peer) }) {
                                                Text("Send")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // ====================================================
                        // TAB 2: ROOMS, BROWSER SHARE & HOTSPOT
                        // ====================================================
                        2 -> {
                            // 1. PairDrop-style Public / Local Room
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        "PairDrop-Style Shared Rooms",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 17.sp
                                    )
                                    Text(
                                        "Join a shared 5/6-character room code to discover and drop files to everyone in the room.",
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    OutlinedTextField(
                                        value = roomCodeDraft,
                                        onValueChange = { roomCodeDraft = it.uppercase() },
                                        label = { Text("Room Code (e.g. TEAM-42)") },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = {
                                                onDispatchCommand(
                                                    """{"command":"create_or_join_room","room_code":"$roomCodeDraft"}""",
                                                    "Joined room $roomCodeDraft"
                                                )
                                            }
                                        ) {
                                            Text(
                                                if (state.activeRoomCode != null)
                                                    "Active: ${state.activeRoomCode} (${state.roomMemberCount} members)"
                                                else "Create / Join Room"
                                            )
                                        }
                                        if (state.activeRoomCode != null) {
                                            OutlinedButton(
                                                onClick = {
                                                    onDispatchCommand(
                                                        """{"command":"leave_room"}""",
                                                        "Left room"
                                                    )
                                                }
                                            ) {
                                                Text("Leave")
                                            }
                                        }
                                    }
                                }
                            }

                            // 2. Embedded Browser Share Server & QR Code
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                "Web Browser Share Portal",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 17.sp
                                            )
                                            Text(
                                                "Zero install for iOS, macOS, Windows, Linux",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = state.browserShareRunning,
                                            onCheckedChange = { run ->
                                                val st = if (run) "Running" else "Paused"
                                                onDispatchCommand(
                                                    """{"command":"set_browser_share_status","status":"$st"}""",
                                                    "Browser Share: $st"
                                                )
                                            }
                                        )
                                    }

                                    QrMatrixCanvas(payload = state.browserShareUrl)

                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = state.browserShareUrl,
                                            modifier = Modifier.padding(12.dp),
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            textAlign = TextAlign.Center,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = pinDraft,
                                            onValueChange = { pinDraft = it },
                                            label = { Text("Optional Session PIN") },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true
                                        )
                                        Button(
                                            onClick = {
                                                val pinVal = if (pinDraft.isBlank()) "null" else "\"${pinDraft.trim()}\""
                                                onDispatchCommand(
                                                    """{"command":"set_browser_share_pin","pin":$pinVal}""",
                                                    if (pinDraft.isBlank()) "Cleared Browser PIN" else "Set Browser PIN"
                                                )
                                            }
                                        ) {
                                            Text("Save PIN")
                                        }
                                    }
                                }
                            }

                            // 3. Guided Wi-Fi Hotspot
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                "Guided Wi-Fi Hotspot Mode",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 17.sp
                                            )
                                            Text(
                                                "Direct high-speed Wi-Fi when no router is available",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = state.hotspotActive,
                                            onCheckedChange = { enable ->
                                                val cmd = if (enable) "start_guided_hotspot" else "stop_guided_hotspot"
                                                onDispatchCommand(
                                                    """{"command":"$cmd"}""",
                                                    if (enable) "Hotspot active" else "Hotspot stopped"
                                                )
                                            }
                                        )
                                    }
                                    if (state.hotspotActive) {
                                        Text(
                                            "SSID: ${state.hotspotSsid}  •  Passphrase: ${state.hotspotPass}",
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }

                        // ====================================================
                        // TAB 3: SETTINGS (Complete Network, Receive & Security)
                        // ====================================================
                        else -> {
                            // 1. General & Appearance
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        "General & Appearance",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 17.sp
                                    )
                                    Text("Theme Mode", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        listOf("System", "Dark", "Amoled", "Light").forEach { mode ->
                                            FilterChip(
                                                selected = state.themeMode == mode,
                                                onClick = {
                                                    onDispatchCommand(
                                                        """{"command":"set_theme_preference","theme":"$mode"}""",
                                                        "Theme: $mode"
                                                    )
                                                },
                                                label = { Text(mode, fontSize = 12.sp) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }

                            // 2. Network & Discovery Customization
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        "Network & Discovery Configuration",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 17.sp
                                    )
                                    OutlinedTextField(
                                        value = aliasDraft,
                                        onValueChange = { aliasDraft = it },
                                        label = { Text("Device Alias") },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = {
                                                onDispatchCommand(
                                                    """{"command":"set_device_alias","alias":"${aliasDraft.trim()}"}""",
                                                    "Saved alias: ${aliasDraft.trim()}"
                                                )
                                            }
                                        ) {
                                            Text("Save Alias")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                onDispatchCommand(
                                                    """{"command":"generate_random_alias"}""",
                                                    "Generated random alias"
                                                )
                                            }
                                        ) {
                                            Text("Randomize")
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = netTxPortDraft,
                                            onValueChange = { netTxPortDraft = it },
                                            label = { Text("Transfer TCP Port") },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true
                                        )
                                        OutlinedTextField(
                                            value = netDiscPortDraft,
                                            onValueChange = { netDiscPortDraft = it },
                                            label = { Text("Discovery UDP Port") },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = netMulticastDraft,
                                            onValueChange = { netMulticastDraft = it },
                                            label = { Text("Multicast Group") },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true
                                        )
                                        OutlinedTextField(
                                            value = netWebPortDraft,
                                            onValueChange = { netWebPortDraft = it },
                                            label = { Text("Web Share Port") },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Ignore Virtual & VPN Interfaces", fontWeight = FontWeight.SemiBold)
                                            Text(
                                                "Bypass tun0, wg0, docker0 for LAN broadcast",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = netIgnoreVpnDraft,
                                            onCheckedChange = { netIgnoreVpnDraft = it }
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("End-to-End Encryption", fontWeight = FontWeight.SemiBold)
                                            Text(
                                                "X25519 + Ed25519 + ChaCha20-Poly1305 AEAD",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = netEncryptDraft,
                                            onCheckedChange = { netEncryptDraft = it }
                                        )
                                    }

                                    Button(
                                        onClick = {
                                            val dp = netDiscPortDraft.toIntOrNull() ?: 53318
                                            val tp = netTxPortDraft.toIntOrNull() ?: 53319
                                            val wp = netWebPortDraft.toIntOrNull() ?: 53320
                                            onDispatchCommand(
                                                """{"command":"update_network_config","multicast_address":"${netMulticastDraft.trim()}","discovery_port":$dp,"transfer_port":$tp,"browser_share_port":$wp,"ignore_vpn":$netIgnoreVpnDraft,"encryption_enabled":$netEncryptDraft}""",
                                                "Applied network configuration"
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Apply Network Configuration")
                                    }
                                }
                            }

                            // 3. Cryptographic Identity & Certificate Management
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        "Security & Cryptographic Identity",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 17.sp
                                    )
                                    Text(
                                        "Device ID: ${state.deviceId}\nPublic Key Fingerprint: ${state.fingerprintHex}",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            onDispatchCommand(
                                                """{"command":"regenerate_identity"}""",
                                                "Regenerated Ed25519 security key"
                                            )
                                        }
                                    ) {
                                        Text("Regenerate Security Identity Key")
                                    }
                                }
                            }
                        }
                    }
                }

                // Floating Toast Banner
                state.statusToast?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp)
                            .clickable { onDismissToast() }
                    ) {
                        Text(
                            text = msg,
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }

        // ====================================================================
        // DIALOGS: Server Info, History, Rename Alias, Send Text, Manual Peer, Troubleshoot
        // ====================================================================
        if (showServerInfoDialog) {
            AlertDialog(
                onDismissRequest = { showServerInfoDialog = false },
                title = { Text("Server & Network Info") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Alias: ${state.alias}", fontWeight = FontWeight.Bold)
                        Text("Device ID: ${state.deviceId}", fontFamily = FontFamily.Monospace)
                        Text("Fingerprint: ${state.fingerprintHex}", fontFamily = FontFamily.Monospace)
                        Text("IPv4 Addresses: ${state.localIps.joinToString(", ")}", fontFamily = FontFamily.Monospace)
                        Text("Transfer TCP Port: ${state.transferPort}", fontFamily = FontFamily.Monospace)
                        Text("Discovery UDP Port: ${state.discoveryPort}", fontFamily = FontFamily.Monospace)
                        Text("Multicast Group: ${state.multicastAddress}", fontFamily = FontFamily.Monospace)
                        Text("Web Share URL: ${state.browserShareUrl}", fontFamily = FontFamily.Monospace)
                        Text("Encryption: ${if (state.encryptionEnabled) "X25519 + ChaCha20-Poly1305" else "Disabled"}")
                    }
                },
                confirmButton = {
                    Button(onClick = { showServerInfoDialog = false }) { Text("Close") }
                }
            )
        }

        if (showHistoryDialog) {
            AlertDialog(
                onDismissRequest = { showHistoryDialog = false },
                title = { Text("Transfer History (${state.historyItems.size})") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.historyItems.isEmpty()) {
                            Text("No transfers recorded yet.")
                        } else {
                            state.historyItems.take(8).forEach { h ->
                                Text(
                                    "• ${h.fileName} (${formatBytes(h.totalBytes)}) — ${h.direction} ${h.peerName}",
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = { showHistoryDialog = false }) { Text("Done") }
                },
                dismissButton = {
                    if (state.historyItems.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                onDispatchCommand("""{"command":"clear_history"}""", "History cleared")
                                showHistoryDialog = false
                            }
                        ) { Text("Clear All") }
                    }
                }
            )
        }

        if (showAliasDialog) {
            AlertDialog(
                onDismissRequest = { showAliasDialog = false },
                title = { Text("Change Device Alias") },
                text = {
                    OutlinedTextField(
                        value = aliasDraft,
                        onValueChange = { aliasDraft = it },
                        label = { Text("Display Name") },
                        singleLine = true
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            onDispatchCommand(
                                """{"command":"set_device_alias","alias":"${aliasDraft.trim()}"}""",
                                "Updated alias"
                            )
                            showAliasDialog = false
                        }
                    ) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { showAliasDialog = false }) { Text("Cancel") }
                }
            )
        }

        if (showTextDialog) {
            AlertDialog(
                onDismissRequest = { showTextDialog = false },
                title = { Text("Stage Text or Link") },
                text = {
                    OutlinedTextField(
                        value = textDraft,
                        onValueChange = { textDraft = it },
                        label = { Text("Enter text, URL, or note") }
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            onStageText(textDraft)
                            textDraft = ""
                            showTextDialog = false
                        }
                    ) { Text("Add to Selection") }
                },
                dismissButton = {
                    TextButton(onClick = { showTextDialog = false }) { Text("Cancel") }
                }
            )
        }

        if (showManualPeerDialog) {
            AlertDialog(
                onDismissRequest = { showManualPeerDialog = false },
                title = { Text("Add Peer by IP / Port") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = manualIpDraft,
                            onValueChange = { manualIpDraft = it },
                            label = { Text("IPv4 Address (e.g. 192.168.1.40)") },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = manualPortDraft,
                            onValueChange = { manualPortDraft = it },
                            label = { Text("Transfer Port (default 53319)") },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = manualAliasDraft,
                            onValueChange = { manualAliasDraft = it },
                            label = { Text("Optional Name (e.g. Office PC)") },
                            singleLine = true
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = manualFavDraft,
                                onCheckedChange = { manualFavDraft = it }
                            )
                            Text("Pin as Favorite Device")
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val p = manualPortDraft.toIntOrNull() ?: 53319
                            val aliasJson = if (manualAliasDraft.isBlank()) "null" else "\"${manualAliasDraft.trim()}\""
                            onDispatchCommand(
                                """{"command":"add_manual_peer","ip_address":"${manualIpDraft.trim()}","port":$p,"alias":$aliasJson,"is_favorite":$manualFavDraft}""",
                                "Added peer ${manualIpDraft.trim()}:$p"
                            )
                            showManualPeerDialog = false
                        }
                    ) { Text("Add Peer") }
                },
                dismissButton = {
                    TextButton(onClick = { showManualPeerDialog = false }) { Text("Cancel") }
                }
            )
        }

        if (showTroubleshootDialog) {
            AlertDialog(
                onDismissRequest = { showTroubleshootDialog = false },
                title = { Text("Connection Troubleshooting") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("1. Same Wi-Fi / Hotspot: Ensure both devices are connected to the same network and AP Client Isolation is off.")
                        Text("2. Windows Firewall: Run 'packaging/windows/install-context-menu.ps1 -ConfigureFirewall' or allow ports 53318-53320.")
                        Text("3. Linux Firewall: Run 'sudo ufw allow 53318:53320/tcp && sudo ufw allow 53318:53320/udp'.")
                        Text("4. Direct IP Bypass: Tap '+ IP / Code' to connect directly by IPv4 address even if multicast is blocked.")
                    }
                },
                confirmButton = {
                    Button(onClick = { showTroubleshootDialog = false }) { Text("Got It") }
                }
            )
        }
    }
}

@Composable
private fun SonarRadarEmblem(
    active: Boolean,
    primaryColor: Color,
    onPrimaryColor: Color
) {
    val transition = rememberInfiniteTransition(label = "sonar")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )

    Box(
        modifier = Modifier.size(136.dp),
        contentAlignment = Alignment.Center
    ) {
        if (active) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val maxRadius = size.minDimension / 2f
                for (ring in 0..2) {
                    val phase = (pulse + ring * 0.33f) % 1f
                    val radius = maxRadius * (0.35f + 0.65f * phase)
                    val alpha = (1f - phase) * 0.45f
                    drawCircle(
                        color = primaryColor.copy(alpha = alpha),
                        radius = radius,
                        style = Stroke(width = 3.dp.toPx())
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(primaryColor),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "⇄",
                color = onPrimaryColor,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
    }
}

@Composable
private fun SelectionTile(
    title: String,
    subtitle: String,
    symbol: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        modifier = modifier.clickable { onClick() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(symbol, fontSize = 22.sp)
            Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                subtitle,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun QrMatrixCanvas(payload: String) {
    val hashBytes = payload.encodeToByteArray()
    Canvas(
        modifier = Modifier
            .size(148.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .border(2.dp, Color(0xFF006874), RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) {
        val grid = 15
        val cell = size.width / grid
        val dark = Color(0xFF00363D)

        fun isFinder(r: Int, c: Int): Boolean {
            val topL = r < 4 && c < 4
            val topR = r < 4 && c >= grid - 4
            val botL = r >= grid - 4 && c < 4
            return topL || topR || botL
        }

        for (r in 0 until grid) {
            for (c in 0 until grid) {
                val fill = if (isFinder(r, c)) {
                    true
                } else {
                    val idx = (r * grid + c) % hashBytes.size.coerceAtLeast(1)
                    val b = if (hashBytes.isNotEmpty()) hashBytes[idx].toInt() else 0
                    ((b xor (r * 31 + c * 17)) and 1) == 0
                }
                if (fill) {
                    drawRoundRect(
                        color = dark,
                        topLeft = Offset(c * cell, r * cell),
                        size = Size(cell * 0.88f, cell * 0.88f),
                        cornerRadius = CornerRadius(2f, 2f)
                    )
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    if (bytes < 1048576L) return String.format("%.1f KB", bytes / 1024.0)
    if (bytes < 1073741824L) return String.format("%.2f MB", bytes / 1048576.0)
    return String.format("%.2f GB", bytes / 1073741824.0)
}
