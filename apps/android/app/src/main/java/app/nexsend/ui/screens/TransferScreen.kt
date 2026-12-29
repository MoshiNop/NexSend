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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.ActiveTransferUiModel
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.TransferItemProgressUiModel
import app.nexsend.bridge.isEverythingPaused
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.art.PaperObject
import app.nexsend.ui.art.rememberSceneryListState
import app.nexsend.ui.components.FilePicture
import app.nexsend.ui.components.HistoryAction
import app.nexsend.ui.components.HistoryMenuButton
import app.nexsend.ui.components.FloatingPageBar
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.PageBar
import app.nexsend.ui.components.SendBar
import app.nexsend.ui.components.SendToSheet
import app.nexsend.ui.components.clearOf
import app.nexsend.ui.components.devicesToSendTo
import app.nexsend.ui.components.countOf
import app.nexsend.ui.components.trustLabel
import app.nexsend.ui.soft.SoftAnimatedItem
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftFileRow
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftProgressBar
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftScreenTitle
import app.nexsend.ui.soft.SoftSectionHeader
import app.nexsend.ui.soft.SoftSegmentedControl
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftTimelineStep
import app.nexsend.ui.soft.SoftTransferHeroCard
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

/** What the list shows down to the card with the devices. */
private val SendCardAndAbove = setOf<Any>("title", "header", "stagingNotice", "stagedSendHub")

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
    onHistoryAction: (HistoryUiModel, HistoryAction) -> Unit = { _, _ -> },
) {
    val s = soft
    val orderedTransfers = remember(state.activeTransfers) {
        state.activeTransfers.sortedBy { it.isTerminal }
    }
    val activeNonTerminal = remember(orderedTransfers) {
        orderedTransfers.filter { !it.isTerminal }
    }
    val primaryActive = orderedTransfers.firstOrNull()
    val reachablePeers = remember(state.nearbyPeers) { devicesToSendTo(state.nearbyPeers) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    // 0 = in progress, 1 = ready to send, 2 = history
    var selectedSegment by rememberSaveable {
        mutableIntStateOf(if (state.activeTransfers.isEmpty() && state.stagedItems.isNotEmpty()) 1 else 0)
    }
    // New files open the page that sends them; a transfer that starts opens the page that shows it.
    var seenStaged by rememberSaveable { mutableIntStateOf(state.stagedItems.size) }
    LaunchedEffect(state.stagedItems.size) {
        if (state.stagedItems.size > seenStaged) selectedSegment = 1
        seenStaged = state.stagedItems.size
    }
    var seenActive by rememberSaveable { mutableIntStateOf(state.activeTransfers.size) }
    LaunchedEffect(state.activeTransfers.size) {
        if (state.activeTransfers.size > seenActive) selectedSegment = 0
        seenActive = state.activeTransfers.size
    }

    val enabledStagedCount = remember(state.stagedItems) {
        state.stagedItems.count { !it.isPaused }
    }

    // Once the card with the devices has left the screen, a bar at the bottom takes over.
    val listState = rememberSceneryListState()
    val sendBar = remember { PageBar(replacesDock = false) }
    val devicesOutOfSight by remember(listState) {
        derivedStateOf {
            val shown = listState.layoutInfo.visibleItemsInfo
            shown.isNotEmpty() && shown.none { it.key in SendCardAndAbove }
        }
    }
    val showSendBar = selectedSegment == 1 && state.stagedItems.isNotEmpty() && devicesOutOfSight
    var choosingDevices by remember { mutableStateOf(false) }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding.clearOf(sendBar.takeIf { selectedSegment == 1 && state.stagedItems.isNotEmpty() }),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "title") {
            SoftRiseIn(index = 0) {
                SoftScreenTitle(title = "Transfers")
            }
        }

        // 1. Segmented Switcher
        item(key = "header") {
            SoftRiseIn(index = 0) {
                SoftSegmentedControl(
                    options = listOf(
                        "In progress",
                        if (state.stagedItems.isNotEmpty()) "To send (${state.stagedItems.size})" else "To send",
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
                            text = "Adding ${countOf(state.stagingFileCount.coerceAtLeast(1), "file")}...",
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
                                subtitle = "${countOf(primaryActive.itemCount, "file")} · " +
                                    (primaryActive.codeToCompare?.let { "Check that both devices show the same code" }
                                        ?: primaryActive.statusLabel),
                                percent = pctInt,
                                speedText = if (primaryActive.isPaused) "Paused" else formattedSpeed,
                                etaText = etaText,
                                codeToCompare = primaryActive.codeToCompare,
                                isPaused = primaryActive.isPaused,
                                isTerminal = primaryActive.isTerminal,
                                peerName = primaryActive.peerName,
                                peerPlatform = state.nearbyPeers.firstOrNull { it.displayName == primaryActive.peerName }?.platform
                                    ?: state.trustedDevices.firstOrNull { it.displayName == primaryActive.peerName }?.platform,
                                doneText = if (primaryActive.isTerminal && primaryActive.statusLabel.equals("Completed", ignoreCase = true)) {
                                    val verb = if (primaryActive.direction.equals("Receiving", ignoreCase = true)) "received" else "sent"
                                    if (primaryActive.itemCount == 1) "File $verb" else "All ${countOf(primaryActive.itemCount, "file")} $verb"
                                } else null,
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
                                SoftSettingGroup {
                                    TransferFileRows(primaryActive, bridge)
                                }
                            }

                            SoftButtonRow(
                                modifier = Modifier.fillMaxWidth(),
                                spacing = 10.dp,
                            ) {
                                SoftButton(
                                    label = "Add files",
                                    variant = SoftButtonVariant.Soft,
                                    onClick = onAddFiles,
                                )
                                SoftButton(
                                    label = "Add folder",
                                    variant = SoftButtonVariant.Soft,
                                    onClick = onAddFolder,
                                )
                            }
                        }
                    } else {
                        SoftEmptyState(
                            picture = PaperObject.Progress,
                            title = "Nothing in progress",
                            subtitle = if (state.stagedItems.isNotEmpty()) {
                                "${countOf(state.stagedItems.size, "file")} waiting for you to choose a device."
                            } else {
                                "Choose files or a folder, then the device that should get them."
                            },
                            action = {
                            Column {
                            if (state.stagedItems.isNotEmpty()) {
                                SoftButton(
                                    label = "Choose a device",
                                    leadingIcon = LucideIcons.Send,
                                    variant = SoftButtonVariant.Primary,
                                    onClick = { selectedSegment = 1 },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(10.dp))
                            }
                            SoftButtonRow(
                                modifier = Modifier.fillMaxWidth(),
                                spacing = 10.dp,
                            ) {
                                SoftButton(
                                    label = "Add files",
                                    variant = if (state.stagedItems.isEmpty()) SoftButtonVariant.Primary else SoftButtonVariant.Soft,
                                    onClick = onAddFiles,
                                    modifier = Modifier
                                        .testTag("transfer_add_files_btn"),
                                )
                                SoftButton(
                                    label = "Add folder",
                                    variant = SoftButtonVariant.Soft,
                                    onClick = onAddFolder,
                                    modifier = Modifier
                                        .testTag("transfer_add_folder_btn"),
                                )
                            }
                            }
                            },
                        )
                    }
                }
            }

            // The one in focus stays on top; the others that run follow it, then the finished ones.
            val (finished, running) = orderedTransfers.drop(1).partition { it.isTerminal }
            if (running.isNotEmpty()) {
                item(key = "otherTransfersHeader") { SoftSectionHeader(title = "More transfers") }
                item(key = "otherTransfers") { TransferGroup(running, state, bridge) }
            }

            // Batch Controls for multiple transfers
            if (activeNonTerminal.size > 1) {
                item(key = "batchTransferActions") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SoftButton(
                            label = if (state.isEverythingPaused) "Resume all" else "Pause all",
                            variant = SoftButtonVariant.Ink,
                            onClick = { bridge.togglePauseAllTransfers() },
                            modifier = Modifier.weight(1f),
                        )
                        SoftButton(
                            label = "Cancel all",
                            variant = SoftButtonVariant.Danger,
                            onClick = { bridge.cancelAllActiveTransfers() },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            if (finished.isNotEmpty()) {
                val finishedCount = orderedTransfers.count { it.isTerminal }
                item(key = "clearFinished") {
                    SoftSectionHeader(
                        title = "$finishedCount finished",
                        trailing = {
                            SoftPill(
                                text = "Clear finished",
                                tone = SoftPillTone.Ghost,
                                onClick = { bridge.dismissFinishedTransfers() },
                            )
                        },
                    )
                }
                item(key = "finishedTransfers") { TransferGroup(finished, state, bridge) }
            }
        }

        // ============ STAGED SEND HUB (To send) ============
        if (selectedSegment == 1 && state.stagedItems.isNotEmpty()) {
            item(key = "stagedSendHub") {
                SoftCard(
                    backgroundColor = soft.lavender,
                    shape = RoundedCornerShape(28.dp),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Text(
                        text = if (enabledStagedCount == state.stagedItems.size) {
                            "Send ${countOf(state.stagedItems.size, "file")} to"
                        } else {
                            "Send $enabledStagedCount of ${countOf(state.stagedItems.size, "file")} to"
                        },
                        style = SoftType.sectionTitle,
                        color = soft.ink,
                    )
                    Spacer(Modifier.height(10.dp))

                    if (reachablePeers.isNotEmpty()) {
                        val hasFolderStaged = state.stagedItems.any {
                            it.kind.equals("FolderItem", ignoreCase = true) ||
                                it.kind.equals("Directory", ignoreCase = true) ||
                                it.name.contains('/')
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            reachablePeers.forEach { peer ->
                                val canSend = enabledStagedCount > 0
                                SoftFileRow(
                                    title = peer.displayName,
                                    meta = "${peer.platform} · ${trustLabel(peer.trustLevel)}",
                                    onClick = if (canSend) ({ onSendToPeer(peer) }) else null,
                                    leading = {
                                        DevicePicture(peer.platform, peer.displayName, size = 46.dp, form = peer.formFactor)
                                    },
                                    trailing = if (canSend) {
                                        { SoftPill(text = "Send", tone = SoftPillTone.Ink, onClick = { onSendToPeer(peer) }) }
                                    } else null,
                                    actions = if (hasFolderStaged && canSend) {
                                        {
                                            SoftPill(
                                                text = "Sync folder, changes only",
                                                tone = SoftPillTone.Ghost,
                                                onClick = { bridge.syncStagedFolderDeltaToPeer(peer.deviceId, peer.displayName) },
                                            )
                                        }
                                    } else null,
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "No devices found yet. Pair one, or share the files as a web link.",
                            style = SoftType.meta.copy(fontSize = 13.sp),
                            color = soft.ink2,
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (reachablePeers.size > 1) {
                            SoftButton(
                                label = "Several or all",
                                leadingIcon = LucideIcons.TabletSmartphone,
                                variant = SoftButtonVariant.OnPastelWhite,
                                enabled = enabledStagedCount > 0,
                                onClick = { choosingDevices = true },
                                modifier = Modifier.testTag("send_several_btn"),
                            )
                        }
                        SoftButton(
                            label = "Scan QR",
                            leadingIcon = LucideIcons.QrCode,
                            variant = SoftButtonVariant.OnPastelWhite,
                            onClick = onOpenQrScanner,
                        )
                        SoftButton(
                            label = "Enter a code",
                            variant = SoftButtonVariant.OnPastelWhite,
                            onClick = onOpenManualPeer,
                        )
                        SoftButton(
                            label = if (state.isScanning) "Searching" else "Search again",
                            variant = SoftButtonVariant.OnPastelWhite,
                            onClick = { if (!state.isScanning) bridge.scanNetwork() },
                        )
                        SoftButton(
                            label = "Web link",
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

        // ============ FILES TO SEND ============
        if (selectedSegment == 1) {
            item(key = "queueHeader") {
                SoftSectionHeader(
                    title = "Files",
                    trailing = if (state.stagedItems.isNotEmpty()) {
                        {
                            SoftPill(
                                text = "Clear all",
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
                        picture = PaperObject.ToSend,
                        title = "Nothing to send yet",
                        subtitle = "Choose files or a folder. They wait here until you pick a device.",
                        action = {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SoftButton(label = "Add files", variant = SoftButtonVariant.Primary, onClick = onAddFiles)
                                SoftButton(label = "Add folder", variant = SoftButtonVariant.Ink, onClick = onAddFolder)
                            }
                        },
                    )
                }
            } else {
                items(state.stagedItems, key = { item -> "staged-${item.fileId}" }) { item ->
                    SoftAnimatedItem {
                        Box {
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
                                FilePicture(
                                    name = item.name,
                                    saved = item.localPath,
                                    category = item.kind,
                                    modifier = Modifier.alpha(if (item.isPaused) 0.45f else 1f),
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
                                            if (item.isPaused) append(" · Not included")
                                        },
                                        style = SoftType.meta,
                                        color = s.ink2,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                SoftCircleButton(
                                    icon = LucideIcons.Close,
                                    contentDescription = "Remove ${item.name}",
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
                    title = if (selectedSegment == 0) "Done recently" else "History",
                    trailing = if (selectedSegment == 2 && state.historyItems.isNotEmpty()) {
                        {
                            SoftPill(
                                text = "Clear history",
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
                        picture = if (state.privacyNoHistoryMode) PaperObject.Vault else PaperObject.History,
                        title = if (state.privacyNoHistoryMode) "Private mode is on" else "No transfers yet",
                        subtitle = if (state.privacyNoHistoryMode) {
                            "Transfers are not recorded while it is on. Change it in Settings."
                        } else {
                            "Everything you send and receive is listed here."
                        },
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
                                leading = { FilePicture(h.fileName, saved = h.savedPaths.firstOrNull { it.isNotBlank() }, category = h.kind) },
                                trailing = when {
                                    canRetryHistory -> {
                                        {
                                            SoftPill(
                                                text = "Retry",
                                                tone = SoftPillTone.SoftOrange,
                                                onClick = { bridge.retryOutgoingTransfer(h.transferId) },
                                            )
                                        }
                                    }
                                    isIncomingApk && canOpenLocal -> {
                                        {
                                            SoftPill(
                                                text = "Install",
                                                tone = SoftPillTone.Canvas,
                                                onClick = { onOpenHistoryItem(h) },
                                            )
                                        }
                                    }
                                    isFailedOrCancelled -> {
                                        { SoftPill(text = h.status, tone = SoftPillTone.Bad) }
                                    }
                                    else -> null
                                },
                                end = { HistoryMenuButton(h, state.retryableTransferIds, onHistoryAction) },
                            )
                        }
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        FloatingPageBar(visible = showSendBar, bar = sendBar) {
            SendBar(
                included = enabledStagedCount,
                total = state.stagedItems.size,
                totalBytes = state.stagedItems.filter { !it.isPaused }.sumOf { it.sizeBytes.coerceAtLeast(0L) },
                onSend = { choosingDevices = true },
            )
        }
    }

    if (choosingDevices) {
        SendToSheet(
            nearby = state.nearbyPeers,
            fileCount = enabledStagedCount,
            totalBytes = state.stagedItems.filter { !it.isPaused }.sumOf { it.sizeBytes.coerceAtLeast(0L) },
            onSend = { devices ->
                choosingDevices = false
                bridge.sendStagedToPeers(devices)
                selectedSegment = 0
            },
            onWebLink = {
                choosingDevices = false
                if (!state.browserShareRunning) bridge.setBrowserShareStatus(true)
                onOpenWebShare()
            },
            onPairWithQr = {
                choosingDevices = false
                onOpenQrScanner()
            },
            onDismiss = { choosingDevices = false },
        )
    }

    if (confirmClearHistory) {
        SoftSheetContainer(
            onDismiss = { confirmClearHistory = false },
            title = "Clear transfer history?",
            subtitle = "Your files stay where they are.",
        ) {
            Text(
                text = "Only the list of past transfers is removed.",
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
                    label = "Clear history",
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

/** Transfers in one framed list. */
@Composable
private fun TransferGroup(transfers: List<ActiveTransferUiModel>, state: AndroidUiState, bridge: NexSendAndroidBridge) {
    SoftSettingGroup {
        transfers.forEachIndexed { index, t ->
            key(t.transferId) {
                if (index > 0) SoftSettingDivider()
                TransferListRow(
                    transfer = t,
                    canRetry = t.isTerminal &&
                        !t.statusLabel.equals("Completed", ignoreCase = true) &&
                        t.transferId in state.retryableTransferIds,
                    bridge = bridge,
                )
            }
        }
    }
}

@Composable
private fun TransferFileRows(transfer: ActiveTransferUiModel, bridge: NexSendAndroidBridge) {
    transfer.items.forEachIndexed { index, item ->
        if (index > 0) SoftSettingDivider()
        SoftTransferItemProgressRow(
            transferId = transfer.transferId,
            item = item,
            isSessionTerminal = transfer.isTerminal,
            bridge = bridge,
        )
    }
}

/** One transfer in the list: its file, the device, how far it is, and a cross that takes it away. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransferListRow(
    transfer: ActiveTransferUiModel,
    canRetry: Boolean,
    bridge: NexSendAndroidBridge,
) {
    val s = soft
    val first = transfer.items.firstOrNull()
    val name = first?.relativePath?.substringAfterLast('/') ?: countOf(transfer.itemCount, "file")
    val others = if (first == null) 0 else transfer.itemCount - 1
    val title = if (others > 0) "$name and ${countOf(others, "other file")}" else name
    val isQueued = !transfer.isTerminal &&
        (transfer.statusLabel.contains("Waiting", ignoreCase = true) ||
            transfer.statusLabel.contains("Queued", ignoreCase = true))
    val isReceiving = transfer.direction.equals("Receiving", ignoreCase = true)
    val percent = "${(transfer.percentComplete * 100f).toInt().coerceIn(0, 100)}%"
    val progress = when {
        transfer.codeToCompare != null -> "Code ${transfer.codeToCompare}"
        transfer.isTerminal || isQueued -> transfer.statusLabel
        transfer.isPaused -> "Paused · $percent"
        else -> "$percent · ${NexSendAndroidBridge.formatTransferSpeed(transfer.speedBytesPerSec)}"
    }
    var showsFiles by rememberSaveable(transfer.transferId) { mutableStateOf(false) }

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FilePicture(
                name = first?.relativePath ?: title,
                saved = remember(first?.fileId, first?.statusLabel) { first?.let { bridge.outgoingPath(it.fileId) } },
                size = 42.dp,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = SoftType.itemTitle,
                    color = s.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${if (isReceiving) "From" else "To"} ${transfer.peerName} · $progress",
                    style = SoftType.meta,
                    color = s.ink2,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (!transfer.isTerminal) {
                    SoftProgressBar(
                        progress = transfer.percentComplete,
                        color = s.accent,
                        trackColor = s.line,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            if (!transfer.isTerminal) {
                SoftCircleButton(
                    icon = if (transfer.isPaused) LucideIcons.Play else LucideIcons.Pause,
                    contentDescription = if (transfer.isPaused) "Resume $title" else "Pause $title",
                    onClick = { bridge.controlTransfer(transfer.transferId, pause = !transfer.isPaused) },
                    size = 40.dp,
                    backgroundColor = s.canvas,
                    iconTint = s.accentText,
                    iconSize = 17.dp,
                )
            }
            SoftCircleButton(
                icon = LucideIcons.Close,
                contentDescription = if (transfer.isTerminal) "Dismiss $title" else "Cancel $title",
                onClick = {
                    if (transfer.isTerminal) {
                        bridge.dismissTransfer(transfer.transferId)
                    } else {
                        bridge.cancelSingleTransfer(transfer.transferId)
                    }
                },
                size = 40.dp,
                backgroundColor = s.canvas,
                iconSize = 16.dp,
            )
        }
        if (isQueued || canRetry || transfer.items.size > 1) {
            FlowRow(
                // Under the text, but free to use the width below the buttons.
                modifier = Modifier.padding(start = 68.dp, end = 10.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isQueued) {
                    SoftPill(
                        text = "Send this first",
                        tone = SoftPillTone.SoftOrange,
                        onClick = { bridge.prioritizeQueuedTransfer(transfer.transferId) },
                    )
                }
                if (canRetry) {
                    SoftPill(
                        text = "Retry",
                        tone = SoftPillTone.SoftOrange,
                        onClick = { bridge.retryOutgoingTransfer(transfer.transferId) },
                    )
                }
                if (transfer.items.size > 1) {
                    SoftPill(
                        text = if (showsFiles) "Hide files" else "Show files",
                        tone = SoftPillTone.Ghost,
                        onClick = { showsFiles = !showsFiles },
                    )
                }
            }
        }
        if (showsFiles) {
            SoftSettingDivider()
            TransferFileRows(transfer, bridge)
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
            .padding(start = 14.dp, end = if (canPause) 10.dp else 14.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The name has the row to itself, so a long path is read in full rather than cut short
        // by the status and the pause control.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilePicture(
                name = item.relativePath,
                saved = remember(item.fileId, item.statusLabel) { bridge.outgoingPath(item.fileId) },
                size = 42.dp,
            )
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
                    backgroundColor = s.canvas,
                    iconTint = s.accentText,
                    iconSize = 17.dp,
                )
            }
        }
        // A full bar on every finished file only makes the list longer.
        if (item.statusLabel != "Completed") SoftProgressBar(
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
