package app.nexsend.ui.screens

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.TransferItemProgressUiModel
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.OceanWavesBackdrop
import app.nexsend.ui.design.TransferWaveRing
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.theme.LocalNexSendColors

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
    onOpenHistoryItem: (HistoryUiModel) -> Unit
) {
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Spotlight Transfer Card
        item(key = "spotlight") {
            val isActivelyMoving = primaryActive != null && !primaryActive.isTerminal && !primaryActive.isPaused
            GlassPanel(
                shape = RoundedCornerShape(26.dp),
                containerColor = if (ext.isAmoled) scheme.surfaceContainer else scheme.surfaceContainerHigh,
                elevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    OceanWavesBackdrop(
                        isDark = ext.isDark,
                        active = isActivelyMoving,
                        modifier = Modifier
                            .matchParentSize()
                            .align(Alignment.BottomCenter)
                    )

                    if (primaryActive != null) {
                        val formattedSpeed = NexSendAndroidBridge.formatTransferSpeed(primaryActive.speedBytesPerSec)
                        val canRetryPrimary = primaryActive.isTerminal &&
                            !primaryActive.statusLabel.equals("Completed", ignoreCase = true) &&
                            primaryActive.transferId in state.retryableTransferIds

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            TransferWaveRing(
                                progress = primaryActive.percentComplete.coerceIn(0f, 1f),
                                primaryLabel = if (primaryActive.isPaused) "Paused" else formattedSpeed,
                                secondaryLabel = primaryActive.direction,
                                size = 152.dp
                            )

                            Text(
                                text = "${primaryActive.peerName} • ${primaryActive.itemCount} item(s)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            val etaText = primaryActive.etaSeconds?.let { s ->
                                if (s >= 60) "${s / 60}m ${s % 60}s left" else "${s}s left"
                            } ?: primaryActive.statusLabel

                            Text(
                                text = "${primaryActive.statusLabel} • $etaText",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (primaryActive.isTerminal) {
                                    if (canRetryPrimary) {
                                        Button(
                                            onClick = { bridge.retryOutgoingTransfer(primaryActive.transferId) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 48.dp)
                                        ) {
                                            Text("Retry", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    FilledTonalButton(
                                        onClick = { bridge.dismissTransfer(primaryActive.transferId) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text("Dismiss", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = {
                                            bridge.controlTransfer(
                                                primaryActive.transferId,
                                                pause = !primaryActive.isPaused
                                            )
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (primaryActive.isPaused) NexSendIcons.Play else NexSendIcons.Pause,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = if (primaryActive.isPaused) "Resume" else "Pause",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    // CRITICAL: Cancel ONLY primaryActive.transferId!
                                    OutlinedButton(
                                        onClick = { bridge.cancelSingleTransfer(primaryActive.transferId) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text(
                                            text = "Cancel",
                                            color = scheme.error,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            if (primaryActive.items.isNotEmpty()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Files in Transfer (${primaryActive.items.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                    primaryActive.items.forEach { fileItem ->
                                        TransferItemProgressRow(
                                            transferId = primaryActive.transferId,
                                            item = fileItem,
                                            isSessionTerminal = primaryActive.isTerminal,
                                            bridge = bridge
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        val hasStaged = state.stagedItems.isNotEmpty()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Never show misleading "100%" before sending
                            TransferWaveRing(
                                progress = 0f,
                                headlineOverride = if (hasStaged) "Ready" else "Idle",
                                primaryLabel = if (hasStaged) "${state.stagedItems.size} queued" else "Standby",
                                secondaryLabel = "Encrypted LAN",
                                size = 132.dp
                            )
                            Text(
                                text = if (hasStaged) {
                                    "$enabledStagedCount item(s) ready — choose a recipient or Web Link below"
                                } else {
                                    "No active transfers right now"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = onAddFiles,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("+ Add Files", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = onAddFolder,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("+ Folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Cohesive Target Selection Card When Items Are Staged ( — Never Stranded!)
        if (state.stagedItems.isNotEmpty()) {
            item(key = "targetSelectionHub") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Send Queued Items ($enabledStagedCount)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.semantics { heading() }
                        )

                        if (state.nearbyPeers.isNotEmpty()) {
                            val hasFolderStaged = state.stagedItems.any {
                                it.kind.equals("FolderItem", ignoreCase = true) ||
                                    it.kind.equals("Directory", ignoreCase = true) ||
                                    it.name.contains('/')
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(state.nearbyPeers, key = { it.deviceId }) { peer ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Button(
                                            onClick = { onSendToPeer(peer) },
                                            enabled = enabledStagedCount > 0,
                                            shape = RoundedCornerShape(999.dp),
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = scheme.primary,
                                                contentColor = scheme.onPrimary
                                            )
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = "Send to ${peer.displayName}",
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (hasFolderStaged) {
                                            FilledTonalButton(
                                                onClick = {
                                                    bridge.syncStagedFolderDeltaToPeer(
                                                        peer.deviceId,
                                                        peer.displayName
                                                    )
                                                },
                                                enabled = enabledStagedCount > 0,
                                                shape = RoundedCornerShape(999.dp),
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                            ) {
                                                Text(
                                                    text = "Sync Delta",
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = "No nearby devices detected yet — scan a peer's QR, enter a pairing code, or share via Web Link:",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant
                            )
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onOpenQrScanner,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(NexSendIcons.QrScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Scan QR", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = onOpenManualPeer,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Enter Code", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = { bridge.scanNetwork() },
                                enabled = !state.isScanning,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(if (state.isScanning) "Scanning…" else "Rescan", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = {
                                    if (!state.browserShareRunning) {
                                        bridge.setBrowserShareStatus(true)
                                    }
                                    onOpenWebShare()
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(NexSendIcons.WebLink, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Web Link", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        if (state.isStagingFiles) {
            item(key = "stagingNotice") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Staging ${state.stagingFileCount} item(s)...",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Preparing local encrypted transfer queue and Web Share bundle.",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 3. Secondary Concurrent & Recent Transfers
        if (orderedTransfers.size > 1) {
            itemsIndexed(orderedTransfers.drop(1), key = { _, t -> t.transferId }) { idx, t ->
                val listSize = orderedTransfers.size - 1
                val secondarySpeed = NexSendAndroidBridge.formatTransferSpeed(t.speedBytesPerSec)
                val canRetry = t.isTerminal &&
                    !t.statusLabel.equals("Completed", ignoreCase = true) &&
                    t.transferId in state.retryableTransferIds
                val isQueuedWaiting = !t.isTerminal &&
                    (t.statusLabel.equals("Waiting", ignoreCase = true) ||
                        t.statusLabel.equals("Queued", ignoreCase = true))

                WashCard(shape = rememberConnectedTileShape(idx, listSize), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${t.direction} • ${t.peerName} (${(t.percentComplete * 100f).toInt().coerceIn(0, 100)}%)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${t.statusLabel} • $secondarySpeed • ${t.itemCount} item(s)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (t.isTerminal) {
                                if (canRetry) {
                                    Button(
                                        onClick = { bridge.retryOutgoingTransfer(t.transferId) },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text("Retry", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                TextButton(
                                    onClick = { bridge.dismissTransfer(t.transferId) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("Dismiss", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            } else {
                                if (isQueuedWaiting) {
                                    OutlinedButton(
                                        onClick = { bridge.prioritizeQueuedTransfer(t.transferId) },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Icon(NexSendIcons.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Send Next", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                FilledTonalButton(
                                    onClick = { bridge.controlTransfer(t.transferId, pause = !t.isPaused) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (t.isPaused) NexSendIcons.Play else NexSendIcons.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (t.isPaused) "Resume" else "Pause", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = { bridge.cancelSingleTransfer(t.transferId) },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("Cancel", color = scheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }

                        if (t.items.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                t.items.forEach { fileItem ->
                                    TransferItemProgressRow(
                                        transferId = t.transferId,
                                        item = fileItem,
                                        isSessionTerminal = t.isTerminal,
                                        bridge = bridge
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Batch Transfer Actions ONLY when >1 concurrent non-terminal transfers exist
        val hasMultipleRunning = activeNonTerminal.size > 1
        val hasFinishedTransfers = orderedTransfers.any { it.isTerminal }
        if (hasMultipleRunning || hasFinishedTransfers) {
            item(key = "batchActions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (hasMultipleRunning) {
                        FilledTonalButton(
                            onClick = { bridge.togglePauseAllTransfers() },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(if (state.isAllPaused) "Resume All" else "Pause All", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { bridge.cancelAllActiveTransfers() },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Cancel All (${activeNonTerminal.size})", color = scheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (hasFinishedTransfers) {
                        OutlinedButton(
                            onClick = { bridge.dismissFinishedTransfers() },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Clear Finished", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        // 5. Staged Queue Header with Clear Queue
        item(key = "queueHeader") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Staged Queue (${state.stagedItems.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (state.stagedItems.isNotEmpty()) {
                        TextButton(
                            onClick = { bridge.clearStagedQueue() },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Clear Queue", color = scheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = onAddFiles,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("+ Add Files", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onAddFolder,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("+ Folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (state.stagedItems.isEmpty()) {
            item(key = "emptyQueue") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Tap + Add Files or pick categories in Files tab to build a transfer queue.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            itemsIndexed(state.stagedItems, key = { _, item -> item.fileId }) { idx, item ->
                WashCard(
                    shape = rememberConnectedTileShape(idx, state.stagedItems.size),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                                }
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .alpha(if (item.isPaused) 0.55f else 1f)
                        ) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append("${item.kind} • ${NexSendAndroidBridge.formatShortSize(item.sizeBytes)}")
                                    if (item.isPaused) append(" • Excluded from next send")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { bridge.removeOrTrashQueueItem(item) },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove ${item.name} from queue"
                            )
                        }
                    }
                }
            }
        }

        // 6. Transfer History with True Outgoing Retry & Live Content URI Open
        item(key = "historyHeader") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Transfer History (${state.historyItems.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.semantics { heading() }
                )
                if (state.historyItems.isNotEmpty()) {
                    TextButton(
                        onClick = { confirmClearHistory = true },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Clear History", color = scheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (state.historyItems.isEmpty()) {
            item(key = "emptyHistory") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (state.privacyNoHistoryMode) {
                            "Privacy Mode is active — transfer history is not recorded."
                        } else {
                            "Completed and interrupted transfers appear here automatically."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            itemsIndexed(state.historyItems, key = { _, h -> h.transferId }) { idx, h ->
                val canOpenLocal = h.savedPaths.any { it.isNotBlank() }
                val isFailedOrCancelled = !h.status.equals("Completed", ignoreCase = true)
                val canRetryHistory = isFailedOrCancelled && h.transferId in state.retryableTransferIds

                WashCard(
                    shape = rememberConnectedTileShape(idx, state.historyItems.size),
                    modifier = if (canOpenLocal) {
                        Modifier
                            .fillMaxWidth()
                            .nexSendPressable(onClick = { onOpenHistoryItem(h) })
                    } else {
                        Modifier.fillMaxWidth()
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${h.direction} • ${h.fileName}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${h.peerName} • ${NexSendAndroidBridge.formatShortSize(h.totalBytes)} • ${h.status} • ${h.formattedTime}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isFailedOrCancelled) scheme.error else scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (canRetryHistory) {
                            Button(
                                onClick = { bridge.retryOutgoingTransfer(h.transferId) },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Retry", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        } else if (canOpenLocal) {
                            val isIncomingApk = h.direction.equals("Receiving", ignoreCase = true) &&
                                ApkBundleInstaller.isApkOrBundleName(h.fileName)
                            FilledTonalButton(
                                onClick = { onOpenHistoryItem(h) },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(
                                    if (isIncomingApk) "Install" else "Open",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Text(
                                text = h.status,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isFailedOrCancelled) scheme.error else scheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Clear Transfer History?", fontWeight = FontWeight.Bold) },
            text = {
                Text("This clears your transfer activity log in NexSend. Downloaded files remain untouched on your device.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearHistory = false
                        bridge.clearTransferHistory()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.error,
                        contentColor = scheme.onError
                    ),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Clear Log")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClearHistory = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun TransferItemProgressRow(
    transferId: String,
    item: TransferItemProgressUiModel,
    isSessionTerminal: Boolean,
    bridge: NexSendAndroidBridge
) {
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme
    val pctInt = (item.percentComplete * 100f).toInt().coerceIn(0, 100)
    val badgeBg = when (item.statusLabel) {
        "Completed" -> ext.successBg
        "Failed", "Cancelled" -> scheme.errorContainer
        "Transferring", "Verifying" -> scheme.primaryContainer
        else -> scheme.surfaceContainerHighest
    }
    val badgeFg = when (item.statusLabel) {
        "Completed" -> ext.successFg
        "Failed", "Cancelled" -> scheme.onErrorContainer
        "Transferring", "Verifying" -> scheme.onPrimaryContainer
        else -> scheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = scheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = item.relativePath,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = badgeBg
                ) {
                    Text(
                        text = item.statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = badgeFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                if (!isSessionTerminal &&
                    (item.statusLabel == "Transferring" || item.statusLabel == "Waiting" || item.statusLabel == "Paused")
                ) {
                    val isItemPaused = item.statusLabel == "Paused"
                    TextButton(
                        onClick = { bridge.controlTransferFile(transferId, item.fileId, !isItemPaused) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Text(
                            text = if (isItemPaused) "Resume" else "Pause",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            LinearProgressIndicator(
                progress = { item.percentComplete.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${NexSendAndroidBridge.formatShortSize(item.bytesTransferred)} / ${NexSendAndroidBridge.formatShortSize(item.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
                Text(
                    text = "$pctInt%",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = scheme.primary
                )
            }
        }
    }
}
