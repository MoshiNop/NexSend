package app.nexsend.ui.screens

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import org.json.JSONObject

@Composable
fun ConnectScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onOpenProfile: () -> Unit,
    onOpenQrSheet: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onOpenGroupSheet: () -> Unit,
    onSendToPeer: (PeerUiModel) -> Unit
) {
    var pinInput by remember { mutableStateOf(state.largeFileLinkPassword) }
    var pinError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(state.largeFileLinkPassword) {
        if (state.largeFileLinkPassword.isNotBlank() && pinInput != state.largeFileLinkPassword) {
            pinInput = state.largeFileLinkPassword
        }
    }

    val expiryOptions = listOf(
        "All moments" to "Never",
        "1 hour" to "1 hour",
        "24 hours" to "24 hours",
        "one-time" to "One-Time"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        HeaderAvatarBar(
            title = "Connect",
            alias = state.alias,
            onOpenSearch = null,
            onOpenProfile = onOpenProfile
        )

        // 1. Browser Web Share Portal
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
                    Icon(
                        imageVector = NexSendIcons.WebLink,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Web Share Portal",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = state.browserShareUrl,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (state.browserLinkExpired) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        }
                    ) {
                        Text(
                            text = if (state.browserLinkExpired) "Expired" else "Code: ${state.browserShareCode}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.browserLinkExpired) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { bridge.copyTextToClipboard("NexSend Web Portal", state.browserShareUrl) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Copy Link", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = onOpenQrSheet,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("QR & Scan", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { bridge.openUrlInBrowser(state.browserShareUrl) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Open", maxLines = 1)
                    }
                }

                Text(
                    text = "Link Expiration",
                    style = MaterialTheme.typography.labelLarge
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    expiryOptions.forEach { (value, label) ->
                        val selected = state.largeFileLinkExpiry.equals(value, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val cmd = JSONObject().apply {
                                    put("command", "set_large_file_link_options")
                                    put("expiry", value)
                                    put("password_enabled", state.largeFileLinkPasswordEnabled)
                                    put("password", pinInput.trim())
                                }
                                bridge.dispatchCommand(cmd.toString(), "Web link expiry set to $label")
                            },
                            label = { Text(label) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Require upload approval when unlocked",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = state.browserShareRequireApproval,
                        onCheckedChange = { allow ->
                            val cmd = JSONObject().apply {
                                put("command", "set_browser_share_require_approval")
                                put("require_approval", allow)
                            }
                            bridge.dispatchCommand(
                                cmd.toString(),
                                if (allow) "Browser upload approval enabled" else "Browser upload approval disabled"
                            )
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Protect downloads & uploads with PIN",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = state.largeFileLinkPasswordEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && pinInput.trim().length < 4) {
                                pinError = "Enter at least 4 characters before enabling PIN"
                            } else {
                                pinError = null
                                val cmd = JSONObject().apply {
                                    put("command", "set_large_file_link_options")
                                    put("expiry", state.largeFileLinkExpiry)
                                    put("password_enabled", enabled)
                                    put("password", if (enabled) pinInput.trim() else "")
                                }
                                bridge.dispatchCommand(
                                    cmd.toString(),
                                    if (enabled) "Web Share PIN enabled" else "Web Share PIN disabled"
                                )
                            }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = {
                            pinInput = it
                            pinError = null
                        },
                        label = { Text("Portal PIN (min 4 chars)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            val trimmed = pinInput.trim()
                            if (trimmed.length < 4) {
                                pinError = "PIN must be at least 4 characters"
                            } else {
                                pinError = null
                                val cmd = JSONObject().apply {
                                    put("command", "set_large_file_link_options")
                                    put("expiry", state.largeFileLinkExpiry)
                                    put("password_enabled", true)
                                    put("password", trimmed)
                                }
                                bridge.dispatchCommand(cmd.toString(), "Updated Web Share PIN")
                            }
                        }
                    ) {
                        Text("Apply")
                    }
                }
                pinError?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // 2. Guided Local Hotspot
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = NexSendIcons.WifiDirect,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text("Guided Direct Hotspot", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (state.hotspotActive) {
                                    "SSID: ${state.hotspotSsid} • Pass: ${state.hotspotPass}"
                                } else {
                                    "Direct phone-hosted Wi-Fi AP without router"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            val cmd = if (state.hotspotActive) {
                                """{"command":"stop_guided_hotspot"}"""
                            } else {
                                """{"command":"start_guided_hotspot"}"""
                            }
                            bridge.dispatchCommand(
                                cmd,
                                if (state.hotspotActive) "Stopped hotspot" else "Starting Local-Only Hotspot..."
                            )
                        }
                    ) {
                        Text(if (state.hotspotActive) "Stop" else "Start")
                    }
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Text(
                        text = "Android 8–12 requires Location permission enabled for Local-Only Hotspot.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 3. Group Share Room
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = NexSendIcons.Group,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Column {
                            Text("Group Share Room", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = state.activeRoomCode?.let { "Active Room #$it (${state.roomMemberCount} member(s))" }
                                    ?: "Host or join a multi-device session",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    FilledTonalButton(onClick = onOpenGroupSheet) {
                        Text(if (state.activeRoomCode != null) "Manage" else "Create / Join")
                    }
                }
                state.activeRoomCode?.let { roomCode ->
                    OutlinedButton(
                        onClick = { bridge.copyTextToClipboard("NexSend Room Code", roomCode) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Copy Room Code ($roomCode)")
                    }
                }
            }
        }

        // 4. Nearby / Manual LAN Endpoints
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Discovered Endpoints (${state.nearbyPeers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onOpenLanConfig) {
                        Text("+ Add IP")
                    }
                }
                if (state.nearbyPeers.isEmpty()) {
                    Text(
                        text = "No peers discovered yet. Add an IP manually or scan LAN.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.nearbyPeers.forEach { peer ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSendToPeer(peer) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = peer.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${peer.ipPort} • ${peer.transportLabel}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = if (state.stagedItems.isEmpty()) "Select" else "Send",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. System Share Sheet Bridge
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { bridge.shareViaSystemOrCloud("Share Staged Files / Link") }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = NexSendIcons.Share,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Android System Share Sheet",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "Send staged files or Web Portal link via installed apps (Drive, Mail, Chat)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
