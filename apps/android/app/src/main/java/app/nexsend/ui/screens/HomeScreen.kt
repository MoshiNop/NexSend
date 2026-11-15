package app.nexsend.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.QuickConnectRadar
import app.nexsend.ui.design.BentoActionTile
import app.nexsend.ui.design.GlassPill
import app.nexsend.ui.design.NexSendElephantMascot
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.theme.LocalNexSendColors

@Composable
fun HomeScreen(
    state: AndroidUiState,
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
    val ext = LocalNexSendColors.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "header") {
            HeaderAvatarBar(
                title = "NexSend",
                alias = state.alias,
                onOpenSearch = onOpenSearch,
                onOpenProfile = onOpenProfile
            )
        }

        // Showcase Royal Blue Hero Banner with Mascot
        item(key = "hero") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(
                        elevation = 16.dp,
                        shape = RoundedCornerShape(28.dp),
                        ambientColor = Color(0xFF1663FF).copy(alpha = 0.28f)
                    )
                    .clip(RoundedCornerShape(28.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF104EE8), Color(0xFF1D6EFF), Color(0xFF5298FF))
                        )
                    )
                    .border(
                        1.dp,
                        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.42f), Color.Transparent)),
                        RoundedCornerShape(28.dp)
                    )
                    .padding(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Share Files Anywhere",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                        Text(
                            text = if (state.stagedItems.isNotEmpty()) {
                                "${state.stagedItems.size} staged • Fast ChaCha20 LAN"
                            } else {
                                "Fast encrypted peer & browser transfers"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.90f)
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 42.dp)
                                    .shadow(8.dp, RoundedCornerShape(999.dp), ambientColor = Color(0xFF0A2472).copy(alpha = 0.28f))
                                    .nexSendPressable(onClick = onClickSend)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.White.copy(alpha = 0.96f), Color(0xFFE7F0FF).copy(alpha = 0.92f))
                                        )
                                    )
                                    .border(
                                        1.dp,
                                        Brush.verticalGradient(listOf(Color.White, Color.White.copy(alpha = 0.45f))),
                                        RoundedCornerShape(999.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = NexSendIcons.Send,
                                        contentDescription = null,
                                        tint = Color(0xFF1663FF),
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "Send",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color(0xFF1663FF),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 42.dp)
                                    .nexSendPressable(onClick = onClickReceive)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.14f))
                                        )
                                    )
                                    .border(
                                        1.dp,
                                        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.65f), Color.White.copy(alpha = 0.20f))),
                                        RoundedCornerShape(999.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = NexSendIcons.Receive,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = state.timerRemainingSecs?.let { secs ->
                                            "${secs / 60}:${(secs % 60).toString().padStart(2, '0')}"
                                        } ?: "Receive",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    NexSendElephantMascot(
                        size = 86.dp,
                        floating = true
                    )
                }
            }
        }

        // 2x2 Quick Share Methods Bento
        item(key = "methods") {
            val isDark = ext.isDark
            val isAmoled = ext.isAmoled
            val wifiTop = when {
                isAmoled -> Color(0xFF0E1420)
                isDark -> Color(0xFF192B52)
                else -> Color(0xFFE6F0FF)
            }
            val wifiBot = when {
                isAmoled -> Color(0xFF0A0E17)
                isDark -> Color(0xFF121F3C)
                else -> Color(0xFFD5E6FF)
            }
            val btTop = when {
                isAmoled -> Color(0xFF121122)
                isDark -> Color(0xFF21244D)
                else -> Color(0xFFEDE8FF)
            }
            val btBot = when {
                isAmoled -> Color(0xFF0C0C18)
                isDark -> Color(0xFF171A38)
                else -> Color(0xFFDFD7FF)
            }
            val qrTop = when {
                isAmoled -> Color(0xFF0C1B1E)
                isDark -> Color(0xFF13333A)
                else -> Color(0xFFE0F7F4)
            }
            val qrBot = when {
                isAmoled -> Color(0xFF081416)
                isDark -> Color(0xFF0E262B)
                else -> Color(0xFFCCF0EC)
            }
            val webTop = when {
                isAmoled -> Color(0xFF1B1411)
                isDark -> Color(0xFF332620)
                else -> Color(0xFFFFEFE5)
            }
            val webBot = when {
                isAmoled -> Color(0xFF140F0D)
                isDark -> Color(0xFF261C17)
                else -> Color(0xFFFFE1CE)
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.WifiDirect,
                        title = "Wi-Fi / Hotspot",
                        subtitle = if (state.hotspotActive) state.hotspotSsid.ifBlank { "Hotspot live" } else "Direct P2P / AP",
                        toneTop = wifiTop,
                        toneBottom = wifiBot,
                        accentColor = ext.tilePhotosFg,
                        isActive = state.hotspotActive,
                        onClick = onWifiDirect,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.Bluetooth,
                        title = "BLE Beacon",
                        subtitle = "Fast nearby wake",
                        toneTop = btTop,
                        toneBottom = btBot,
                        accentColor = ext.tileVideosFg,
                        onClick = onBluetooth,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.QrScanner,
                        title = "Scan QR",
                        subtitle = "Instant camera pair",
                        toneTop = qrTop,
                        toneBottom = qrBot,
                        accentColor = ext.tileAudioFg,
                        onClick = onScanQr,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.WebLink,
                        title = "Web Link",
                        subtitle = if (state.browserShareRunning) {
                            if (state.browserShareHasApprovedVisitor) "Live • Visitor active" else "Live • Direct URL QR"
                        } else {
                            "Server stopped"
                        },
                        toneTop = webTop,
                        toneBottom = webBot,
                        accentColor = ext.tileAppsFg,
                        isActive = state.browserShareRunning,
                        onClick = onWebLink,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Peer Pairing Code Strip
        item(key = "pairStrip") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    val stackVertically = maxWidth < 360.dp
                    if (stackVertically) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Peer Pairing Code",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Share this code with nearby NexSend apps to pair",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SegmentedCodeStrip(code = state.browserShareCode)
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f, fill = false),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Peer Pairing Code",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "For NexSend app-to-app pairing",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SegmentedCodeStrip(code = state.browserShareCode)
                        }
                    }
                }
            }
        }

        // Nearby Radar + Scan Actions
        item(key = "radarHeader") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Nearby Radar (${state.nearbyPeers.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.semantics { heading() }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassPill(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.84f),
                        borderColor = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .nexSendPressable(onClick = onAddManualPeer)
                            .semantics { role = Role.Button }
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "+ Add IP",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                        }
                    }
                    GlassPill(
                        containerColor = MaterialTheme.colorScheme.primary,
                        borderColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.25f),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .nexSendPressable(onClick = onScanNow)
                            .semantics { role = Role.Button }
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (state.isScanning) "Scanning..." else "Scan Now",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        item(key = "radar") {
            QuickConnectRadar(
                peers = state.nearbyPeers,
                localAlias = state.alias,
                onPeerClick = onSelectRadarPeer
            )
        }

        if (state.nearbyPeers.isNotEmpty()) {
            itemsIndexed(state.nearbyPeers, key = { _, p -> p.deviceId }) { idx, peer ->
                val shape = rememberConnectedTileShape(idx, state.nearbyPeers.size)
                WashCard(
                    shape = shape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .nexSendPressable(onClick = { onSelectRadarPeer(peer) })
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = peer.displayName.take(1).uppercase(),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = peer.displayName + if (peer.isFavorite) " ★" else "",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                val pairedLabel = when {
                                    peer.trustLevel.equals("MyDevice", ignoreCase = true) -> "My Device"
                                    peer.trustLevel.equals("Trusted", ignoreCase = true) ||
                                        peer.trustLevel.equals("Paired", ignoreCase = true) -> "Paired"
                                    peer.trustLevel.equals("Blocked", ignoreCase = true) -> "Blocked"
                                    else -> "Unpaired"
                                }
                                val badgeBg = when (pairedLabel) {
                                    "Paired", "My Device" -> ext.successBg
                                    "Blocked" -> MaterialTheme.colorScheme.errorContainer
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                }
                                val badgeFg = when (pairedLabel) {
                                    "Paired", "My Device" -> ext.successFg
                                    "Blocked" -> MaterialTheme.colorScheme.onErrorContainer
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = badgeBg
                                ) {
                                    Text(
                                        text = pairedLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = badgeFg,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = "${peer.platform} • ${peer.ipPort} • ${peer.transportLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = { onSelectRadarPeer(peer) },
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Text(
                                text = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        // Recent Transfers Preview (Showcase style)
        if (state.historyItems.isNotEmpty()) {
            item(key = "recentHeader") {
                Text(
                    text = "Recent Transfers",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.semantics { heading() }
                )
            }
            val topHistory = state.historyItems.take(4)
            itemsIndexed(topHistory, key = { _, h -> h.transferId }) { idx, h ->
                WashCard(
                    shape = rememberConnectedTileShape(idx, topHistory.size),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(ext.successBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "✓",
                                color = ext.successFg,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = h.fileName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${h.peerName} • ${NexSendAndroidBridge.formatShortSize(h.totalBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = h.formattedTime,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
