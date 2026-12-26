package app.nexsend.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.theme.soft

/** What can be done with a past transfer. */
enum class HistoryAction { Retry, Open, ShowInFolder, Share, Remove }

/** The actions that make sense for one transfer, in the order of the menu. */
fun historyActionsFor(item: HistoryUiModel, retryableIds: Set<String>): List<HistoryAction> = buildList {
    val completed = item.status.equals("Completed", ignoreCase = true)
    val hasFile = item.savedPaths.any { it.isNotBlank() }
    if (!completed && item.transferId in retryableIds) add(HistoryAction.Retry)
    if (hasFile) {
        add(HistoryAction.Open)
        // Files that were sent are private copies, which no file manager can show.
        if (item.direction.equals("Receiving", ignoreCase = true)) add(HistoryAction.ShowInFolder)
        add(HistoryAction.Share)
    }
    add(HistoryAction.Remove)
}

/** The three-dot button of a past transfer. */
@Composable
fun HistoryMenuButton(
    item: HistoryUiModel,
    retryableIds: Set<String>,
    onAction: (HistoryUiModel, HistoryAction) -> Unit,
) {
    val s = soft
    var expanded by remember(item.transferId) { mutableStateOf(false) }
    Box {
        SoftCircleButton(
            icon = LucideIcons.EllipsisVertical,
            contentDescription = "Options for ${item.fileName}",
            onClick = { expanded = true },
            size = 40.dp,
            backgroundColor = s.canvas,
            iconSize = 18.dp,
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            historyActionsFor(item, retryableIds).forEach { action ->
                val isApk = item.direction.equals("Receiving", ignoreCase = true) &&
                    ApkBundleInstaller.isApkOrBundleName(item.fileName)
                val (label, icon) = when (action) {
                    HistoryAction.Retry -> "Retry" to LucideIcons.RotateCw
                    HistoryAction.Open -> if (isApk) "Install" to LucideIcons.Download else "Open" to LucideIcons.ExternalLink
                    HistoryAction.ShowInFolder -> "Show in folder" to LucideIcons.FolderOpen
                    HistoryAction.Share -> "Share..." to LucideIcons.Share2
                    HistoryAction.Remove -> "Remove from history" to LucideIcons.Trash2
                }
                val tint = if (action == HistoryAction.Remove) s.bad else s.ink
                DropdownMenuItem(
                    text = { Text(label, color = tint) },
                    leadingIcon = { MenuIcon(icon, tint) },
                    onClick = {
                        expanded = false
                        onAction(item, action)
                    },
                )
            }
        }
    }
}

@Composable
private fun MenuIcon(icon: ImageVector, tint: androidx.compose.ui.graphics.Color) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
}
