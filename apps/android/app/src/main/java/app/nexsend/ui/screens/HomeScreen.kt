package app.nexsend.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.design.NexSendElephantMascot
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.glass.EmptyHero
import app.nexsend.ui.glass.Feel
import app.nexsend.ui.glass.GlassChip
import app.nexsend.ui.glass.GlassCircle
import app.nexsend.ui.glass.GlassIcon
import app.nexsend.ui.glass.GlassPanel
import app.nexsend.ui.glass.GlassPill
import app.nexsend.ui.glass.Section
import app.nexsend.ui.glass.ToneBentoTile
import app.nexsend.ui.glass.WashPanel
import app.nexsend.ui.glass.cardPaint
import app.nexsend.ui.glass.pressable
import app.nexsend.ui.glass.riseIn
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
import app.nexsend.ui.theme.glowing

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
    onSyncClipboardToMyDevices: () -> Unit = {},
) {
    val c = clear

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
                .thenByDescending { it.isFavorite },
        )
    }

    var codeRevealed by rememberSaveable { mutableStateOf(false) }

    val visibilityText = when {
        state.visibilityMode.equals("Everyone", ignoreCase = true) -> "Everyone"
        state.visibilityMode.equals("ContactsOnly", ignoreCase = true) -> "Contacts Only"
        else -> "Hidden"
    }
    val visibilityAccent = when {
        state.visibilityMode.equals("Everyone", ignoreCase = true) -> Candy.Lime
        state.visibilityMode.equals("ContactsOnly", ignoreCase = true) -> Candy.Sky
        else -> Candy.Tangerine
    }
    val timerText = state.timerRemainingSecs?.let { secs ->
        val m = (secs / 60).coerceAtLeast(0)
        val s = (secs % 60).coerceAtLeast(0)
        "%d:%02d".format(m, s)
    }

    val chromeInsets = app.nexsend.ui.glass.LocalScreenChromeInsets.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .animateContentSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = chromeInsets.top, bottom = chromeInsets.bottom),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // 1. Tonal Hero Stage
        item(key = "hero") {
            GlassPanel(
                shape = RoundedCornerShape(30.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .riseIn(0, "homeHero"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(visibilityAccent.copy(alpha = if (c.isDark) 0.24f else 0.14f))
                                    .pressable(onClick = onClickReceive, role = Role.Button)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(visibilityAccent),
                                )
                                Text(
                                    text = if (timerText != null) "$visibilityText • $timerText" else visibilityText,
                                    style = ClearType.label.copy(fontFeatureSettings = "tnum"),
                                    color = if (c.isDark) Color.White else visibilityAccent,
                                )
                            }
                            Text(
                                text = state.alias.ifBlank { "NexSend" },
                                style = ClearType.heading.glowing(c.isDark),
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (state.stagedItems.isNotEmpty()) {
                                    "${state.stagedItems.size} item(s) staged • Tap a peer or Send"
                                } else {
                                    "${state.localIps.firstOrNull() ?: "Local LAN"} • Port ${state.transferPort}"
                                },
                                style = ClearType.sub,
                                color = c.muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        NexSendElephantMascot(size = 76.dp, floating = state.isScanning || state.isTransferringNow)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        GlassPill(
                            label = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send",
                            onClick = onClickSend,
                            accent = Candy.Sky,
                            leading = { Icon(LucideIcons.Send, null, modifier = Modifier.size(17.dp)) },
                            modifier = Modifier.weight(1f),
                        )
                        GlassPill(
                            label = "Receive",
                            onClick = onClickReceive,
                            leading = { Icon(LucideIcons.Download, null, modifier = Modifier.size(17.dp)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // 2. My Devices & Clipboard Sync
        if (onlineMyDevices.isNotEmpty() || offlineMyDevices.isNotEmpty() || state.enableClipboardSync) {
            item(key = "myDevices") {
                Section(
                    title = "My Devices & Clipboard",
                    actionLabel = if (state.enableClipboardSync) "Sync Clipboard" else null,
                    onAction = if (state.enableClipboardSync) onSyncClipboardToMyDevices else null,
                    modifier = Modifier.riseIn(1, "myDevices"),
                ) {
                    WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            onlineMyDevices.forEachIndexed { idx, dev ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .pressable(onClick = { onSelectRadarPeer(dev) }, role = Role.Button)
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    GlassIcon(tint = Candy.Lime, size = 40.dp) {
                                        Icon(LucideIcons.TabletSmartphone, null, modifier = Modifier.size(19.dp))
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = dev.displayName,
                                            style = ClearType.item,
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${dev.platform} • Online • ${dev.transportLabel}",
                                            style = ClearType.sub,
                                            color = Candy.Lime,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    GlassPill(
                                        label = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send",
                                        onClick = { onSelectRadarPeer(dev) },
                                        accent = Candy.Sky,
                                    )
                                }
                                if (idx < onlineMyDevices.lastIndex || offlineMyDevices.isNotEmpty()) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 68.dp, end = 16.dp),
                                        color = c.hair,
                                    )
                                }
                            }
                            offlineMyDevices.forEachIndexed { idx, dev ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    GlassIcon(tint = Candy.InkBlue, size = 40.dp) {
                                        Icon(LucideIcons.Monitor, null, modifier = Modifier.size(19.dp))
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = dev.displayName,
                                            style = ClearType.item,
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${dev.platform} • Offline",
                                            style = ClearType.sub,
                                            color = c.muted,
                                        )
                                    }
                                    GlassChip(
                                        label = "Queue When Online",
                                        selected = false,
                                        onClick = { onQueueForOfflinePeer(dev.deviceId, dev.displayName) },
                                    )
                                }
                                if (idx < offlineMyDevices.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 68.dp, end = 16.dp),
                                        color = c.hair,
                                    )
                                }
                            }
                            if (onlineMyDevices.isEmpty() && offlineMyDevices.isEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    GlassIcon(tint = Candy.Grape, size = 38.dp) {
                                        Icon(LucideIcons.ClipboardPaste, null, modifier = Modifier.size(18.dp))
                                    }
                                    Text(
                                        text = "Mark any peer as My Device below to sync clipboard & queue offline transfers.",
                                        style = ClearType.sub,
                                        color = c.muted,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Nearby Devices Radar List
        item(key = "nearbySectionHeader") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "NEARBY DEVICES (${sortedNearbyPeers.size})",
                    style = ClearType.label,
                    color = c.muted,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                GlassChip(
                    label = "+ Code / IP",
                    selected = false,
                    onClick = onAddManualPeer,
                )
                GlassChip(
                    label = if (state.isScanning) "Scanning..." else "Rescan",
                    selected = state.isScanning,
                    onClick = { if (!state.isScanning) onScanNow() },
                    accent = Candy.Sky,
                )
            }
        }

        if (sortedNearbyPeers.isEmpty()) {
            item(key = "nearbyEmpty") {
                EmptyHero(
                    icon = LucideIcons.Radio,
                    title = if (state.isScanning) "Searching local Wi-Fi..." else "No nearby devices found yet",
                    subtitle = "Open NexSend on another device, scan a QR code, or add an endpoint by IP or 6-digit code.",
                    tint = Candy.Sky,
                    actionLabel = "Scan QR Code",
                    onAction = onScanQr,
                    modifier = Modifier.riseIn(2, "nearbyEmpty"),
                )
            }
        } else {
            itemsIndexed(sortedNearbyPeers, key = { _, p -> p.deviceId }) { idx, peer ->
                val isMyDevice = peer.trustLevel.equals("MyDevice", ignoreCase = true)
                val isTrusted = peer.trustLevel.equals("Trusted", ignoreCase = true)
                val isBlocked = peer.trustLevel.equals("Blocked", ignoreCase = true)
                val peerTint = when {
                    isMyDevice -> Candy.Lime
                    isTrusted -> Candy.Sky
                    isBlocked -> Candy.Tomato
                    else -> Candy.CandyAccent(idx)
                }

                WashPanel(
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .riseIn(idx + 2, peer.deviceId),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pressable(onClick = { onSelectRadarPeer(peer) }, role = Role.Button)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            GlassIcon(tint = peerTint, size = 44.dp, shape = CircleShape) {
                                Text(
                                    text = peer.displayName.take(1).uppercase().ifBlank { "?" },
                                    style = ClearType.item.copy(fontWeight = FontWeight.ExtraBold),
                                )
                            }
                            val protoSuffix = if (peer.protocolKind != "NexSend") " • ${peer.protocolKind}" else ""
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = peer.displayName + if (peer.isFavorite) " ★" else "",
                                    style = ClearType.item,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${peer.platform} • ${peer.ipPort}$protoSuffix • ${peer.transportLabel}",
                                    style = ClearType.sub,
                                    color = c.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val badgeLabel = when {
                                isMyDevice -> "My Device"
                                isTrusted -> "Paired"
                                isBlocked -> "Blocked"
                                else -> "Nearby"
                            }
                            Text(
                                text = badgeLabel,
                                style = ClearType.label,
                                color = peerTint,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(peerTint.copy(alpha = if (c.isDark) 0.22f else 0.12f))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }

                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassPill(
                                label = "Send",
                                onClick = { onSelectRadarPeer(peer) },
                                accent = Candy.Sky,
                                leading = { Icon(LucideIcons.Send, null, modifier = Modifier.size(15.dp)) },
                            )
                            if (!isMyDevice && !isBlocked) {
                                GlassPill(
                                    label = "Mark as My Device",
                                    onClick = { onMarkAsMyDevice(peer.deviceId) },
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Expressive 2x2 Bento Quick Connect Grid
        item(key = "quickMethods") {
            Section(title = "Quick Connect") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ToneBentoTile(
                            tone = CardTone.Ice,
                            icon = LucideIcons.QrCode,
                            title = "Scan QR",
                            subtitle = "Pair or open link",
                            onClick = onScanQr,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .riseIn(0, "tileQr"),
                        )
                        ToneBentoTile(
                            tone = CardTone.Sage,
                            icon = LucideIcons.Globe,
                            title = "Web Share",
                            subtitle = if (state.browserShareRunning) {
                                if (state.browserShareHasApprovedVisitor) "Visitor live" else "Server live"
                            } else "Share to browser",
                            activeDot = state.browserShareRunning,
                            onClick = onWebLink,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .riseIn(1, "tileWeb"),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ToneBentoTile(
                            tone = CardTone.Honey,
                            icon = LucideIcons.Wifi,
                            title = "Wi-Fi Hotspot",
                            subtitle = when {
                                state.isStartingHotspot -> "Starting..."
                                state.hotspotActive -> state.hotspotSsid.ifBlank { "Active" }
                                else -> "Offline zero-data"
                            },
                            activeDot = state.hotspotActive,
                            onClick = onWifiDirect,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .riseIn(2, "tileHotspot"),
                        )
                        ToneBentoTile(
                            tone = CardTone.Lavender,
                            icon = LucideIcons.Smartphone,
                            title = "Enter Code / IP",
                            subtitle = "Direct host or PIN",
                            onClick = onAddManualPeer,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .riseIn(3, "tileCode"),
                        )
                    }
                }
            }
        }

        // 5. Instant Peer Pairing Code Card
        item(key = "pairingCard") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .cardPaint(CardTone.Lavender, radius = 28.dp)
                    .animateContentSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Instant Pairing Code",
                            style = ClearType.card,
                            color = c.ink,
                        )
                        Text(
                            text = if (codeRevealed) "Share code or scan QR to pair" else "Code hidden for screen privacy",
                            style = ClearType.sub,
                            color = c.muted,
                        )
                    }
                    GlassCircle(
                        onClick = onCopyPairingCode,
                        size = 42.dp,
                        modifier = Modifier.semantics { contentDescription = "Copy pairing code" },
                    ) {
                        Icon(LucideIcons.Copy, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassPill(
                        label = if (codeRevealed) "Hide Code" else "Reveal My Code",
                        onClick = { codeRevealed = !codeRevealed },
                        accent = if (codeRevealed) null else Candy.Grape,
                        leading = {
                            Icon(
                                if (codeRevealed) LucideIcons.EyeOff else LucideIcons.Eye,
                                null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        horizontalPadding = 12.dp,
                        maxLines = 2,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    GlassPill(
                        label = "Enter Peer Code",
                        onClick = onAddManualPeer,
                        leading = {
                            Icon(
                                LucideIcons.Link2,
                                null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        horizontalPadding = 12.dp,
                        maxLines = 2,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
                AnimatedVisibility(visible = codeRevealed) {
                    SegmentedCodeStrip(code = state.browserShareCode)
                }
            }
        }

        // 6. Recent Transfers
        if (state.historyItems.isNotEmpty()) {
            item(key = "recentHeader") {
                Section(title = "Recent Transfers") {}
            }
            val topHistory = state.historyItems.take(4)
            item(key = "recentGroupedList") {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        topHistory.forEachIndexed { idx, h ->
                            val isCompleted = h.status.equals("Completed", ignoreCase = true)
                            val isCancelled = h.status.contains("Cancel", ignoreCase = true) ||
                                h.status.contains("Decline", ignoreCase = true)
                            val statusSymbol = when {
                                isCompleted -> "✓"
                                isCancelled -> "⊘"
                                else -> "✕"
                            }
                            val statusTint = when {
                                isCompleted -> Candy.Lime
                                isCancelled -> Candy.Tangerine
                                else -> Candy.Tomato
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 58.dp)
                                    .pressable(onClick = { onOpenHistoryItem(h) }, role = Role.Button)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                GlassIcon(tint = statusTint, size = 38.dp, shape = RoundedCornerShape(12.dp)) {
                                    Text(
                                        text = statusSymbol,
                                        style = ClearType.item.copy(fontWeight = FontWeight.ExtraBold),
                                    )
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = h.fileName,
                                        style = ClearType.item,
                                        color = c.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${h.peerName} • ${NexSendAndroidBridge.formatShortSize(h.totalBytes)} • ${h.status}",
                                        style = ClearType.sub,
                                        color = c.muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = h.formattedTime,
                                    style = ClearType.num.copy(fontSize = 12.sp),
                                    color = Candy.Sky,
                                )
                            }
                            if (idx < topHistory.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                                    color = c.hair,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Candy.CandyAccent(index: Int): Color =
    AccentCandidates[index.mod(AccentCandidates.size)]
