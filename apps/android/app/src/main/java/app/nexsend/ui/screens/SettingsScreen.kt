package app.nexsend.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.design.BentoActionTile
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.theme.LocalNexSendColors
import org.json.JSONObject

@Composable
fun SettingsScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onOpenProfile: () -> Unit,
    onOpenPhoneClone: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onPickCustomDownloadFolder: () -> Unit,
    reduceMotion: Boolean = false,
    onToggleReduceMotion: ((Boolean) -> Unit)? = null
) {
    val ext = LocalNexSendColors.current
    val context = LocalContext.current
    val hwAdapter = remember(context) { RealAndroidHardwareAdapter(context.applicationContext) }
    var ignoringBattery by remember { mutableStateOf(hwAdapter.isIgnoringBatteryOptimizations()) }

    val themes = listOf("System", "Light", "Dark", "Amoled")

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "header") {
            HeaderAvatarBar(
                title = "Settings",
                alias = state.alias,
                onOpenSearch = null,
                onOpenProfile = onOpenProfile
            )
        }

        // 1. Utilities Toolbox
        item(key = "toolbox") {
            val isDark = ext.isDark
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Toolbox", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.PhoneClone,
                        title = "Phone Clone",
                        subtitle = "Migrate backup",
                        toneTop = if (isDark) Color(0xFF192B52) else Color(0xFFE6F0FF),
                        toneBottom = if (isDark) Color(0xFF121F3C) else Color(0xFFD5E6FF),
                        accentColor = ext.tilePhotosFg,
                        onClick = onOpenPhoneClone,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.WifiDirect,
                        title = "LAN & Ports",
                        subtitle = "${state.discoveryPort} / ${state.transferPort}",
                        toneTop = if (isDark) Color(0xFF13333A) else Color(0xFFE0F7F4),
                        toneBottom = if (isDark) Color(0xFF0E262B) else Color(0xFFCCF0EC),
                        accentColor = ext.tileAudioFg,
                        onClick = onOpenLanConfig,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 2. Destination Save Folder (Scoped Storage / OpenDocumentTree)
        item(key = "saveDest") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Save Destination", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
        }

        // 3. Appearance, Language & Fluid Motion
        item(key = "appearance") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Appearance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
                                        put("command", "set_theme_preference")
                                        put("theme", mode)
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Theme set to $mode")
                                },
                                label = { Text(mode) }
                            )
                        }
                    }

                    if (onToggleReduceMotion != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Reduce Motion", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Minimize transitions and ambient glass animations",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = reduceMotion,
                                onCheckedChange = onToggleReduceMotion
                            )
                        }
                    }

                    Text(
                        "Language (${if (state.isRtl) "RTL" else "LTR"})",
                        style = MaterialTheme.typography.labelLarge
                    )
                    val locales = listOf(
                        "en" to "English",
                        "es" to "Español",
                        "fr" to "Français",
                        "de" to "Deutsch",
                        "ar" to "العربية"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        locales.forEach { (code, label) ->
                            val selected = state.localeCode.equals(code, ignoreCase = true)
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val cmd = JSONObject().apply {
                                        put("command", "set_locale")
                                        put("locale_code", code)
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Language set to $label")
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }
        }

        // 4. Visibility & Quick Save
        item(key = "visibility") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Visibility & Receive Rules", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "Everyone" to "Everyone",
                            "ContactsOnly" to "Contacts",
                            "Hidden" to "Hidden"
                        ).forEach { (visValue, visLabel) ->
                            FilterChip(
                                selected = state.visibilityMode.equals(visValue, ignoreCase = true),
                                onClick = {
                                    val cmd = JSONObject().apply {
                                        put("command", "set_visibility_mode")
                                        put("mode", visValue)
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Visibility set to $visLabel")
                                },
                                label = { Text(visLabel) }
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
                        listOf(
                            "Off" to "Off",
                            "Favorites" to "Favorites",
                            "On" to "All"
                        ).forEach { (modeValue, modeLabel) ->
                            FilterChip(
                                selected = state.quickSaveMode.equals(modeValue, ignoreCase = true),
                                onClick = {
                                    val cmd = JSONObject().apply {
                                        put("command", "set_quick_save_mode")
                                        put("mode", modeValue)
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Quick Save set to $modeLabel")
                                },
                                label = { Text(modeLabel) }
                            )
                        }
                    }
                }
            }
        }

        // 5. Security, Network & Battery Optimization
        item(key = "securityNetwork") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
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
                            fontWeight = FontWeight.Bold,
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

                    SettingsSwitchRow(
                        label = "Speed Boost (adaptive buffers)",
                        checked = state.speedBoostEnabled,
                        onCheckedChange = { enabled ->
                            val cmd = JSONObject().apply {
                                put("command", "set_transfer_options")
                                put("speed_boost_enabled", enabled)
                                put("auto_close_when_done", state.autoCloseWhenDone)
                            }
                            bridge.dispatchCommand(cmd.toString(), if (enabled) "Speed Boost enabled" else "Speed Boost disabled")
                        }
                    )

                    SettingsSwitchRow(
                        label = "Auto-finish completed transfers",
                        checked = state.autoCloseWhenDone,
                        onCheckedChange = { enabled ->
                            val cmd = JSONObject().apply {
                                put("command", "set_transfer_options")
                                put("speed_boost_enabled", state.speedBoostEnabled)
                                put("auto_close_when_done", enabled)
                            }
                            bridge.dispatchCommand(cmd.toString(), "Updated auto-finish setting")
                        }
                    )

                    SettingsSwitchRow(
                        label = "Encrypt files before send",
                        checked = state.encryptFilesBeforeSend,
                        onCheckedChange = { enabled ->
                            val cmd = JSONObject().apply {
                                put("command", "set_security_options")
                                put("encrypt_files_before_send", enabled)
                                put("secure_share_aes256", state.secureShareAes256)
                            }
                            bridge.dispatchCommand(cmd.toString(), if (enabled) "Transfer encryption enabled" else "Transfer encryption disabled")
                        }
                    )

                    SettingsSwitchRow(
                        label = "Ignore VPN & virtual adapters",
                        checked = state.ignoreVpn,
                        onCheckedChange = { ignore ->
                            val cmd = JSONObject().apply {
                                put("command", "update_network_config")
                                put("discovery_port", state.discoveryPort)
                                put("transfer_port", state.transferPort)
                                put("browser_share_port", state.browserSharePort)
                                put("multicast_address", state.multicastAddress)
                                put("encryption_enabled", state.encryptionEnabled)
                                put("ignore_vpn", ignore)
                            }
                            bridge.dispatchCommand(cmd.toString(), "Updated network adapter filter")
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Background battery reliability",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (ignoringBattery) "Unrestricted background transfers active"
                                else "Battery saver may pause large screen-off transfers",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Wake & Wi-Fi lock: ${if (state.powerLocksActive) "Held for active transfer" else "Standby (auto during transfer)"} • ${state.activeNetworkSummary}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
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

        // 6. Trusted & Blocked Peers
        item(key = "trustedPeers") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Trusted & Blocked Peers (${state.trustedDevices.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (state.trustedDevices.isEmpty()) {
                        Text(
                            text = "No saved peer trust records yet. Pair or block a device to manage trust here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        state.trustedDevices.forEachIndexed { idx, rec ->
                            WashCard(
                                shape = rememberConnectedTileShape(idx, state.trustedDevices.size),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${rec.displayName} (${rec.trustLevel})",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${rec.platform} • ${rec.deviceId.take(12)}…",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (rec.trustLevel == "Blocked") {
                                        FilledTonalButton(
                                            onClick = { bridge.setPeerTrust(rec.deviceId, "Unknown") }
                                        ) {
                                            Text("Unblock")
                                        }
                                    } else {
                                        val isTrusted = rec.trustLevel == "Trusted"
                                        OutlinedButton(
                                            onClick = {
                                                bridge.setPeerTrust(
                                                    rec.deviceId,
                                                    if (isTrusted) "Unknown" else "Trusted"
                                                )
                                            }
                                        ) {
                                            Text(if (isTrusted) "Untrust" else "Trust")
                                        }
                                        TextButton(
                                            onClick = { bridge.setPeerTrust(rec.deviceId, "Blocked") }
                                        ) {
                                            Text("Block")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 7. About NexSend
        item(key = "about") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    NexSendBrandMark(size = 46.dp)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "NexSend",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "Version 0.1.0 • Encrypted LAN & Web Share",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
