package app.nexsend.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.ActiveTransferUiModel
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.StagedFileUiModel
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import org.json.JSONObject

@Composable
fun TransferScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onOpenProfile: () -> Unit,
    onAddFiles: () -> Unit,
    onSendToPeer: (PeerUiModel) -> Unit,
    onOpenHistoryItem: (HistoryUiModel) -> Unit
) {
    val primaryActive = state.activeTransfers.firstOrNull()
    val transferring = state.isTransferringNow || primaryActive != null
    val progress = when {
        primaryActive != null -> primaryActive.percentComplete.coerceIn(0f, 1f)
        state.isTransferringNow -> state.activeTransferProgress.coerceIn(0f, 1f)
        else -> 0f
    }
    val pctText = "${(progress * 100f).toInt()}%"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        HeaderAvatarBar(
            title = "Transfers",
            alias = state.alias,
            onOpenSearch = null,
            onOpenProfile = onOpenProfile
        )

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Active transfers (${state.activeTransfers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    FilledTonalButton(
                        onClick = { bridge.togglePauseAllTransfers() },
                        enabled = transferring || state.stagedItems.isNotEmpty()
                    ) {
                        Icon(
                            imageVector = if (state.isAllPaused) NexSendIcons.Play else NexSendIcons.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(if (state.isAllPaused) " Resume All" else " Pause All", maxLines = 1)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (transferring) pctText else "Idle",
                        style = MaterialTheme.typography.headlineMedium,
                        color = if (transferring) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (state.activeTransferSpeedMbPerSec > 0) {
                            "${state.activeTransferSpeedMbPerSec} MB/s"
                        } else {
                            "0 MB/s"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = state.activeTransferRemainingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (transferring) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { bridge.cancelAllActiveTransfers() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Cancel Transfer")
                        }
                    }
                }

                state.activeTransfers.forEach { session ->
                    ActiveTransferRow(
                        session = session,
                        onTogglePause = {
                            bridge.controlTransfer(session.transferId, pause = !session.isPaused)
                        },
                        onCancel = {
                            bridge.controlTransfer(session.transferId, cancelReason = "Cancelled by user")
                        }
                    )
                }
            }
        }

        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Send Queue (${state.stagedItems.size})",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Button(onClick = onAddFiles) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(" Add Files")
                    }
                }

                if (state.stagedItems.isEmpty()) {
                    Text(
                        text = "No files queued. Pick files above or stage them from Home/Files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    if (state.nearbyPeers.isNotEmpty()) {
                        Text(
                            text = "Tap a device to send queue:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            state.nearbyPeers.forEach { peer ->
                                FilledTonalButton(onClick = { onSendToPeer(peer) }) {
                                    Text("Send -> ${peer.displayName}", maxLines = 1)
                                }
                            }
                        }
                    }

                    state.stagedItems.forEach { item ->
                        StagedQueueRow(
                            item = item,
                            onLockToVault = { bridge.lockStagedFileIntoSafeVault(item, null) },
                            onRemove = { bridge.removeOrTrashQueueItem(item) }
                        )
                    }
                }
            }
        }

        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Transfer Options", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Encrypt payloads (ChaCha20-Poly1305)",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = state.encryptFilesBeforeSend,
                        onCheckedChange = { checked ->
                            val cmd = JSONObject().apply {
                                put("command", "set_encrypt_files_before_send")
                                put("enabled", checked)
                            }
                            bridge.dispatchCommand(cmd.toString())
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Speed boost (parallel chunks)",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = state.speedBoostEnabled,
                        onCheckedChange = { checked ->
                            val cmd = JSONObject().apply {
                                put("command", "set_speed_boost")
                                put("enabled", checked)
                            }
                            bridge.dispatchCommand(cmd.toString())
                        }
                    )
                }
            }
        }

        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "History (${state.historyItems.size})",
                    style = MaterialTheme.typography.titleMedium
                )
                if (state.historyItems.isEmpty()) {
                    Text(
                        text = "Completed transfers appear here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.historyItems.take(15).forEach { hist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onOpenHistoryItem(hist) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = hist.fileName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${hist.direction} • ${hist.peerName} • ${hist.formattedTime} • ${hist.status}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = NexSendAndroidBridge.formatShortSize(hist.totalBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveTransferRow(
    session: ActiveTransferUiModel,
    onTogglePause: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${session.direction} -> ${session.peerName}",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${session.statusLabel} • ${session.itemCount} file(s) • ${session.speedMbPerSec} MB/s",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "${(session.percentComplete * 100f).toInt()}%",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            LinearProgressIndicator(
                progress = { session.percentComplete.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onTogglePause) {
                    Text(if (session.isPaused) "Resume" else "Pause")
                }
                TextButton(onClick = onCancel) {
                    Text("Cancel", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun StagedQueueRow(
    item: StagedFileUiModel,
    onLockToVault: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${item.kind} • ${NexSendAndroidBridge.formatShortSize(item.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onLockToVault,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = NexSendIcons.Lock,
                    contentDescription = "Encrypt ${item.name} to Safe Vault",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Remove ${item.name} from queue",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
