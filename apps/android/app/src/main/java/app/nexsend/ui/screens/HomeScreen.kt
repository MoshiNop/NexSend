package app.nexsend.ui.screens

import app.nexsend.ui.art.ConnectWay
import app.nexsend.ui.art.DevicePair
import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.art.FileKind
import app.nexsend.ui.art.FileKindCover
import app.nexsend.ui.art.FilePile
import app.nexsend.ui.art.WayPicture
import app.nexsend.ui.art.landing
import app.nexsend.ui.art.rememberSceneClock
import app.nexsend.ui.components.FilePicture
import app.nexsend.ui.theme.LocalSoftWindowLayout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import app.nexsend.ui.art.rememberSceneryListState
import app.nexsend.ui.components.HistoryAction
import app.nexsend.ui.components.HistoryMenuButton
import app.nexsend.ui.soft.SoftSettingRow
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.SoftRadarCapacity
import app.nexsend.ui.components.trustLabel
import app.nexsend.ui.components.countOf
import app.nexsend.ui.soft.SoftQuickTileRow
import app.nexsend.ui.soft.SoftQuickAction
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftCodeBoxes
import app.nexsend.ui.soft.SoftFileRow
import app.nexsend.ui.soft.SoftNearbyArea
import app.nexsend.ui.soft.SoftPastelTile
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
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
    onHistoryAction: (HistoryUiModel, HistoryAction) -> Unit = { _, _ -> },
    nearbyAsList: Boolean = false,
    onSetNearbyAsList: (Boolean) -> Unit = {},
    onOpenDevices: () -> Unit = {},
    onQueueForOfflinePeer: (String, String) -> Unit = { _, _ -> },
    onSyncClipboardToMyDevices: () -> Unit = {},
) {
    val s = soft

    val awayDevices = remember(state.trustedDevices, state.nearbyPeers) {
        val onlineIds = state.nearbyPeers.mapTo(HashSet()) { it.deviceId }
        state.trustedDevices
            .filter { it.deviceId !in onlineIds && trustLabel(it.trustLevel) in setOf("My device", "Paired") }
            .sortedByDescending { trustLabel(it.trustLevel) == "My device" }
    }
    val sortedNearbyPeers = remember(state.nearbyPeers) {
        state.nearbyPeers.filter { trustLabel(it.trustLevel) != "Blocked" }.sortedWith(
            compareByDescending<PeerUiModel> { it.trustLevel.equals("MyDevice", ignoreCase = true) }
                .thenByDescending { it.isFavorite },
        )
    }

    var codeRevealed by rememberSaveable { mutableStateOf(false) }

    val stagedCount = state.stagedItems.size

    val window = LocalSoftWindowLayout.current
    val fontScale = LocalDensity.current.fontScale
    val sceneryRoom = if (window.isCompactHeight) 26.dp else 76.dp
    // The tiles show their pictures beside the text where there is room, and small above it otherwise.
    val screenWidth = LocalConfiguration.current.screenWidthDp
    val roomyTiles = screenWidth >= 380 && fontScale <= 1.16f
    val tileClock = rememberSceneClock()

    LazyColumn(
        state = rememberSceneryListState(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "title") {
            SoftRiseIn(index = 0) {
                Column {
                    SoftScreenTitle(title = "Share", muted = "anything.")
                    // Room for the landscape between the title and the tiles.
                    Spacer(Modifier.height(sceneryRoom))
                }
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
                        value = stagedCount.toString(),
                        subtitle = when (stagedCount) {
                            0 -> "Choose files"
                            1 -> "file ready to send"
                            else -> "files ready to send"
                        },
                        backgroundColor = soft.card,
                        pictureWidth = if (roomyTiles) 80.dp else 0.dp,
                        picture = {
                            if (roomyTiles) {
                                FilePile(clock = tileClock, size = 46.dp)
                            } else {
                                FileKindCover(FileKind.Photo, "b", Modifier.landing(1), if (fontScale > 1.16f) 28.dp else 38.dp)
                            }
                        },
                        onClick = onClickSend,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag("home_send_tile"),
                    )
                    SoftPastelTile(
                        title = "Receive",
                        value = sortedNearbyPeers.size.toString(),
                        subtitle = if (sortedNearbyPeers.size == 1) "device nearby" else "devices nearby",
                        backgroundColor = soft.accentSoft,
                        pictureWidth = if (roomyTiles) 80.dp else 0.dp,
                        picture = {
                            if (roomyTiles) {
                                DevicePair(clock = tileClock, size = 66.dp)
                            } else {
                                DevicePicture("Windows", "laptop", Modifier.landing(2), if (fontScale > 1.16f) 28.dp else 40.dp)
                            }
                        },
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
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftPill(
                            text = if (state.isScanning) "Searching" else "Search again",
                            tone = SoftPillTone.Ghost,
                            onClick = { if (!state.isScanning) onScanNow() },
                        )
                        SoftCircleButton(
                            icon = if (nearbyAsList) LucideIcons.Radio else LucideIcons.ListRows,
                            contentDescription = if (nearbyAsList) "Show devices on the radar" else "Show devices as a list",
                            onClick = { onSetNearbyAsList(!nearbyAsList) },
                            size = 40.dp,
                            iconSize = 17.dp,
                        )
                    }
                },
            )
        }

        if (nearbyAsList && sortedNearbyPeers.isEmpty()) {
            item(key = "nearbyNone") {
                SoftCard(contentPadding = PaddingValues(18.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("No devices found yet", style = SoftType.itemTitle, color = s.ink)
                        Text(
                            text = "Open NexSend on the other device and connect both to the same Wi-Fi.",
                            style = SoftType.meta,
                            color = s.ink2,
                        )
                    }
                }
            }
        }
        if (!nearbyAsList) item(key = "nearbyRadar") {
            SoftRiseIn(index = 2) {
                SoftNearbyArea(
                    peers = sortedNearbyPeers,
                    selectedPeerId = state.pendingTargetPeer?.deviceId,
                    isScanning = state.isScanning,
                    onPeerTap = onSelectRadarPeer,
                    tapHint = if (stagedCount > 0) {
                        "Tap a device to send ${countOf(stagedCount, "file")}"
                    } else {
                        "Tap a device to send"
                    },
                )
            }
        }

        // As a list: every device. With the radar: the devices it has no room for.
        val listedPeers = if (nearbyAsList) sortedNearbyPeers else sortedNearbyPeers.drop(SoftRadarCapacity)
        itemsIndexed(listedPeers, key = { _, p -> "peer-row-${p.deviceId}" }) { _, peer ->
            SoftAnimatedItem {
                SoftFileRow(
                    title = peer.displayName,
                    meta = "${peer.platform} · ${trustLabel(peer.trustLevel)}",
                    metaCaps = false,
                    onClick = { onSelectRadarPeer(peer) },
                    leading = {
                        DevicePicture(peer.platform, peer.displayName, size = 48.dp, form = peer.formFactor)
                    },
                    trailing = { SoftPill(text = "Send", tone = SoftPillTone.Ink, onClick = { onSelectRadarPeer(peer) }) },
                )
            }
        }

        // Paired devices that are not on the network: files can wait for them.
        if (awayDevices.isNotEmpty()) {
            item(key = "awayHeader") {
                SoftSectionHeader(
                    title = "Paired, away now",
                    trailing = { SoftPill(text = "All devices", tone = SoftPillTone.Ghost, onClick = onOpenDevices) },
                )
            }
            itemsIndexed(awayDevices.take(3), key = { _, d -> "away-${d.deviceId}" }) { _, dev ->
                SoftFileRow(
                    title = dev.displayName,
                    meta = "${dev.platform} · ${trustLabel(dev.trustLevel)}",
                    metaCaps = false,
                    leading = {
                        DevicePicture(dev.platform, dev.displayName, size = 48.dp, away = true)
                    },
                    trailing = {
                        SoftPill(
                            text = "Send later",
                            tone = SoftPillTone.Ghost,
                            onClick = { onQueueForOfflinePeer(dev.deviceId, dev.displayName) },
                        )
                    },
                )
            }
        }

        if (state.enableClipboardSync) {
            item(key = "clipboard") {
                SoftSettingGroup {
                    SoftSettingRow(
                        icon = LucideIcons.ClipboardPaste,
                        iconBg = soft.sky,
                        iconTint = soft.skyInk,
                        title = "Send clipboard",
                        subtitle = "To the devices marked as My device",
                        onClick = onSyncClipboardToMyDevices,
                    )
                }
            }
        }

        // 5. Quick Connect 4-Column Row (matching NexSend Soft reference)
        item(key = "quickConnect") {
            SoftRiseIn(index = 3) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftSectionHeader(title = "Other ways to connect")
                    SoftQuickTileRow(
                        actions = listOf(
                            SoftQuickAction("Scan QR", LucideIcons.QrCode, soft.mint, soft.mintInk, "quick_scan_qr", onScanQr) { WayPicture(ConnectWay.ScanQr, Modifier.landing(0)) },
                            SoftQuickAction("Web link", LucideIcons.Globe, soft.lavender, soft.lavenderInk, "quick_web_share", onWebLink) { WayPicture(ConnectWay.WebLink, Modifier.landing(1)) },
                            SoftQuickAction("Hotspot", LucideIcons.Wifi, soft.butter, soft.butterInk, "quick_hotspot", onWifiDirect) { WayPicture(ConnectWay.Hotspot, Modifier.landing(2)) },
                            SoftQuickAction("Code", LucideIcons.Key, soft.peach, soft.peachInk, "quick_code_ip", onAddManualPeer) { WayPicture(ConnectWay.Code, Modifier.landing(3)) },
                        ),
                    )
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
                        Text("Your pair code", style = SoftType.itemTitle, color = s.ink)
                        Text(
                            text = if (codeRevealed) "Type it on the other device to pair" else "Covered, so nobody reads it over your shoulder",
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
                        label = if (codeRevealed) "Hide code" else "Show code",
                        selected = codeRevealed,
                        leadingIcon = if (codeRevealed) LucideIcons.EyeOff else LucideIcons.Eye,
                        onClick = { codeRevealed = !codeRevealed },
                    )
                    SoftChip(
                        label = "Enter a code",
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
                    title = "Recent",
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
                    val canOpen = h.savedPaths.any { it.isNotBlank() }

                    SoftFileRow(
                        title = h.fileName,
                        meta = listOfNotNull(
                            h.status.takeIf { !isCompleted },
                            h.peerName,
                            NexSendAndroidBridge.formatShortSize(h.totalBytes),
                            h.formattedTime,
                        ).joinToString(" · "),
                        metaCaps = false,
                        onClick = if (canOpen) ({ onOpenHistoryItem(h) }) else null,
                        leading = { FilePicture(h.fileName, saved = h.savedPaths.firstOrNull { it.isNotBlank() }, category = h.kind) },
                        end = {
                            HistoryMenuButton(h, state.retryableTransferIds, onHistoryAction)
                        },
                    )
                }
            }
        }
    }
}
