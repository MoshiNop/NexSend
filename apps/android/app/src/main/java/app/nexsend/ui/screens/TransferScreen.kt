package app.nexsend.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.OceanWavesBackdrop
import app.nexsend.ui.design.TransferWaveRing
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.theme.LocalNexSendColors

@Composable
fun TransferScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onOpenProfile: () -> Unit,
    onAddFiles: () -> Unit,
    onAddFolder: () -> Unit = {},
    onSendToPeer: (PeerUiModel) -> Unit,
    onOpenHistoryItem: (HistoryUiModel) -> Unit
) {
    val ext = LocalNexSendColors.current
    val primaryActive = state.activeTransfers.firstOrNull()
    var confirmClearHistory by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "header") {
            HeaderAvatarBar(
                title = "Transfer",
                alias = state.alias,
                onOpenSearch = null,
                onOpenProfile = onOpenProfile
            )
        }

        // Showcase Radial Transfer Ring + Animated Ocean Waves Card
        item(key = "spotlight") {
            GlassPanel(
                shape = RoundedCornerShape(28.dp),
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                elevation = 10.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    OceanWavesBackdrop(
                        isDark = ext.isDark,
                        modifier = Modifier
                            .matchParentSize()
                            .align(Alignment.BottomCenter)
                    )

                    if (primaryActive != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            TransferWaveRing(
                                progress = primaryActive.percentComplete.coerceIn(0f, 1f),
                                primaryLabel = "${primaryActive.speedMbPerSec} MB/s",
                                secondaryLabel = primaryActive.direction,
                                size = 158.dp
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
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        bridge.controlTransfer(
                                            primaryActive.transferId,
                                            pause = !primaryActive.isPaused
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (primaryActive.isPaused) "Resume" else "Pause")
                                }
                                OutlinedButton(
                                    onClick = {
                                        bridge.controlTransfer(
                                            primaryActive.transferId,
                                            cancelReason = "Cancelled by user"
                                        )
                                        bridge.cancelAllActiveTransfers()
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Cancel", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            TransferWaveRing(
                                progress = if (state.stagedItems.isNotEmpty()) 1f else 0f,
                                primaryLabel = if (state.stagedItems.isNotEmpty()) "${state.stagedItems.size} Ready" else "Standby",
                                secondaryLabel = "LAN + Wi-Fi",
                                size = 128.dp
                            )
                            Text(
                                text = if (state.stagedItems.isNotEmpty()) {
                                    "${state.stagedItems.size} staged item(s) ready to send"
                                } else {
                                    "No active transfers right now"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Button(
                                onClick = onAddFiles,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            ) {
                                Text("+ Add Files to Queue", fontWeight = FontWeight.Bold)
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
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Concurrent extra transfers if > 1
        if (state.activeTransfers.size > 1) {
            itemsIndexed(state.activeTransfers.drop(1), key = { _, t -> t.transferId }) { idx, t ->
                val listSize = state.activeTransfers.size - 1
                WashCard(shape = rememberConnectedTileShape(idx, listSize), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp),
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
                                text = "${t.statusLabel} • ${t.speedMbPerSec} MB/s",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(onClick = { bridge.controlTransfer(t.transferId, pause = !t.isPaused) }) {
                            Text(if (t.isPaused) "Resume" else "Pause")
                        }
                    }
                }
            }
        }

        // Batch transfer actions when active
        if (state.activeTransfers.isNotEmpty()) {
            item(key = "batchActions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = { bridge.togglePauseAllTransfers() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (state.isAllPaused) "Resume All" else "Pause All")
                    }
                    OutlinedButton(
                        onClick = { bridge.cancelAllActiveTransfers() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel All", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        // Quick Send Targets
        if (state.nearbyPeers.isNotEmpty() && state.stagedItems.isNotEmpty()) {
            item(key = "quickSendPeers") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Send Queued (${state.stagedItems.size}) To Peer",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.nearbyPeers, key = { it.deviceId }) { peer ->
                            Button(
                                onClick = { onSendToPeer(peer) },
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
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
                        }
                    }
                }
            }
        }

        // Staged Queue Header
        item(key = "queueHeader") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Staged Queue (${state.stagedItems.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onAddFolder) {
                        Text("+ Folder")
                    }
                    FilledTonalButton(onClick = onAddFiles) {
                        Text("+ Add Files")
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Checkbox(
                            checked = !item.isPaused,
                            onCheckedChange = { bridge.togglePauseSingleFile(item.fileId) },
                            modifier = Modifier.semantics {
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
                                    if (item.isPaused) append(" • Excluded")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { bridge.removeOrTrashQueueItem(item) }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove queued item"
                            )
                        }
                    }
                }
            }
        }

        // Transfer History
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
                    TextButton(onClick = { confirmClearHistory = true }) {
                        Text("Clear History", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        if (state.historyItems.isEmpty()) {
            item(key = "emptyHistory") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Completed transfers appear here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            itemsIndexed(state.historyItems, key = { _, h -> h.transferId }) { idx, h ->
                val canOpenLocal = h.savedPaths.any { it.isNotBlank() }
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
                            .padding(horizontal = 14.dp, vertical = 11.dp),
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
                                text = "${h.peerName} • ${NexSendAndroidBridge.formatShortSize(h.totalBytes)} • ${h.formattedTime}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        if (canOpenLocal) {
                            FilledTonalButton(
                                onClick = { onOpenHistoryItem(h) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text("Open", style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            Text(
                                text = h.status,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Clear Log")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
