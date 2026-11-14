package app.nexsend.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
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
    var pinInput by remember {
        mutableStateOf(
            state.largeFileLinkPassword.ifBlank { state.browserShareCode.replace("-", "") }
        )
    }

    LaunchedEffect(state.largeFileLinkPassword, state.browserShareCode) {
        if (state.largeFileLinkPassword.isNotBlank()) {
            pinInput = state.largeFileLinkPassword
        }
    }

    val expiryChoices = listOf(
        "unlimited" to "Unlimited",
        "one-time" to "One-Time",
        "1h" to "1 Hour",
        "24h" to "24 Hours",
        "7d" to "7 Days"
    )
    val currentExpiry = when (state.largeFileLinkExpiry.lowercase()) {
        "never", "all moments" -> "unlimited"
        "onetime", "one-time" -> "one-time"
        else -> state.largeFileLinkExpiry
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "header") {
            HeaderAvatarBar(
                title = "Connect",
                alias = state.alias,
                onOpenSearch = null,
                onOpenProfile = onOpenProfile
            )
        }

        // 1. Showcase Dark-Framed Browser Share QR Portal
        item(key = "qrPortal") {
            GlassPanel(
                shape = RoundedCornerShape(26.dp),
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                elevation = 8.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Share via Browser",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = state.browserShareUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalButton(onClick = onOpenQrSheet) {
                            Text("Scan QR")
                        }
                    }

                    // Dark Showcase QR Backdrop Frame
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xFF0B1224))
                            .border(1.5.dp, Color(0xFF38BDF8).copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                            .padding(14.dp)
                    ) {
                        RealQrCodeView(
                            payload = state.browserShareUrl,
                            modifier = Modifier.size(164.dp)
                        )
                    }

                    SegmentedCodeStrip(code = state.browserShareCode)

                    if (state.browserLinkExpired) {
                        Text(
                            text = "Browser link expired or one-time download consumed. Update expiry below to refresh.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { bridge.copyTextToClipboard("NexSend Web Portal", state.browserShareUrl) },
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Copy URL", fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = { bridge.openUrlInBrowser(state.browserShareUrl) },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Open Link")
                        }
                    }
                }
            }
        }

        // 2. Link Expiry, Host Upload Approval & PIN Security
        item(key = "linkSecurity") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Web Access & Link Security",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        expiryChoices.forEach { (value, label) ->
                            FilterChip(
                                selected = currentExpiry.equals(value, ignoreCase = true),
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
                            text = "Require host approval for uploads",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = state.browserShareRequireApproval,
                            onCheckedChange = { require ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_browser_share_require_approval")
                                    put("require_approval", require)
                                }
                                bridge.dispatchCommand(
                                    cmd.toString(),
                                    if (require) "Browser upload approval enabled" else "Browser uploads auto-accepted"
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
                            text = "Protect Web Share with PIN",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = state.largeFileLinkPasswordEnabled,
                            onCheckedChange = { enabled ->
                                val effectivePin = pinInput.trim().ifBlank { state.browserShareCode.replace("-", "") }
                                pinInput = effectivePin
                                val cmd = JSONObject().apply {
                                    put("command", "set_large_file_link_options")
                                    put("expiry", currentExpiry)
                                    put("password_enabled", enabled)
                                    put("password", effectivePin)
                                }
                                bridge.dispatchCommand(
                                    cmd.toString(),
                                    if (enabled) "Browser Share PIN enabled" else "Browser Share PIN disabled"
                                )
                            }
                        )
                    }

                    if (state.largeFileLinkPasswordEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = pinInput,
                                onValueChange = { pinInput = it },
                                label = { Text("Web Share PIN (4+ chars)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    if (pinInput.trim().length < 4) {
                                        bridge.showToast("PIN must be at least 4 characters")
                                    } else {
                                        val cmd = JSONObject().apply {
                                            put("command", "set_large_file_link_options")
                                            put("expiry", currentExpiry)
                                            put("password_enabled", true)
                                            put("password", pinInput.trim())
                                        }
                                        bridge.dispatchCommand(cmd.toString(), "Updated Web Share PIN")
                                    }
                                },
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("Apply")
                            }
                        }
                    }
                }
            }
        }

        // 3. Guided Direct Hotspot
        item(key = "hotspot") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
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
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = NexSendIcons.WifiDirect,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text("Guided Direct Hotspot", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
        }

        // 4. Group Share Room
        item(key = "groupRoom") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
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
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = NexSendIcons.Group,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary
                            )
                            Column {
                                Text("Group Share Room", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
        }

        // 5. Discovered Endpoints
        item(key = "endpoints") {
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
                            text = "Discovered Endpoints (${state.nearbyPeers.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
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
                        state.nearbyPeers.forEachIndexed { idx, peer ->
                            WashCard(
                                shape = rememberConnectedTileShape(idx, state.nearbyPeers.size),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .nexSendPressable(onClick = { onSendToPeer(peer) })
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
                                            fontWeight = FontWeight.Bold,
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
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 6. System Share Sheet Bridge
        item(key = "shareBridge") {
            WashCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .nexSendPressable(onClick = { bridge.shareViaSystemOrCloud("Share Staged Files / Link") })
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = NexSendIcons.Share,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("System Share Sheet", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "Export staged files or web link via Android Sharesheet",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
