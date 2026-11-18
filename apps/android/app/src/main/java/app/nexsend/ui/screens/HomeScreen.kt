package app.nexsend.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.design.BentoActionTile
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.theme.LocalNexSendColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: AndroidUiState,
    onClickSend: () -> Unit,
    onClickReceive: () -> Unit,
    onScanNow: () -> Unit,
    onAddManualPeer: () -> Unit,
    onSelectRadarPeer: (PeerUiModel) -> Unit,
    onWifiDirect: () -> Unit,
    onScanQr: () -> Unit,
    onWebLink: () -> Unit,
    onCopyPairingCode: () -> Unit,
    onOpenHistoryItem: (HistoryUiModel) -> Unit,
    onMarkAsMyDevice: (String) -> Unit = {},
    onQueueForOfflinePeer: (String, String) -> Unit = { _, _ -> },
    onSyncClipboardToMyDevices: () -> Unit = {}
) {
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme

    val onlineMyDevices = remember(state.nearbyPeers) {
        state.nearbyPeers.filter { it.trustLevel.equals("MyDevice", ignoreCase = true) }
    }
    val onlineIds = remember(state.nearbyPeers) {
        state.nearbyPeers.mapTo(HashSet()) { it.deviceId }
    }
    val offlineMyDevices = remember(state.trustedDevices, onlineIds) {
        state.trustedDevices.filter {
            it.trustLevel.equals("MyDevice", ignoreCase = true) && it.deviceId !in onlineIds
        }
    }
    val sortedNearbyPeers = remember(state.nearbyPeers) {
        state.nearbyPeers.sortedWith(
            compareByDescending<PeerUiModel> { it.trustLevel.equals("MyDevice", ignoreCase = true) }
                .thenByDescending { it.isFavorite }
        )
    }

    val visibilityDisplay = when {
        state.visibilityMode.equals("Everyone", ignoreCase = true) -> "Everyone"
        state.visibilityMode.equals("ContactsOnly", ignoreCase = true) -> "Contacts Only"
        else -> "Hidden"
    }
    val timerBadge = state.timerRemainingSecs?.let { secs ->
        " • ${secs / 60}:${(secs % 60).toString().padStart(2, '0')}"
    }.orEmpty()
    val isVisibleNow = !state.visibilityMode.equals("Hidden", ignoreCase = true)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Compact M3 Primary Action & Live Visibility Header
        item(key = "actionHeader") {
            GlassPanel(
                shape = RoundedCornerShape(24.dp),
                containerColor = if (ext.isAmoled) scheme.surfaceContainer else scheme.surfaceContainerHigh,
                elevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = state.alias,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (state.stagedItems.isNotEmpty()) {
                                    "${state.stagedItems.size} staged item(s) ready to send"
                                } else {
                                    "Encrypted peer-to-peer & browser sharing"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Live interactive VisibilityMode chip (`Everyone` / `Contacts Only` / `Hidden` + timer)
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isVisibleNow) ext.successBg else scheme.surfaceContainerHighest,
                            border = BorderStroke(
                                1.dp,
                                if (isVisibleNow) ext.successFg.copy(alpha = 0.45f) else scheme.outlineVariant
                            ),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .nexSendPressable(onClick = onClickReceive)
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "Receive visibility: $visibilityDisplay$timerBadge. Tap to configure"
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (isVisibleNow) ext.successFg else scheme.onSurfaceVariant)
                                )
                                Text(
                                    text = "$visibilityDisplay$timerBadge",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isVisibleNow) ext.successFg else scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onClickSend,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.primary,
                                contentColor = scheme.onPrimary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = NexSendIcons.Send,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Send",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // High-contrast WCAG >= 4.5:1 Receive button
                        FilledTonalButton(
                            onClick = onClickReceive,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = ext.heroReceiveBg,
                                contentColor = ext.heroReceiveFg
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = NexSendIcons.Receive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Receive",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 1b. Persistent "My Devices" & E2EE Clipboard Sync
        if (onlineMyDevices.isNotEmpty() || offlineMyDevices.isNotEmpty() || state.enableClipboardSync) {
            item(key = "myDevicesCard") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "My Devices (${onlineMyDevices.size + offlineMyDevices.size})",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.semantics { heading() }
                                )
                                Text(
                                    text = if (onlineMyDevices.isNotEmpty()) {
                                        "${onlineMyDevices.size} online • Instant trusted transfer & continuity"
                                    } else {
                                        "Offline • Queue files to deliver automatically when online"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                            if (state.enableClipboardSync || onlineMyDevices.isNotEmpty()) {
                                FilledTonalButton(
                                    onClick = onSyncClipboardToMyDevices,
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = NexSendIcons.Paste,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "Sync Clipboard",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        onlineMyDevices.forEach { myPeer ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = scheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .nexSendPressable(onClick = { onSelectRadarPeer(myPeer) })
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(ext.successFg)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = myPeer.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = scheme.primaryContainer
                                            ) {
                                                Text(
                                                    text = "My Device",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = scheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = "${myPeer.platform} • Online • ${myPeer.ipPort}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Button(
                                        onClick = { onSelectRadarPeer(myPeer) },
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text(
                                            text = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send",
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        offlineMyDevices.forEach { rec ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = scheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = rec.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = scheme.primaryContainer
                                            ) {
                                                Text(
                                                    text = "My Device",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = scheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = "${rec.platform} • Offline",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { onQueueForOfflinePeer(rec.deviceId, rec.displayName) },
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text("Queue When Online", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Nearby Devices IMMEDIATELY Above the Fold — Single Clean Representation
        item(key = "nearbyHeader") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Nearby Devices (${state.nearbyPeers.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onAddManualPeer,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            text = "+ Code / IP",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FilledTonalButton(
                        onClick = onScanNow,
                        enabled = !state.isScanning,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            text = if (state.isScanning) "Scanning..." else "Rescan",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (state.nearbyPeers.isEmpty()) {
            item(key = "nearbyEmpty") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(scheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = NexSendIcons.Devices,
                                    contentDescription = null,
                                    tint = scheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (state.isScanning) "Scanning Wi-Fi for NexSend peers..." else "Listening on local Wi-Fi",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Open NexSend on another phone or PC on the same Wi-Fi, scan a QR code, or start an Offline Hotspot.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        } else {
            itemsIndexed(sortedNearbyPeers, key = { _, p -> p.deviceId }) { idx, peer ->
                val shape = rememberConnectedTileShape(idx, sortedNearbyPeers.size)
                val isMyDevice = peer.trustLevel.equals("MyDevice", ignoreCase = true)
                val isBlocked = peer.trustLevel.equals("Blocked", ignoreCase = true)
                val pairedLabel = when {
                    isMyDevice -> "My Device"
                    peer.trustLevel.equals("Trusted", ignoreCase = true) ||
                        peer.trustLevel.equals("Paired", ignoreCase = true) -> "Paired"
                    isBlocked -> "Blocked"
                    else -> "Nearby"
                }
                val badgeBg = when (pairedLabel) {
                    "My Device" -> scheme.primaryContainer
                    "Paired" -> ext.successBg
                    "Blocked" -> scheme.errorContainer
                    else -> scheme.surfaceContainerHighest
                }
                val badgeFg = when (pairedLabel) {
                    "My Device" -> scheme.onPrimaryContainer
                    "Paired" -> ext.successFg
                    "Blocked" -> scheme.onErrorContainer
                    else -> scheme.onSurfaceVariant
                }

                WashCard(
                    shape = shape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .nexSendPressable(onClick = { onSelectRadarPeer(peer) })
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(scheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = peer.displayName.take(1).uppercase().ifBlank { "P" },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = scheme.onPrimaryContainer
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
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "${peer.platform} • ${peer.ipPort} • ${peer.transportLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = { onSelectRadarPeer(peer) },
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = scheme.primary,
                                    contentColor = scheme.onPrimary
                                )
                            ) {
                                Text(
                                    text = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (!isMyDevice && !isBlocked) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(
                                    onClick = { onMarkAsMyDevice(peer.deviceId) },
                                    modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                                ) {
                                    Text(
                                        text = "Mark as My Device",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Honest 2x2 Quick Connect Tiles — Scan QR replaces decoy BLE Beacon
        item(key = "methods") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.QrScanner,
                        title = "Scan QR",
                        subtitle = "Camera or gallery pair",
                        toneTop = ext.tileAudioBg,
                        toneBottom = scheme.surfaceContainerLow,
                        accentColor = ext.tileAudioFg,
                        onClick = onScanQr,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.WebLink,
                        title = "Web Share",
                        subtitle = if (state.browserShareRunning) {
                            if (state.browserShareHasApprovedVisitor) "Live • Visitor active" else "Live • Browser link"
                        } else {
                            "Server stopped"
                        },
                        toneTop = ext.tileAppsBg,
                        toneBottom = scheme.surfaceContainerLow,
                        accentColor = ext.tileAppsFg,
                        isActive = state.browserShareRunning,
                        onClick = onWebLink,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.WifiDirect,
                        title = "Wi-Fi Hotspot",
                        subtitle = when {
                            state.isStartingHotspot -> "Starting AP..."
                            state.hotspotActive && state.hotspotSsid.isNotBlank() -> state.hotspotSsid
                            state.hotspotActive -> "Hotspot active"
                            else -> "Offline direct AP"
                        },
                        toneTop = ext.tilePhotosBg,
                        toneBottom = scheme.surfaceContainerLow,
                        accentColor = ext.tilePhotosFg,
                        isActive = state.hotspotActive,
                        onClick = onWifiDirect,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.Devices,
                        title = "Enter Code / IP",
                        subtitle = "Pair by 6-digit code",
                        toneTop = ext.tileVideosBg,
                        toneBottom = scheme.surfaceContainerLow,
                        accentColor = ext.tileVideosFg,
                        onClick = onAddManualPeer,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 4. Peer Pairing Code with Copy Icon (`NexSendIcons.Copy`) & Enter Peer Code
        item(key = "pairStrip") {
            var codeRevealed by rememberSaveable { mutableStateOf(false) }
            WashCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Peer Pairing Code",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (codeRevealed) {
                                    "Share with a nearby NexSend device to pair"
                                } else {
                                    "Hidden by default • Tap Reveal or Enter Peer Code"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (codeRevealed) {
                            IconButton(
                                onClick = onCopyPairingCode,
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(
                                    imageVector = NexSendIcons.Copy,
                                    contentDescription = "Copy pairing code",
                                    tint = scheme.primary
                                )
                            }
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { codeRevealed = !codeRevealed },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = if (codeRevealed) "Hide Code" else "Reveal My Code",
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onAddManualPeer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = "Enter Peer Code",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    AnimatedVisibility(visible = codeRevealed) {
                        SegmentedCodeStrip(code = state.browserShareCode)
                    }
                }
            }
        }

        // 5. Recent Transfers with Accurate Status Icons (`✓` / `✕` / `⊘`) & Tap-to-Open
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
                val isCompleted = h.status.equals("Completed", ignoreCase = true)
                val isCancelled = h.status.contains("Cancel", ignoreCase = true) ||
                    h.status.contains("Decline", ignoreCase = true)
                val statusSymbol = when {
                    isCompleted -> "✓"
                    isCancelled -> "⊘"
                    else -> "✕"
                }
                val iconBg = when {
                    isCompleted -> ext.successBg
                    isCancelled -> ext.warningBg
                    else -> scheme.errorContainer
                }
                val iconFg = when {
                    isCompleted -> ext.successFg
                    isCancelled -> ext.warningFg
                    else -> scheme.onErrorContainer
                }

                WashCard(
                    shape = rememberConnectedTileShape(idx, topHistory.size),
                    modifier = Modifier
                        .fillMaxWidth()
                        .nexSendPressable(onClick = { onOpenHistoryItem(h) })
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(iconBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = statusSymbol,
                                color = iconFg,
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
                                text = "${h.peerName} • ${NexSendAndroidBridge.formatShortSize(h.totalBytes)} • ${h.status}",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = h.formattedTime,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
