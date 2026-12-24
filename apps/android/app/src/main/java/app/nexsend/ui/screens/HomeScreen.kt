package app.nexsend.ui.screens

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import app.nexsend.ui.soft.SoftScreenTitle
import app.nexsend.ui.soft.SoftAnimatedItem
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftCodeBoxes
import app.nexsend.ui.soft.SoftAvatar
import app.nexsend.ui.soft.softPlatformIcon
import app.nexsend.ui.soft.softSeedTone
import app.nexsend.ui.soft.SoftFileIconBox
import app.nexsend.ui.soft.SoftFileRow
import app.nexsend.ui.soft.SoftNearbyArea
import app.nexsend.ui.soft.SoftPastelTile
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftQuickTile
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftSectionHeader
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: AndroidUiState,
    contentPadding: PaddingValues,
    onClickSend: () -> Unit,
    onClickReceive: () -> Unit,
    onScanNow: () -> Unit,
    onAddManualPeer: () -> Unit,
    onSelectRadarPeer: (PeerUiModel) -> Unit,
    onWifiDirect: () -> Unit,
    onScanQr: () -> Unit,
    onWebLink: () -> Unit,
    onOpenTransfers: () -> Unit,
    onCopyPairingCode: () -> Unit,
    onOpenHistoryItem: (HistoryUiModel) -> Unit,
    onMarkAsMyDevice: (String) -> Unit = {},
    onQueueForOfflinePeer: (String, String) -> Unit = { _, _ -> },
    onSyncClipboardToMyDevices: () -> Unit = {},
) {
    val s = soft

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

    val visibilityShort = when {
        state.visibilityMode.equals("Everyone", ignoreCase = true) -> "Everyone"
        state.visibilityMode.equals("ContactsOnly", ignoreCase = true) -> "Contacts"
        else -> "Hidden"
    }
    val timerText = state.timerRemainingSecs?.let { secs ->
        val m = (secs / 60).coerceAtLeast(0)
        val sec = (secs % 60).coerceAtLeast(0)
        "%d:%02d".format(m, sec)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "title") {
            SoftRiseIn(index = 0) {
                SoftScreenTitle(title = "Share", muted = "anything.", large = true)
            }
        }

        // 1. The two tiles that open the screen: what is ready to send, and who is nearby.
        item(key = "heroTiles") {
            SoftRiseIn(index = 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SoftPastelTile(
                        title = "Send",
                        value = state.stagedItems.size.toString(),
                        subtitle = when (state.stagedItems.size) {
                            0 -> "Pick files to drop"
                            1 -> "item staged"
                            else -> "items staged"
                        },
                        backgroundColor = soft.card,
                        onClick = onClickSend,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag("home_send_tile"),
                    )
                    SoftPastelTile(
                        title = "Receive",
                        value = sortedNearbyPeers.size.toString(),
                        subtitle = (if (sortedNearbyPeers.size == 1) "device nearby" else "devices nearby") +
                            " · " + (if (timerText != null) "$visibilityShort · $timerText" else visibilityShort),
                        backgroundColor = soft.accentSoft,
                        arrow = LucideIcons.ArrowDownLeft,
                        onClick = onClickReceive,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag("home_receive_tile"),
                    )
                }
            }
        }

        // 3. Nearby Devices Bubble Radar Section
        item(key = "nearbyHeader") {
            SoftSectionHeader(
                title = "Nearby devices",
                trailing = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SoftPill(
                            text = if (state.isScanning) "Scanning..." else "${sortedNearbyPeers.size} found",
                            tone = if (state.isScanning) SoftPillTone.SoftOrange else SoftPillTone.Ink,
                            onClick = { if (!state.isScanning) onScanNow() },
                        )
                        SoftPill(
                            text = "+ Code",
                            tone = SoftPillTone.Ghost,
                            onClick = onAddManualPeer,
                        )
                    }
                },
            )
        }

        item(key = "nearbyRadar") {
            SoftRiseIn(index = 2) {
                SoftNearbyArea(
                    peers = sortedNearbyPeers,
                    selectedPeerId = state.pendingTargetPeer?.deviceId,
                    isScanning = state.isScanning,
                    onPeerTap = onSelectRadarPeer,
                )
            }
        }

        // Extra peers or quick "Mark as My Device" list when nearby peers exist
        if (sortedNearbyPeers.isNotEmpty()) {
            itemsIndexed(sortedNearbyPeers, key = { _, p -> "peer-row-${p.deviceId}" }) { idx, peer ->
                SoftAnimatedItem {
                    val isMyDevice = peer.trustLevel.equals("MyDevice", ignoreCase = true)
                    val isBlocked = peer.trustLevel.equals("Blocked", ignoreCase = true)
                    val protoSuffix = if (peer.protocolKind != "NexSend") " · ${peer.protocolKind}" else ""
                    SoftFileRow(
                        title = peer.displayName + if (peer.isFavorite) " ★" else "",
                        meta = "${peer.platform} · ${peer.ipPort}$protoSuffix · ${peer.transportLabel}",
                        onClick = { onSelectRadarPeer(peer) },
                        leading = {
                            val (toneBg, toneInk) = softSeedTone(peer.displayName)
                            SoftAvatar(
                                backgroundColor = toneBg,
                                icon = softPlatformIcon(peer.platform),
                                iconTint = toneInk,
                                size = 44.dp,
                            )
                        },
                        actions = {
                            SoftPill(
                                text = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send",
                                tone = SoftPillTone.Ink,
                                onClick = { onSelectRadarPeer(peer) },
                            )
                            if (!isMyDevice && !isBlocked) {
                                SoftPill(
                                    text = "Mark as My Device",
                                    tone = SoftPillTone.Ghost,
                                    onClick = { onMarkAsMyDevice(peer.deviceId) },
                                )
                            }
                        },
                        trailing = if (isMyDevice) {
                            { SoftPill(text = "My device", tone = SoftPillTone.Ok) }
                        } else null,
                    )
                }
            }
        }

        // 4. My Devices & Clipboard Sync (Preserved personal devices & offline auto-queue)
        if (onlineMyDevices.isNotEmpty() || offlineMyDevices.isNotEmpty() || state.enableClipboardSync) {
            item(key = "myDevicesSection") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftSectionHeader(
                        title = "My devices",
                        trailing = if (state.enableClipboardSync) {
                            {
                                SoftPill(
                                    text = "Sync Clipboard",
                                    tone = SoftPillTone.SoftOrange,
                                    onClick = onSyncClipboardToMyDevices,
                                )
                            }
                        } else null,
                    )
                    if (onlineMyDevices.isEmpty() && offlineMyDevices.isEmpty()) {
                        SoftCard(contentPadding = PaddingValues(16.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(soft.sky, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        LucideIcons.ClipboardPaste,
                                        contentDescription = null,
                                        tint = soft.skyInk,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                                Text(
                                    text = "Mark a nearby peer as My Device to sync clipboard & queue offline transfers.",
                                    style = SoftType.meta.copy(fontSize = 13.sp),
                                    color = s.ink2,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    } else {
                        onlineMyDevices.forEach { dev ->
                            SoftFileRow(
                                title = dev.displayName,
                                meta = "${dev.platform} · Online · ${dev.transportLabel}",
                                onClick = { onSelectRadarPeer(dev) },
                                leading = {
                                    SoftAvatar(
                                        backgroundColor = soft.mint,
                                        icon = softPlatformIcon(dev.platform),
                                        iconTint = soft.mintInk,
                                        size = 44.dp,
                                    )
                                },
                                actions = {
                                    SoftPill(
                                        text = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send",
                                        tone = SoftPillTone.Ink,
                                        onClick = { onSelectRadarPeer(dev) },
                                    )
                                },
                            )
                        }
                        offlineMyDevices.forEach { dev ->
                            SoftFileRow(
                                title = dev.displayName,
                                meta = "${dev.platform} · Offline",
                                leading = {
                                    SoftAvatar(
                                        backgroundColor = soft.muted,
                                        icon = softPlatformIcon(dev.platform),
                                        iconTint = soft.ink2,
                                        size = 44.dp,
                                    )
                                },
                                actions = {
                                    SoftPill(
                                        text = "Queue for later",
                                        tone = SoftPillTone.Ghost,
                                        onClick = { onQueueForOfflinePeer(dev.deviceId, dev.displayName) },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        // 5. Quick Connect 4-Column Row (matching NexSend Soft reference)
        item(key = "quickConnect") {
            SoftRiseIn(index = 3) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftSectionHeader(title = "Quick connect")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftQuickTile(
                            label = "Scan QR",
                            icon = LucideIcons.QrCode,
                            iconBg = soft.mint,
                            iconTint = soft.mintInk,
                            onClick = onScanQr,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_scan_qr"),
                        )
                        SoftQuickTile(
                            label = "Web Share",
                            icon = LucideIcons.Globe,
                            iconBg = soft.lavender,
                            iconTint = soft.lavenderInk,
                            onClick = onWebLink,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_web_share"),
                        )
                        SoftQuickTile(
                            label = "Hotspot",
                            icon = LucideIcons.Wifi,
                            iconBg = soft.butter,
                            iconTint = soft.butterInk,
                            onClick = onWifiDirect,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_hotspot"),
                        )
                        SoftQuickTile(
                            label = "Code / IP",
                            icon = LucideIcons.Key,
                            iconBg = soft.peach,
                            iconTint = soft.peachInk,
                            onClick = onAddManualPeer,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_code_ip"),
                        )
                    }
                }
            }
        }

        // 6. Instant Pairing Code Card
        item(key = "pairingCode") {
            SoftCard(
                backgroundColor = s.card,
                contentPadding = PaddingValues(18.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Instant pairing code", style = SoftType.itemTitle, color = s.ink)
                        Text(
                            text = if (codeRevealed) "Share code or scan QR to pair" else "Hidden for screen privacy",
                            style = SoftType.meta,
                            color = s.ink2,
                        )
                    }
                    SoftCircleButton(
                        icon = LucideIcons.Copy,
                        contentDescription = "Copy pairing code",
                        onClick = onCopyPairingCode,
                        backgroundColor = s.canvas,
                    )
                }
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SoftChip(
                        label = if (codeRevealed) "Hide Code" else "Reveal My Code",
                        selected = codeRevealed,
                        leadingIcon = if (codeRevealed) LucideIcons.EyeOff else LucideIcons.Eye,
                        onClick = { codeRevealed = !codeRevealed },
                    )
                    SoftChip(
                        label = "Enter Peer Code",
                        selected = false,
                        leadingIcon = LucideIcons.Link2,
                        onClick = onAddManualPeer,
                    )
                }
                AnimatedVisibility(visible = codeRevealed) {
                    Column(modifier = Modifier.padding(top = 12.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(s.canvas, RoundedCornerShape(16.dp))
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                        ) {
                            SoftCodeBoxes(code = state.browserShareCode)
                        }
                    }
                }
            }
        }

        // 7. Recent Transfers
        if (state.historyItems.isNotEmpty()) {
            item(key = "recentHeader") {
                SoftSectionHeader(
                    title = "Recent transfers",
                    trailing = {
                        SoftPill(
                            text = "See all",
                            tone = SoftPillTone.Ghost,
                            onClick = onOpenTransfers,
                        )
                    },
                )
            }
            val topHistory = state.historyItems.take(4)
            itemsIndexed(topHistory, key = { _, h -> "home-hist-${h.transferId}" }) { _, h ->
                SoftAnimatedItem {
                    val isCompleted = h.status.equals("Completed", ignoreCase = true)
                    val isApk = h.direction.equals("Receiving", ignoreCase = true) &&
                        ApkBundleInstaller.isApkOrBundleName(h.fileName)
                    val canOpen = h.savedPaths.any { it.isNotBlank() }

                    SoftFileRow(
                        title = h.fileName,
                        meta = "${h.peerName} · ${NexSendAndroidBridge.formatShortSize(h.totalBytes)} · ${h.formattedTime}",
                        onClick = if (canOpen) ({ onOpenHistoryItem(h) }) else null,
                        leading = { SoftFileIconBox(categoryOrName = h.fileName) },
                        trailing = {
                            if (canOpen) {
                                SoftCircleButton(
                                    icon = if (isApk) LucideIcons.Download else LucideIcons.ExternalLink,
                                    contentDescription = if (isApk) "Install ${h.fileName}" else "Open ${h.fileName}",
                                    onClick = { onOpenHistoryItem(h) },
                                    size = 40.dp,
                                    backgroundColor = s.canvas,
                                    iconTint = s.accentText,
                                    iconSize = 17.dp,
                                )
                            } else {
                                SoftPill(
                                    text = if (isCompleted) "Done" else h.status,
                                    tone = if (isCompleted) SoftPillTone.Ok else SoftPillTone.Bad,
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}
