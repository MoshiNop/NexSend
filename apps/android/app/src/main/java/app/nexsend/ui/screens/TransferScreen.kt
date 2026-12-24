package app.nexsend.ui.screens

import app.nexsend.ui.soft.SoftLabel
import app.nexsend.ui.soft.SoftScreenTitle
import app.nexsend.ui.soft.SoftAnimatedItem
import app.nexsend.ui.soft.SoftButtonRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftFileIconBox
import app.nexsend.ui.soft.SoftFileRow
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftProgressBar
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftSectionHeader
import app.nexsend.ui.soft.SoftSegmentedControl
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftTimelineStep
import app.nexsend.ui.soft.SoftTransferHeroCard
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransferScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    contentPadding: PaddingValues,
    onAddFiles: () -> Unit,
    onAddFolder: () -> Unit = {},
    onOpenQrScanner: () -> Unit = {},
    onOpenManualPeer: () -> Unit = {},
    onOpenWebShare: () -> Unit = {},
    onSendToPeer: (PeerUiModel) -> Unit,
    onOpenHistoryItem: (HistoryUiModel) -> Unit,
) {
    val s = soft
    val orderedTransfers = remember(state.activeTransfers) {
        state.activeTransfers.sortedBy { it.isTerminal }
    }
    val activeNonTerminal = remember(orderedTransfers) {
        orderedTransfers.filter { !it.isTerminal }
    }
    val primaryActive = orderedTransfers.firstOrNull()
    var confirmClearHistory by remember { mutableStateOf(false) }
    var selectedSegment by rememberSaveable { mutableIntStateOf(0) } // 0=Active, 1=Queue, 2=History

    val enabledStagedCount = remember(state.stagedItems) {
        state.stagedItems.count { !it.isPaused }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "title") {
            SoftRiseIn(index = 0) {
                SoftScreenTitle(title = "Transfer")
            }
        }

        // 1. Segmented Switcher
        item(key = "header") {
            SoftRiseIn(index = 0) {
                SoftSegmentedControl(
                    options = listOf(
                        "Active",
                        if (state.stagedItems.isNotEmpty()) "Queue (${state.stagedItems.size})" else "Queue",
                        "History",
                    ),
                    selectedIndex = selectedSegment,
                    onSelect = { selectedSegment = it },
                    modifier = Modifier.testTag("transfer_segment_control"),
                )
            }
        }

        // Staging spinner banner (shown across all segments while staging files)
        if (state.isStagingFiles) {
            item(key = "stagingNotice") {
                SoftCard(contentPadding = PaddingValues(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                            color = s.accentText,
                        )
                        Text(
                            text = "Staging ${state.stagingFileCount.coerceAtLeast(1)} item(s)...",
                            style = SoftType.itemTitle,
                            color = s.ink,
                        )
                    }
                }
            }
        }

        // ============ ACTIVE TAB ============
        if (selectedSegment == 0) {
            item(key = "heroTransfer") {
                SoftRiseIn(index = 1) {
                    if (primaryActive != null) {
                        val formattedSpeed = NexSendAndroidBridge.formatTransferSpeed(primaryActive.speedBytesPerSec)
                        val pctInt = (primaryActive.percentComplete * 100f).toInt().coerceIn(0, 100)
                        val etaText = primaryActive.etaSeconds?.let { secs ->
                            if (secs >= 60) "${secs / 60}m ${secs % 60}s left" else "${secs}s left"
                        } ?: primaryActive.statusLabel
                        val canRetryPrimary = primaryActive.isTerminal &&
                            !primaryActive.statusLabel.equals("Completed", ignoreCase = true) &&
                            primaryActive.transferId in state.retryableTransferIds

                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SoftTransferHeroCard(
                                title = "${primaryActive.direction} · ${primaryActive.peerName}",
                                subtitle = "${primaryActive.itemCount} item(s) · ${primaryActive.statusLabel}",
                                percent = pctInt,
                                speedText = if (primaryActive.isPaused) "Paused" else formattedSpeed,
                                etaText = etaText,
                                isPaused = primaryActive.isPaused,
                                isTerminal = primaryActive.isTerminal,
                                cancelLabel = when {
                                    canRetryPrimary -> "Retry"
                                    primaryActive.isTerminal -> "Dismiss"
                                    else -> "Cancel"
                                },
                                onPauseOrResume = {
                                    bridge.controlTransfer(primaryActive.transferId, pause = !primaryActive.isPaused)
                                },
                                onCancelOrRetry = {
                                    when {
                                        canRetryPrimary -> bridge.retryOutgoingTransfer(primaryActive.transferId)
                                        primaryActive.isTerminal -> bridge.dismissTransfer(primaryActive.transferId)
                                        else -> bridge.cancelSingleTransfer(primaryActive.transferId)
                                    }
                                },
                            )

                            if (primaryActive.items.isNotEmpty()) {
                                SoftCard(contentPadding = PaddingValues(14.dp)) {
                                    SoftLabel(
                                        text = "Files in transfer (${primaryActive.items.size})",
                                        modifier = Modifier.padding(bottom = 8.dp),
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        primaryActive.items.forEach { fileItem ->
                                            SoftTransferItemProgressRow(
                                                transferId = primaryActive.transferId,
                                                item = fileItem,
                                                isSessionTerminal = primaryActive.isTerminal,
                                                bridge = bridge,
                                            )
                                        }
                                    }
                                }
                            }

                            SoftButtonRow(
                                modifier = Modifier.fillMaxWidth(),
                                spacing = 10.dp,
                            ) {
                                SoftButton(
                                    label = "+ Add Files",
                                    variant = SoftButtonVariant.Soft,
                                    onClick = onAddFiles,
                                )
                                SoftButton(
                                    label = "+ Folder",
                                    variant = SoftButtonVariant.Soft,
                                    onClick = onAddFolder,
                                )
                            }
                        }
                    } else {
                        SoftCard(
                            backgroundColor = s.accentSoft,
                            shape = RoundedCornerShape(28.dp),
                            contentPadding = PaddingValues(22.dp),
                        ) {
                            Text(
                                text = if (state.stagedItems.isNotEmpty()) "${state.stagedItems.size} item(s) staged" else "Ready to transfer",
                                style = SoftType.tileTitle,
                                color = s.onAccentSoft,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Add files or a folder below, then tap a nearby device or share over Web Link.",
                                style = SoftType.body,
                                color = s.onAccentSoft.copy(alpha = 0.78f),
                            )
                            Spacer(Modifier.height(16.dp))
                            SoftButtonRow(
                                modifier = Modifier.fillMaxWidth(),
                                spacing = 10.dp,
                            ) {
                                SoftButton(
                                    label = "+ Add Files",
                                    variant = SoftButtonVariant.OnPastelInk,
                                    onClick = onAddFiles,
                                    modifier = Modifier
                                        .testTag("transfer_add_files_btn"),
                                )
                                SoftButton(
                                    label = "+ Folder",
                                    variant = SoftButtonVariant.OnPastelWhite,
                                    onClick = onAddFolder,
                                    modifier = Modifier
                                        .testTag("transfer_add_folder_btn"),
                                )
                            }
                        }
                    }
                }
            }

            // Secondary active/finished transfers
            if (orderedTransfers.size > 1) {
                item(key = "otherTransfersHeader") {
                    SoftSectionHeader(title = "Other transfers (${orderedTransfers.size - 1})")
                }
                items(orderedTransfers.drop(1), key = { it.transferId }) { t ->
                    SoftAnimatedItem {
                        val secondarySpeed = NexSendAndroidBridge.formatTransferSpeed(t.speedBytesPerSec)
                        val canRetry = t.isTerminal &&
                            !t.statusLabel.equals("Completed", ignoreCase = true) &&
                            t.transferId in state.retryableTransferIds
                        val isQueuedWaiting = !t.isTerminal &&
                            (t.statusLabel.contains("Waiting", ignoreCase = true) ||
                                t.statusLabel.contains("Queued", ignoreCase = true))

                        SoftCard(contentPadding = PaddingValues(16.dp)) {
                            Text(
                                text = "${t.direction} · ${t.peerName} (${(t.percentComplete * 100f).toInt().coerceIn(0, 100)}%)",
                                style = SoftType.itemTitle,
                                color = s.ink,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${t.statusLabel} · $secondarySpeed · ${t.itemCount} item(s)",
                                style = SoftType.meta.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                                color = s.ink2,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            Spacer(Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (t.isTerminal) {
                                    if (canRetry) {
                                        SoftButton(
                                            label = "Retry",
                                            variant = SoftButtonVariant.Primary,
                                            onClick = { bridge.retryOutgoingTransfer(t.transferId) },
                                        )
                                    }
                                    SoftButton(
                                        label = "Dismiss",
                                        variant = SoftButtonVariant.Soft,
                                        onClick = { bridge.dismissTransfer(t.transferId) },
                                    )
                                } else {
                                    if (isQueuedWaiting) {
                                        SoftButton(
                                            label = "Send Next",
                                            leadingIcon = LucideIcons.Send,
                                            variant = SoftButtonVariant.Primary,
                                            onClick = { bridge.prioritizeQueuedTransfer(t.transferId) },
                                        )
                                    }
                                    SoftButton(
                                        label = if (t.isPaused) "Resume" else "Pause",
                                        leadingIcon = if (t.isPaused) LucideIcons.Play else LucideIcons.Pause,
                                        // One filled button per card: pausing is the quieter action
                                        // while "Send Next" is on offer.
                                        variant = if (isQueuedWaiting) SoftButtonVariant.Soft else SoftButtonVariant.Ink,
                                        onClick = { bridge.controlTransfer(t.transferId, pause = !t.isPaused) },
                                    )
                                    SoftButton(
                                        label = "Cancel",
                                        variant = SoftButtonVariant.Danger,
                                        onClick = { bridge.cancelSingleTransfer(t.transferId) },
                                    )
                                }
                            }
                            if (t.items.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    t.items.forEach { fileItem ->
                                        SoftTransferItemProgressRow(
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

            // Batch Controls for multiple transfers
            val hasMultipleRunning = activeNonTerminal.size > 1
            val hasFinishedTransfers = orderedTransfers.any { it.isTerminal }
            if (hasMultipleRunning || hasFinishedTransfers) {
                item(key = "batchTransferActions") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (hasMultipleRunning) {
                            SoftButton(
                                label = if (state.isAllPaused) "Resume All" else "Pause All",
                                variant = SoftButtonVariant.Ink,
                                onClick = { bridge.togglePauseAllTransfers() },
                                modifier = Modifier.weight(1f),
                            )
                            SoftButton(
                                label = "Cancel All (${activeNonTerminal.size})",
                                variant = SoftButtonVariant.Danger,
                                onClick = { bridge.cancelAllActiveTransfers() },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (hasFinishedTransfers) {
                            SoftButton(
                                label = "Clear Finished",
                                variant = SoftButtonVariant.Soft,
                                onClick = { bridge.dismissFinishedTransfers() },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // ============ STAGED SEND HUB (shown on Active & Queue tabs when items are staged) ============
        if ((selectedSegment == 0 || selectedSegment == 1) && state.stagedItems.isNotEmpty()) {
            item(key = "stagedSendHub") {
                SoftCard(
                    backgroundColor = soft.lavender,
                    shape = RoundedCornerShape(28.dp),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Text(
                        text = if (enabledStagedCount == state.stagedItems.size) {
                            "Ready to send (${state.stagedItems.size} item(s))"
                        } else {
                            "Ready to send ($enabledStagedCount of ${state.stagedItems.size} enabled)"
                        },
                        style = SoftType.sectionTitle,
                        color = soft.ink,
                    )
                    Spacer(Modifier.height(10.dp))

                    if (state.nearbyPeers.isNotEmpty()) {
                        val hasFolderStaged = state.stagedItems.any {
                            it.kind.equals("FolderItem", ignoreCase = true) ||
                                it.kind.equals("Directory", ignoreCase = true) ||
                                it.name.contains('/')
                        }
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(state.nearbyPeers, key = { it.deviceId }) { peer ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SoftButton(
                                        label = "Send to ${peer.displayName}",
                                        leadingIcon = LucideIcons.Send,
                                        variant = SoftButtonVariant.Primary,
                                        enabled = enabledStagedCount > 0,
                                        onClick = { onSendToPeer(peer) },
                                    )
                                    if (hasFolderStaged) {
                                        SoftButton(
                                            label = "Sync Delta",
                                            variant = SoftButtonVariant.OnPastelInk,
                                            enabled = enabledStagedCount > 0,
                                            onClick = { bridge.syncStagedFolderDeltaToPeer(peer.deviceId, peer.displayName) },
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "No nearby devices yet — scan QR, enter a code, or publish over Web Share:",
                            style = SoftType.meta.copy(fontSize = 13.sp),
                            color = soft.ink2,
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftButton(
                            label = "Scan QR",
                            leadingIcon = LucideIcons.QrCode,
                            variant = SoftButtonVariant.OnPastelWhite,
                            onClick = onOpenQrScanner,
                        )
                        SoftButton(
                            label = "Enter Code",
                            variant = SoftButtonVariant.OnPastelWhite,
                            onClick = onOpenManualPeer,
                        )
                        SoftButton(
                            label = if (state.isScanning) "Scanning..." else "Rescan",
                            variant = SoftButtonVariant.OnPastelWhite,
                            onClick = { if (!state.isScanning) bridge.scanNetwork() },
                        )
                        SoftButton(
                            label = "Web Link",
                            leadingIcon = LucideIcons.Globe,
                            variant = SoftButtonVariant.OnPastelInk,
                            onClick = {
                                if (!state.browserShareRunning) {
                                    bridge.setBrowserShareStatus(true)
                                }
                                onOpenWebShare()
                            },
                        )
                    }
                }
            }
        }

        // ============ QUEUE ITEMS (Shown in Queue tab, plus compact "Up next" preview in Active tab) ============
        if (selectedSegment == 1 || (selectedSegment == 0 && state.stagedItems.isNotEmpty())) {
            item(key = "queueHeader") {
                SoftSectionHeader(
                    title = if (selectedSegment == 0) "Up next" else "Staged queue (${state.stagedItems.size})",
                    trailing = if (state.stagedItems.isNotEmpty()) {
                        {
                            SoftPill(
                                text = "Clear Queue",
                                tone = SoftPillTone.Bad,
                                onClick = { bridge.clearStagedQueue() },
                            )
                        }
                    } else null,
                )
            }

            if (state.stagedItems.isEmpty()) {
                item(key = "emptyQueue") {
                    SoftEmptyState(
                        icon = LucideIcons.FolderPlus,
                        title = "Transfer queue is empty",
                        subtitle = "Stage files or folders to send to nearby devices or over Web Share.",
                        iconBg = soft.mint,
                        iconTint = soft.ok,
                        action = {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SoftButton(label = "+ Files", variant = SoftButtonVariant.Primary, onClick = onAddFiles)
                                SoftButton(label = "+ Folder", variant = SoftButtonVariant.Ink, onClick = onAddFolder)
                            }
                        },
                    )
                }
            } else {
                itemsIndexed(state.stagedItems, key = { _, item -> "staged-${item.fileId}" }) { idx, item ->
                    SoftAnimatedItem {
                        SoftTimelineStep(
                            done = false,
                            showConnectorBelow = idx < state.stagedItems.lastIndex,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 60.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(s.card, RoundedCornerShape(22.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(
                                    checked = !item.isPaused,
                                    onCheckedChange = { bridge.togglePauseSingleFile(item.fileId) },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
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
                                        style = SoftType.itemTitle,
                                        color = s.ink,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = buildString {
                                            append("${item.kind} · ${NexSendAndroidBridge.formatShortSize(item.sizeBytes)}")
                                            if (item.isPaused) append(" · Excluded")
                                        },
                                        style = SoftType.meta,
                                        color = s.ink2,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                SoftCircleButton(
                                    icon = LucideIcons.Close,
                                    contentDescription = "Remove ${item.name} from queue",
                                    onClick = { bridge.removeOrTrashQueueItem(item) },
                                    size = 34.dp,
                                    backgroundColor = s.canvas,
                                    iconSize = 15.dp,
                                )
                            }
                        }
                    }
                }
            }
        }

        // ============ HISTORY (Shown in History tab, plus compact "Done today" timeline in Active tab) ============
        if (selectedSegment == 2 || (selectedSegment == 0 && state.historyItems.isNotEmpty())) {
            val shownHistory = if (selectedSegment == 0) state.historyItems.take(3) else state.historyItems
            item(key = "historyHeader") {
                SoftSectionHeader(
                    title = if (selectedSegment == 0) "Done recently" else "Transfer history (${state.historyItems.size})",
                    trailing = if (selectedSegment == 2 && state.historyItems.isNotEmpty()) {
                        {
                            SoftPill(
                                text = "Clear History",
                                tone = SoftPillTone.Bad,
                                onClick = { confirmClearHistory = true },
                            )
                        }
                    } else if (selectedSegment == 0 && state.historyItems.size > 3) {
                        {
                            SoftPill(
                                text = "See all",
                                tone = SoftPillTone.Ghost,
                                onClick = { selectedSegment = 2 },
                            )
                        }
                    } else null,
                )
            }

            if (shownHistory.isEmpty()) {
                item(key = "emptyHistory") {
                    SoftEmptyState(
                        icon = LucideIcons.Clock,
                        title = if (state.privacyNoHistoryMode) "Privacy mode is on" else "No transfer history yet",
                        subtitle = if (state.privacyNoHistoryMode) {
                            "Completed and interrupted transfers are not recorded while Privacy Mode is active."
                        } else {
                            "Completed and interrupted transfers will appear here automatically."
                        },
                        iconBg = soft.butter,
                        iconTint = soft.butterInk,
                    )
                }
            } else {
                itemsIndexed(shownHistory, key = { _, h -> "hist-${h.transferId}" }) { idx, h ->
                    SoftAnimatedItem {
                        val canOpenLocal = h.savedPaths.any { it.isNotBlank() }
                        val isFailedOrCancelled = !h.status.equals("Completed", ignoreCase = true)
                        val canRetryHistory = isFailedOrCancelled && h.transferId in state.retryableTransferIds
                        val isIncomingApk = h.direction.equals("Receiving", ignoreCase = true) &&
                            ApkBundleInstaller.isApkOrBundleName(h.fileName)

                        SoftTimelineStep(
                            done = !isFailedOrCancelled,
                            showConnectorBelow = idx < shownHistory.lastIndex,
                        ) {
                            SoftFileRow(
                                title = h.fileName,
                                meta = "${h.direction} · ${h.peerName} · ${NexSendAndroidBridge.formatShortSize(h.totalBytes)} · ${h.formattedTime}",
                                onClick = if (canOpenLocal) ({ onOpenHistoryItem(h) }) else null,
                                leading = { SoftFileIconBox(categoryOrName = h.fileName) },
                                trailing = {
                                    when {
                                        canRetryHistory -> SoftPill(
                                            text = "Retry",
                                            tone = SoftPillTone.SoftOrange,
                                            onClick = { bridge.retryOutgoingTransfer(h.transferId) },
                                        )
                                        canOpenLocal -> SoftPill(
                                            text = if (isIncomingApk) "Install" else "Open",
                                            tone = SoftPillTone.Canvas,
                                            onClick = { onOpenHistoryItem(h) },
                                        )
                                        else -> SoftPill(
                                            text = if (isFailedOrCancelled) h.status else "Done",
                                            tone = if (isFailedOrCancelled) SoftPillTone.Bad else SoftPillTone.Ok,
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClearHistory) {
        SoftSheetContainer(
            onDismiss = { confirmClearHistory = false },
            title = "Clear transfer history?",
            subtitle = "Downloaded files remain untouched on your device.",
        ) {
            Text(
                text = "This removes all past transfer entries from NexSend's activity log.",
                style = SoftType.body,
                color = s.ink2,
            )
            SoftButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                spacing = 10.dp,
            ) {
                SoftButton(
                    label = "Cancel",
                    variant = SoftButtonVariant.Soft,
                    onClick = { confirmClearHistory = false },
                )
                SoftButton(
                    label = "Clear Log",
                    variant = SoftButtonVariant.Danger,
                    onClick = {
                        confirmClearHistory = false
                        bridge.clearTransferHistory()
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SoftTransferItemProgressRow(
    transferId: String,
    item: TransferItemProgressUiModel,
    isSessionTerminal: Boolean,
    bridge: NexSendAndroidBridge,
) {
    val s = soft
    val pctInt = (item.percentComplete * 100f).toInt().coerceIn(0, 100)
    val barColor = when (item.statusLabel) {
        "Completed" -> s.ok
        "Failed", "Cancelled" -> s.bad
        else -> s.accent
    }
    val statusColor = when (item.statusLabel) {
        "Completed" -> s.ok
        "Failed", "Cancelled" -> s.bad
        "Transferring", "Verifying" -> s.accentText
        else -> s.ink2
    }

    val canPause = !isSessionTerminal &&
        (item.statusLabel == "Transferring" || item.statusLabel == "Waiting" || item.statusLabel == "Paused")
    val isItemPaused = item.statusLabel == "Paused"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(s.canvas, RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = if (canPause) 8.dp else 14.dp, top = 10.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The name has the row to itself, so a long path is read in full rather than cut short
        // by the status and the pause control.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = item.relativePath,
                style = SoftType.body.copy(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium),
                color = s.ink,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (canPause) {
                SoftCircleButton(
                    icon = if (isItemPaused) LucideIcons.Play else LucideIcons.Pause,
                    contentDescription = if (isItemPaused) "Resume ${item.relativePath}" else "Pause ${item.relativePath}",
                    onClick = { bridge.controlTransferFile(transferId, item.fileId, !isItemPaused) },
                    size = 40.dp,
                    backgroundColor = s.card,
                    iconTint = s.accentText,
                    iconSize = 17.dp,
                )
            }
        }
        SoftProgressBar(
            progress = item.percentComplete,
            color = barColor,
            trackColor = s.line,
            height = 6.dp,
            modifier = Modifier.padding(end = if (canPause) 6.dp else 0.dp),
        )
        // Amount on the left, state on the right; the state drops to its own line
        // when both do not fit, so neither is broken mid-figure.
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = if (canPause) 6.dp else 0.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "${NexSendAndroidBridge.formatShortSize(item.bytesTransferred)} / ${NexSendAndroidBridge.formatShortSize(item.totalBytes)}",
                style = SoftType.label,
                color = s.ink2,
                modifier = Modifier.padding(end = 8.dp),
            )
            Text(
                text = "${item.statusLabel} · $pctInt%".uppercase(),
                style = SoftType.label,
                color = statusColor,
            )
        }
    }
}
