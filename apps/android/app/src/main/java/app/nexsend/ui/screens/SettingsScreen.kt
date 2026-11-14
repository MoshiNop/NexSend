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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.theme.LocalNexSendColors
import org.json.JSONObject

@Composable
fun SettingsScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onOpenProfile: () -> Unit,
    onOpenZipTool: () -> Unit,
    onOpenPhoneClone: () -> Unit,
    onOpenStorageAnalyzer: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onPickCustomDownloadFolder: () -> Unit
) {
    val ext = LocalNexSendColors.current
    val context = LocalContext.current
    val hwAdapter = remember(context) { RealAndroidHardwareAdapter(context.applicationContext) }
    var ignoringBattery by remember { mutableStateOf(hwAdapter.isIgnoringBatteryOptimizations()) }

    val themes = listOf("System", "Light", "Dark", "Amoled")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        HeaderAvatarBar(
            title = "Settings",
            alias = state.alias,
            onOpenSearch = null,
            onOpenProfile = onOpenProfile
        )

        // 1. Utilities Toolbox
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Toolbox", style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ToolboxTile(
                    icon = NexSendIcons.Archive,
                    title = "Zip & Unzip",
                    subtitle = "${state.stagedItems.size} queued",
                    bg = ext.tileArchivesBg,
                    fg = ext.tileArchivesFg,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenZipTool
                )
                ToolboxTile(
                    icon = NexSendIcons.PhoneClone,
                    title = "Phone Clone",
                    subtitle = "Migrate backup",
                    bg = ext.tilePhotosBg,
                    fg = ext.tilePhotosFg,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenPhoneClone
                )
                ToolboxTile(
                    icon = NexSendIcons.StorageChart,
                    title = "Storage Clean",
                    subtitle = NexSendAndroidBridge.formatShortSize(state.junkCacheBytes),
                    bg = ext.tileAudioBg,
                    fg = ext.tileAudioFg,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenStorageAnalyzer
                )
            }
        }

        // 2. Destination Save Folder (Scoped Storage / OpenDocumentTree)
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Save Destination", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = state.downloadDir,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onPickCustomDownloadFolder,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Choose Custom Folder")
                    }
                    if (state.customDownloadTreeUriString != null) {
                        OutlinedButton(onClick = { bridge.resetDefaultDownloadFolder() }) {
                            Text("Reset")
                        }
                    }
                }
            }
        }

        // 3. Appearance & Theme Mode
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Appearance", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    themes.forEach { mode ->
                        val selected = state.themeMode.equals(mode, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val cmd = JSONObject().apply {
                                    put("command", "set_theme")
                                    put("theme", mode)
                                }
                                bridge.dispatchCommand(cmd.toString(), "Theme set to $mode")
                            },
                            label = { Text(mode) }
                        )
                    }
                }
            }
        }

        // 4. Visibility & Quick Save
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Visibility & Receive Rules", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Everyone", "Friends", "Hidden").forEach { vis ->
                        FilterChip(
                            selected = state.visibilityMode == vis,
                            onClick = {
                                val cmd = JSONObject().apply {
                                    put("command", "set_visibility_mode")
                                    put("mode", vis)
                                }
                                bridge.dispatchCommand(cmd.toString(), "Visibility set to $vis")
                            },
                            label = { Text(vis) }
                        )
                    }
                }

                Text("Quick Save", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Off", "Favorites", "All").forEach { mode ->
                        FilterChip(
                            selected = state.quickSaveMode.equals(mode, ignoreCase = true),
                            onClick = {
                                val cmd = JSONObject().apply {
                                    put("command", "set_quick_save")
                                    put("mode", mode)
                                }
                                bridge.dispatchCommand(cmd.toString(), "Quick Save set to $mode")
                            },
                            label = { Text(mode) }
                        )
                    }
                }
            }
        }

        // 5. Security, Network & Battery Optimization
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
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Network & Device Alias",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onOpenLanConfig) {
                        Text("Configure")
                    }
                }

                Text(
                    text = "UDP ${state.discoveryPort} • TCP ${state.transferPort} • Web ${state.browserSharePort} • ${state.multicastAddress}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Ignore VPN & virtual adapters",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = state.ignoreVpn,
                        onCheckedChange = { ignore ->
                            val cmd = JSONObject().apply {
                                put("command", "update_network_config")
                                put("discovery_port", state.discoveryPort)
                                put("transfer_port", state.transferPort)
                                put("browser_share_port", state.browserSharePort)
                                put("multicast_address", state.multicastAddress)
                                put("encryption_enabled", state.encryptionEnabled)
                                put("ignore_virtual_vpn_interfaces", ignore)
                            }
                            bridge.dispatchCommand(cmd.toString(), "Updated network adapter filter")
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Background battery reliability",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = if (ignoringBattery) "Unrestricted background transfers active"
                            else "Battery saver may pause large screen-off transfers",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!ignoringBattery) {
                        OutlinedButton(onClick = {
                            runCatching { context.startActivity(hwAdapter.buildBatteryOptimizationSettingsIntent()) }
                            ignoringBattery = hwAdapter.isIgnoringBatteryOptimizations()
                        }) {
                            Text("Settings")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolboxTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    bg: Color,
    fg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .defaultMinSize(minHeight = 96.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = bg
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = fg,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = fg.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
