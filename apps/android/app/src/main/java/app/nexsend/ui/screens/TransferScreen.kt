package app.nexsend.ui.screens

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.TransferItemProgressUiModel
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.design.OceanWavesBackdrop
import app.nexsend.ui.design.TransferWaveRing
import app.nexsend.ui.glass.EmptyHero
import app.nexsend.ui.glass.GlassChip
import app.nexsend.ui.glass.GlassCircle
import app.nexsend.ui.glass.GlassDialog
import app.nexsend.ui.glass.GlassIcon
import app.nexsend.ui.glass.GlassLoader
import app.nexsend.ui.glass.GlassPanel
import app.nexsend.ui.glass.GlassPill
import app.nexsend.ui.glass.Section
import app.nexsend.ui.glass.WashPanel
import app.nexsend.ui.glass.cardPaint
import app.nexsend.ui.glass.chipRowFade
import app.nexsend.ui.glass.pressable
import app.nexsend.ui.glass.riseIn
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransferScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onAddFiles: () -> Unit,
    onAddFolder: () -> Unit = {},
    onOpenQrScanner: () -> Unit = {},
    onOpenManualPeer: () -> Unit = {},
    onOpenWebShare: () -> Unit = {},
    onSendToPeer: (PeerUiModel) -> Unit,
    onOpenHistoryItem: (HistoryUiModel) -> Unit,
) {
    val c = clear
    val orderedTransfers = remember(state.activeTransfers) {
        state.activeTransfers.sortedBy { it.isTerminal }
    }
    val activeNonTerminal = remember(orderedTransfers) {
        orderedTransfers.filter { !it.isTerminal }
    }
    val primaryActive = orderedTransfers.firstOrNull()
    var confirmClearHistory by remember { mutableStateOf(false) }

    val enabledStagedCount = remember(state.stagedItems) {
        state.stagedItems.count { !it.isPaused }
    }
    val chromeInsets = app.nexsend.ui.glass.LocalScreenChromeInsets.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = chromeInsets.top, bottom = chromeInsets.bottom),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Live Transfer Spotlight Card
        item(key = "spotlight") {
            val isActivelyMoving = primaryActive != null && !primaryActive.isPaused && !primaryActive.isTerminal
            GlassPanel(
                shape = RoundedCornerShape(30.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .riseIn(0, "transferSpotlight"),
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    OceanWavesBackdrop(
                        isDark = c.isDark,
                        active = isActivelyMoving,
                        modifier = Modifier
                            .matchParentSize()
                            .align(Alignment.BottomCenter),
                    )

                    if (primaryActive != null) {
                        val formattedSpeed = NexSendAndroidBridge.formatTransferSpeed(primaryActive.speedBytesPerSec)
                        val canRetryPrimary = primaryActive.isTerminal &&
                            !primaryActive.statusLabel.equals("Completed", ignoreCase = true) &&
                            primaryActive.transferId in state.retryableTransferIds

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TransferWaveRing(
                                progress = primaryActive.percentComplete.coerceIn(0f, 1f),
                                primaryLabel = if (primaryActive.isPaused) "Paused" else formattedSpeed,
                                secondaryLabel = primaryActive.direction,
                                size = 152.dp,
                            )

                            Text(
                                text = "${primaryActive.peerName} • ${primaryActive.itemCount} item(s)",
                                style = ClearType.card,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )

                            val etaText = primaryActive.etaSeconds?.let { s ->
                                if (s >= 60) "${s / 60}m ${s % 60}s left" else "${s}s left"
                            } ?: primaryActive.statusLabel

                            Text(
                                text = "${primaryActive.statusLabel} • $etaText",
                                style = ClearType.sub,
                                color = c.muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (primaryActive.isTerminal) {
                                    if (canRetryPrimary) {
                                        GlassPill(
                                            label = "Retry",
                                            accent = Candy.Sky,
                                            onClick = { bridge.retryOutgoingTransfer(primaryActive.transferId) },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    GlassPill(
                                        label = "Dismiss",
                                        onClick = { bridge.dismissTransfer(primaryActive.transferId) },
                                        modifier = Modifier.weight(1f),
                                    )
                                } else {
                                    GlassPill(
                                        label = if (primaryActive.isPaused) "Resume" else "Pause",
                                        accent = Candy.Sky,
                                        leading = {
                                            Icon(
                                                if (primaryActive.isPaused) LucideIcons.Play else LucideIcons.Pause,
                                                null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                        onClick = {
                                            bridge.controlTransfer(primaryActive.transferId, pause = !primaryActive.isPaused)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    GlassPill(
                                        label = "Cancel",
                                        accent = Candy.Tomato,
                                        onClick = { bridge.cancelSingleTransfer(primaryActive.transferId) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            if (primaryActive.items.isNotEmpty()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "Files in Transfer (${primaryActive.items.size})",
                                        style = ClearType.label,
                                        color = c.muted,
                                    )
                                    primaryActive.items.forEach { fileItem ->
                                        TransferItemProgressRow(
                                            transferId = primaryActive.transferId,
                                            item = fileItem,
                                            isSessionTerminal = primaryActive.isTerminal,
                                            bridge = bridge,
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                GlassPill(
                                    label = "+ Add Files",
                                    onClick = onAddFiles,
                                    modifier = Modifier.weight(1f),
                                )
                                GlassPill(
                                    label = "+ Folder",
                                    onClick = onAddFolder,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TransferWaveRing(
                                progress = 0f,
                                primaryLabel = if (state.stagedItems.isNotEmpty()) "${state.stagedItems.size} queued" else "Idle",
                                secondaryLabel = "Encrypted LAN",
                                size = 140.dp,
                                headlineOverride = "Ready",
                            )
                            Text("No Active Transfer", style = ClearType.card, color = c.ink)
                            Text(
                                text = "Stage files or folders below, then tap a recipient or share over Web Link.",
                                style = ClearType.sub,
                                color = c.muted,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                GlassPill(
                                    label = "+ Add Files",
                                    accent = Candy.Sky,
                                    onClick = onAddFiles,
                                    modifier = Modifier.weight(1f),
                                )
                                GlassPill(
                                    label = "+ Folder",
                                    onClick = onAddFolder,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Send Queued Items Hub
        if (state.stagedItems.isNotEmpty()) {
            item(key = "stagedSendHub") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .cardPaint(CardTone.Ice, radius = 26.dp)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = if (enabledStagedCount == state.stagedItems.size) {
                            "Ready to Send (${state.stagedItems.size} item(s))"
                        } else {
                            "Ready to Send ($enabledStagedCount of ${state.stagedItems.size} enabled)"
                        },
                        style = ClearType.card,
                        color = c.ink,
                    )

                    if (state.nearbyPeers.isNotEmpty()) {
                        val hasFolderStaged = state.stagedItems.any {
                            it.kind.equals("FolderItem", ignoreCase = true) ||
                                it.kind.equals("Directory", ignoreCase = true) ||
                                it.name.contains('/')
                        }
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().chipRowFade(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(end = 20.dp),
                        ) {
                            items(state.nearbyPeers, key = { it.deviceId }) { peer ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    GlassPill(
                                        label = "Send to ${peer.displayName}",
                                        enabled = enabledStagedCount > 0,
                                        accent = Candy.Sky,
                                        leading = { Icon(LucideIcons.Send, null, modifier = Modifier.size(15.dp)) },
                                        onClick = { onSendToPeer(peer) },
                                    )
                                    if (hasFolderStaged) {
                                        GlassPill(
                                            label = "Sync Delta",
                                            enabled = enabledStagedCount > 0,
                                            accent = Candy.Mint,
                                            onClick = { bridge.syncStagedFolderDeltaToPeer(peer.deviceId, peer.displayName) },
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "No nearby devices detected yet — scan a peer's QR, enter a pairing code, or share via Web Link:",
                            style = ClearType.sub,
                            color = c.muted,
                        )
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassChip(
                            label = "Scan QR",
                            selected = false,
                            leading = { Icon(LucideIcons.QrCode, null, modifier = Modifier.size(15.dp)) },
                            onClick = onOpenQrScanner,
                        )
                        GlassChip(label = "Enter Code", selected = false, onClick = onOpenManualPeer)
                        GlassChip(
                            label = if (state.isScanning) "Scanning…" else "Rescan",
                            selected = state.isScanning,
                            onClick = { if (!state.isScanning) bridge.scanNetwork() },
                            accent = Candy.Sky,
                        )
                        GlassChip(
                            label = "Web Link",
                            selected = state.browserShareRunning,
                            leading = { Icon(LucideIcons.Globe, null, modifier = Modifier.size(15.dp)) },
                            onClick = {
                                if (!state.browserShareRunning) {
                                    bridge.setBrowserShareStatus(true)
                                }
                                onOpenWebShare()
                            },
                            accent = Candy.Mint,
                        )
                    }
                }
            }
        }

        if (state.isStagingFiles) {
            item(key = "stagingNotice") {
                WashPanel(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        GlassLoader(size = 44.dp, color = Candy.Sky)
                        Text(
                            text = "Staging ${state.stagingFileCount.coerceAtLeast(1)} item(s)...",
                            style = ClearType.item,
                            color = c.ink,
                        )
                    }
                }
            }
        }

        // 3. Secondary Transfers
        if (orderedTransfers.size > 1) {
            item(key = "otherTransfersHeader") {
                Section(title = "Other Transfers (${orderedTransfers.size - 1})") {}
            }
            items(orderedTransfers.drop(1), key = { it.transferId }) { t ->
                val secondarySpeed = NexSendAndroidBridge.formatTransferSpeed(t.speedBytesPerSec)
                val canRetry = t.isTerminal &&
                    !t.statusLabel.equals("Completed", ignoreCase = true) &&
                    t.transferId in state.retryableTransferIds
                val isQueuedWaiting = !t.isTerminal &&
                    (t.statusLabel.contains("Waiting", ignoreCase = true) ||
                        t.statusLabel.contains("Queued", ignoreCase = true))

                WashPanel(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column {
                            Text(
                                text = "${t.direction} • ${t.peerName} (${(t.percentComplete * 100f).toInt().coerceIn(0, 100)}%)",
                                style = ClearType.item.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${t.statusLabel} • $secondarySpeed • ${t.itemCount} item(s)",
                                style = ClearType.sub,
                                color = c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (t.isTerminal) {
                                if (canRetry) {
                                    GlassPill(
                                        label = "Retry",
                                        accent = Candy.Sky,
                                        onClick = { bridge.retryOutgoingTransfer(t.transferId) },
                                    )
                                }
                                GlassChip(
                                    label = "Dismiss",
                                    selected = false,
                                    onClick = { bridge.dismissTransfer(t.transferId) },
                                )
                            } else {
                                if (isQueuedWaiting) {
                                    GlassPill(
                                        label = "Send Next",
                                        accent = Candy.Grape,
                                        leading = { Icon(LucideIcons.Send, null, modifier = Modifier.size(14.dp)) },
                                        onClick = { bridge.prioritizeQueuedTransfer(t.transferId) },
                                    )
                                }
                                GlassPill(
                                    label = if (t.isPaused) "Resume" else "Pause",
                                    accent = Candy.Sky,
                                    leading = {
                                        Icon(
                                            if (t.isPaused) LucideIcons.Play else LucideIcons.Pause,
                                            null,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    },
                                    onClick = { bridge.controlTransfer(t.transferId, pause = !t.isPaused) },
                                )
                                GlassPill(
                                    label = "Cancel",
                                    accent = Candy.Tomato,
                                    onClick = { bridge.cancelSingleTransfer(t.transferId) },
                                )
                            }
                        }

                        if (t.items.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                t.items.forEach { fileItem ->
                                    TransferItemProgressRow(
                                        transferId = t.transferId,
                                        item = fileItem,
                                        isSessionTerminal = t.isTerminal,
                                        bridge = bridge,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Batch Actions
        val hasMultipleRunning = activeNonTerminal.size > 1
        val hasFinishedTransfers = orderedTransfers.any { it.isTerminal }
        if (hasMultipleRunning || hasFinishedTransfers) {
            item(key = "batchActions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (hasMultipleRunning) {
                        GlassPill(
                            label = if (state.isAllPaused) "Resume All" else "Pause All",
                            accent = Candy.Sky,
                            onClick = { bridge.togglePauseAllTransfers() },
                            modifier = Modifier.weight(1f),
                        )
                        GlassPill(
                            label = "Cancel All (${activeNonTerminal.size})",
                            accent = Candy.Tomato,
                            onClick = { bridge.cancelAllActiveTransfers() },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (hasFinishedTransfers) {
                        GlassPill(
                            label = "Clear Finished",
                            onClick = { bridge.dismissFinishedTransfers() },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // 5. Staged Queue
        item(key = "queueHeader") {
            Section(
                title = "Staged Queue (${state.stagedItems.size})",
                actionLabel = if (state.stagedItems.isNotEmpty()) "Clear Queue" else null,
                onAction = if (state.stagedItems.isNotEmpty()) ({ bridge.clearStagedQueue() }) else null,
            ) {}
        }

        if (state.stagedItems.isEmpty()) {
            item(key = "emptyQueue") {
                EmptyHero(
                    icon = LucideIcons.FolderPlus,
                    title = "Transfer queue is empty",
                    subtitle = "Use + Add Files or + Folder in the top card, or stage media from Files.",
                    tint = Candy.Mint,
                )
            }
        } else {
            itemsIndexed(state.stagedItems, key = { _, item -> item.fileId }) { idx, item ->
                WashPanel(
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .riseIn(idx.coerceAtMost(6), "staged-${item.fileId}"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 58.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(
                            checked = !item.isPaused,
                            onCheckedChange = { bridge.togglePauseSingleFile(item.fileId) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics {
                                    contentDescription = if (item.isPaused) {
                                        "Include ${item.name} in next send"
                                    } else {
                                        "Exclude ${item.name} from next send"
                                    }
                                },
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .alpha(if (item.isPaused) 0.55f else 1f),
                        ) {
                            Text(
                                text = item.name,
                                style = ClearType.item,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append("${item.kind} • ${NexSendAndroidBridge.formatShortSize(item.sizeBytes)}")
                                    if (item.isPaused) append(" • Excluded from next send")
                                },
                                style = ClearType.sub,
                                color = c.muted,
                            )
                        }
                        GlassCircle(
                            onClick = { bridge.removeOrTrashQueueItem(item) },
                            size = 38.dp,
                        ) {
                            Icon(
                                imageVector = LucideIcons.Close,
                                contentDescription = "Remove ${item.name} from queue",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        // 6. Transfer History
        item(key = "historyHeader") {
            Section(
                title = "Transfer History (${state.historyItems.size})",
                actionLabel = if (state.historyItems.isNotEmpty()) "Clear History" else null,
                onAction = if (state.historyItems.isNotEmpty()) ({ confirmClearHistory = true }) else null,
            ) {}
        }

        if (state.historyItems.isEmpty()) {
            item(key = "emptyHistory") {
                WashPanel(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (state.privacyNoHistoryMode) {
                            "Privacy Mode is active — transfer history is not recorded."
                        } else {
                            "Completed and interrupted transfers appear here automatically."
                        },
                        style = ClearType.sub,
                        color = c.muted,
                        modifier = Modifier.padding(18.dp),
                    )
                }
            }
        } else {
            itemsIndexed(state.historyItems, key = { _, h -> h.transferId }) { idx, h ->
                val canOpenLocal = h.savedPaths.any { it.isNotBlank() }
                val isFailedOrCancelled = !h.status.equals("Completed", ignoreCase = true)
                val canRetryHistory = isFailedOrCancelled && h.transferId in state.retryableTransferIds
                val isIncomingApk = h.direction.equals("Receiving", ignoreCase = true) &&
                    ApkBundleInstaller.isApkOrBundleName(h.fileName)

                WashPanel(
                    shape = RoundedCornerShape(22.dp),
                    modifier = (if (canOpenLocal) Modifier.pressable(onClick = { onOpenHistoryItem(h) }, role = Role.Button) else Modifier)
                        .fillMaxWidth()
                        .riseIn(idx.coerceAtMost(6), "hist-${h.transferId}"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 60.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        GlassIcon(
                            tint = if (isFailedOrCancelled) Candy.Tomato else Candy.Lime,
                            size = 38.dp,
                        ) {
                            Text(
                                text = if (isFailedOrCancelled) "!" else "✓",
                                style = ClearType.item.copy(fontWeight = FontWeight.ExtraBold),
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "${h.direction} • ${h.fileName}",
                                style = ClearType.item.copy(fontSize = 15.sp),
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${h.peerName} • ${NexSendAndroidBridge.formatShortSize(h.totalBytes)} • ${h.status} • ${h.formattedTime}",
                                style = ClearType.sub.copy(fontSize = 12.sp),
                                color = if (isFailedOrCancelled) Candy.Tomato else c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (canRetryHistory) {
                            GlassPill(
                                label = "Retry",
                                accent = Candy.Sky,
                                onClick = { bridge.retryOutgoingTransfer(h.transferId) },
                            )
                        } else if (canOpenLocal) {
                            GlassChip(
                                label = if (isIncomingApk) "Install" else "Open",
                                selected = true,
                                accent = Candy.Sky,
                                onClick = { onOpenHistoryItem(h) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClearHistory) {
        GlassDialog(onDismiss = { confirmClearHistory = false }) {
            Text("Clear Transfer History?", style = ClearType.heading.copy(fontSize = 20.sp), color = c.ink)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "This clears your transfer activity log in NexSend. Downloaded files remain untouched on your device.",
                style = ClearType.body,
                color = c.muted,
            )
            Spacer(Modifier.height(18.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassPill(
                    label = "Cancel",
                    onClick = { confirmClearHistory = false },
                    modifier = Modifier.weight(1f),
                )
                GlassPill(
                    label = "Clear Log",
                    accent = Candy.Tomato,
                    onClick = {
                        confirmClearHistory = false
                        bridge.clearTransferHistory()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TransferItemProgressRow(
    transferId: String,
    item: TransferItemProgressUiModel,
    isSessionTerminal: Boolean,
    bridge: NexSendAndroidBridge,
) {
    val c = clear
    val pctInt = (item.percentComplete * 100f).toInt().coerceIn(0, 100)
    val badgeTint = when (item.statusLabel) {
        "Completed" -> Candy.Lime
        "Failed", "Cancelled" -> Candy.Tomato
        "Transferring", "Verifying" -> Candy.Sky
        else -> Candy.InkBlue
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (c.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.56f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = item.relativePath,
                style = ClearType.sub.copy(fontWeight = FontWeight.Bold),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = item.statusLabel,
                style = ClearType.hint.copy(fontWeight = FontWeight.Bold),
                color = badgeTint,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(badgeTint.copy(alpha = if (c.isDark) 0.22f else 0.14f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            if (!isSessionTerminal &&
                (item.statusLabel == "Transferring" || item.statusLabel == "Waiting" || item.statusLabel == "Paused")
            ) {
                val isItemPaused = item.statusLabel == "Paused"
                GlassChip(
                    label = if (isItemPaused) "Resume" else "Pause",
                    selected = false,
                    onClick = { bridge.controlTransferFile(transferId, item.fileId, !isItemPaused) },
                )
            }
        }
        LinearProgressIndicator(
            progress = { item.percentComplete.coerceIn(0f, 1f) },
            color = badgeTint,
            trackColor = c.hair,
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(CircleShape),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${NexSendAndroidBridge.formatShortSize(item.bytesTransferred)} / ${NexSendAndroidBridge.formatShortSize(item.totalBytes)}",
                style = ClearType.hint,
                color = c.muted,
            )
            Text(
                text = "$pctInt%",
                style = ClearType.num.copy(fontSize = 11.5.sp),
                color = badgeTint,
            )
        }
    }
}
