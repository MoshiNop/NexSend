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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
    onSendToPeer: (PeerUiModel) -> Unit,
    onOpenHistoryItem: (HistoryUiModel) -> Unit
) {
    val ext = LocalNexSendColors.current
    val primaryActive = state.activeTransfers.firstOrNull()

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
                                progress = (primaryActive.percentComplete / 100f).coerceIn(0f, 1f),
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
                                    contentColor = Color.White
                                )
                            ) {
                                Text("+ Add Files to Queue", fontWeight = FontWeight.Bold)
                            }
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
                                text = "${t.direction} • ${t.peerName} (${t.percentComplete.toInt()}%)",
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
                                    contentColor = Color.White
                                )
                            ) {
                                Text("→ ${peer.displayName}", fontWeight = FontWeight.Bold)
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
                FilledTonalButton(onClick = onAddFiles) {
                    Text("+ Add Files")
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${item.kind} • ${NexSendAndroidBridge.formatShortSize(item.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { bridge.togglePauseSingleFile(item.fileId) }) {
                            Icon(
                                imageVector = if (item.isPaused) NexSendIcons.Play else NexSendIcons.Pause,
                                contentDescription = if (item.isPaused) "Resume item" else "Pause item",
                                tint = MaterialTheme.colorScheme.primary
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
            Text(
                text = "Transfer History (${state.historyItems.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold
            )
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
                WashCard(
                    shape = rememberConnectedTileShape(idx, state.historyItems.size),
                    modifier = Modifier
                        .fillMaxWidth()
                        .nexSendPressable(onClick = { onOpenHistoryItem(h) })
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
                        FilledTonalButton(
                            onClick = { onOpenHistoryItem(h) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("Open", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}
