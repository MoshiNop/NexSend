package app.nexsend.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.TrustedDeviceUiModel
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.components.AccessibleSwitchRow
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.theme.LocalNexSendColors
import org.json.JSONObject
import java.security.SecureRandom

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onOpenQrSheet: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onOpenGroupSheet: () -> Unit,
    onManageSharedFiles: () -> Unit,
    onSendToPeer: (PeerUiModel) -> Unit
) {
    val context = LocalContext.current
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme

    var pinInput by remember { mutableStateOf(state.largeFileLinkPassword) }
    var pinVisible by rememberSaveable { mutableStateOf(false) }
    var showOfflineSaved by rememberSaveable { mutableStateOf(true) }
    var wormholeCodeInput by rememberSaveable {
        mutableStateOf(
            state.activeWormholeCode.ifBlank { NexSendAndroidBridge.generateWormholeCode() }
        )
    }
    var noteTargetPeer by remember { mutableStateOf<PeerUiModel?>(null) }
    var noteDraft by remember { mutableStateOf("") }
    var trustTargetDevice by remember { mutableStateOf<TrustedDeviceUiModel?>(null) }

    val hotspotPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            bridge.startGuidedHotspot()
        } else {
            bridge.showToast("Hotspot permission denied — enable Nearby Wi-Fi / Location permission in Settings")
        }
    }

    LaunchedEffect(state.largeFileLinkPassword, state.largeFileLinkPasswordEnabled) {
        pinInput = if (state.largeFileLinkPasswordEnabled) state.largeFileLinkPassword else ""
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

    val onlineIds = remember(state.nearbyPeers) {
        state.nearbyPeers.mapTo(HashSet()) { it.deviceId }
    }
    val onlineMyDevices = remember(state.nearbyPeers) {
        state.nearbyPeers.filter { it.trustLevel.equals("MyDevice", ignoreCase = true) }
    }
    val offlineMyDevices = remember(state.trustedDevices, onlineIds) {
        state.trustedDevices.filter {
            it.trustLevel.equals("MyDevice", ignoreCase = true) && it.deviceId !in onlineIds
        }
    }
    val sortedNearbyPeers = remember(state.nearbyPeers) {
        state.nearbyPeers.sortedWith(
            compareByDescending<PeerUiModel> { it.trustLevel.equals("MyDevice", ignoreCase = true) }
                .thenByDescending { it.isFavorite }
        )
    }
    val offlineSavedPeers = remember(state.trustedDevices, onlineIds) {
        state.trustedDevices.filter { rec ->
            val isSaved = rec.trustLevel.equals("Trusted", ignoreCase = true) ||
                rec.trustLevel.equals("Paired", ignoreCase = true) ||
                rec.trustLevel.equals("MyDevice", ignoreCase = true) ||
                rec.isFavorite
            isSaved && rec.deviceId !in onlineIds
        }.sortedByDescending { it.trustLevel.equals("MyDevice", ignoreCase = true) }
    }

    val primaryIp = state.localIps.firstOrNull() ?: "127.0.0.1"
    val pkParam = if (state.publicKeyHex.isNotBlank()) "&pk=${state.publicKeyHex}" else ""
    val fallbackPairUri =
        "nexsend://pair?ip=$primaryIp&port=${state.transferPort}&id=${state.deviceId}$pkParam&name=${Uri.encode(state.alias)}&code=${state.browserShareCode}"
    val effectivePairUri = state.localPairingUri.ifBlank { fallbackPairUri }

    val canRenderWebQr = NexSendAndroidBridge.isWebShareQrRenderable(
        browserShareRunning = state.browserShareRunning,
        browserShareUrl = state.browserShareUrl
    )
    val smartWebQrPayload = remember(state.browserShareUrl, effectivePairUri) {
        NexSendAndroidBridge.buildSmartWebShareQrPayload(state.browserShareUrl, effectivePairUri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 0. Prominent Persistent "My Devices" Section
        if (onlineMyDevices.isNotEmpty() || offlineMyDevices.isNotEmpty()) {
            item(key = "myDevicesTop") {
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "My Devices (${onlineMyDevices.size + offlineMyDevices.size})",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.semantics { heading() }
                                )
                                Text(
                                    text = "Persistent personal devices • Direct LAN or offline auto-queue",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                        }

                        onlineMyDevices.forEach { myPeer ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = scheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .nexSendPressable(onClick = { onSendToPeer(myPeer) })
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(ext.successFg)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = myPeer.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = scheme.primaryContainer
                                            ) {
                                                Text(
                                                    text = "My Device",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = scheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = "${myPeer.platform} • ${myPeer.ipPort}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant
                                        )
                                    }
                                    Button(
                                        onClick = { onSendToPeer(myPeer) },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text(
                                            if (state.stagedItems.isEmpty()) "Select" else "Send (${state.stagedItems.size})",
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        offlineMyDevices.forEach { rec ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = scheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = rec.displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = scheme.primaryContainer
                                        ) {
                                            Text(
                                                text = "My Device",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = scheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${rec.platform} • Currently offline",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.onSurfaceVariant
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilledTonalButton(
                                            onClick = { bridge.queueForOfflinePeer(rec.deviceId, rec.displayName) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .defaultMinSize(minHeight = 48.dp)
                                        ) {
                                            Text("Queue for When Online", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        OutlinedButton(
                                            onClick = { trustTargetDevice = rec },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                        ) {
                                            Text("Manage", maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 1. Smart Dual-Purpose Web Share Portal
        item(key = "qrPortal") {
            val portalAwake = state.browserShareRunning && state.browserShareHasApprovedVisitor
            val portalStatusLabel = when {
                !state.browserShareRunning -> "Stopped"
                !canRenderWebQr -> "Offline (Loopback)"
                portalAwake -> "Active • Awake"
                else -> "Live"
            }
            val portalStatusBg = when {
                !canRenderWebQr -> scheme.surfaceContainerHighest
                portalAwake -> ext.successBg
                else -> scheme.primaryContainer
            }
            val portalStatusFg = when {
                !canRenderWebQr -> scheme.onSurfaceVariant
                portalAwake -> ext.successFg
                else -> scheme.onPrimaryContainer
            }

            GlassPanel(
                shape = RoundedCornerShape(24.dp),
                containerColor = if (ext.isAmoled) scheme.surfaceContainer else scheme.surfaceContainerHigh,
                elevation = 4.dp,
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
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Web Share Link",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (canRenderWebQr) state.browserShareUrl else "Not serving on LAN",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (canRenderWebQr) scheme.primary else scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = portalStatusBg
                        ) {
                            Text(
                                text = portalStatusLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = portalStatusFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (canRenderWebQr) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(22.dp))
                                .background(Color(0xFF0B1224))
                                .border(1.5.dp, Color(0xFF38BDF8).copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                                .padding(14.dp)
                        ) {
                            RealQrCodeView(
                                payload = smartWebQrPayload,
                                modifier = Modifier.size(168.dp)
                            )
                        }
                        Text(
                            text = "Smart Dual QR: phone cameras open the Web Portal; NexSend's scanner pairs natively app-to-app.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    } else {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = scheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (!state.browserShareRunning) {
                                    "Web Share server is stopped. Start the server below to generate a live QR code."
                                } else {
                                    "No active Wi-Fi or Hotspot IPv4 detected (127.0.0.1). Connect to Wi-Fi or start Guided Hotspot below."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }

                    // Shared files summary + Manage Shared Files
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${state.stagedItems.size} file(s) shared on portal",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onManageSharedFiles,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Manage Shared Files", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    if (state.browserLinkExpired) {
                        Text(
                            text = "Browser link expired or one-time download consumed. Update expiry below to refresh.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.error
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { bridge.copyTextToClipboard("NexSend Web Portal", state.browserShareUrl) },
                            enabled = canRenderWebQr,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy URL", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(
                            onClick = { bridge.openUrlInBrowser(state.browserShareUrl) },
                            enabled = canRenderWebQr,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Open Link", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    if (canRenderWebQr && state.browserShareSlugUrl.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                bridge.copyTextToClipboard(
                                    label = "Capability Share Link",
                                    text = state.browserShareSlugUrl,
                                    isSensitive = true
                                )
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Secret /s/ Capability Link", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    OutlinedButton(
                        onClick = { bridge.setBrowserShareStatus(!state.browserShareRunning) },
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(
                            1.dp,
                            if (state.browserShareRunning) scheme.error.copy(alpha = 0.6f)
                            else scheme.primary.copy(alpha = 0.6f)
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (state.browserShareRunning) scheme.error else scheme.primary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            text = if (state.browserShareRunning) "Stop Web Server" else "Start Web Server",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 2. Link Expiry, Host Approval & Masked PIN Security
        item(key = "linkSecurity") {
            val savedPin = state.browserSharePin.ifBlank { state.largeFileLinkPassword }
            val hasUnsavedPin = state.largeFileLinkPasswordEnabled && pinInput.trim() != savedPin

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
                                label = { Text(label) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }

                    AccessibleSwitchRow(
                        label = "Require host approval on first browser open",
                        subtitle = "Keeps server running and device awake once approved until stopped",
                        checked = state.browserShareRequireVisitorApproval,
                        onCheckedChange = { require ->
                            bridge.setBrowserShareRequireVisitorApproval(require)
                        }
                    )

                    AccessibleSwitchRow(
                        label = "Require host approval for uploads",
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

                    AccessibleSwitchRow(
                        label = "Protect Web Share with PIN",
                        checked = state.largeFileLinkPasswordEnabled,
                        onCheckedChange = { enabled ->
                            val effectivePin = if (enabled) {
                                pinInput.trim().takeIf { it.length >= 4 }
                                    ?: (100000 + SecureRandom().nextInt(900000)).toString()
                            } else {
                                ""
                            }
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

                    if (state.largeFileLinkPasswordEnabled) {
                        OutlinedTextField(
                            value = pinInput,
                            onValueChange = { pinInput = it.take(32) },
                            label = { Text("Web Share PIN (4+ chars)") },
                            visualTransformation = if (pinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                TextButton(
                                    onClick = { pinVisible = !pinVisible },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(if (pinVisible) "Hide" else "Show")
                                }
                            },
                            supportingText = if (hasUnsavedPin) {
                                {
                                    Text(
                                        text = "Unsaved changes — tap Apply PIN to activate",
                                        color = ext.warningFg,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            } else null,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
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
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(if (hasUnsavedPin) "Apply PIN *" else "Apply PIN", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (savedPin.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        bridge.copyTextToClipboard("Web Share PIN", savedPin, isSensitive = true)
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy PIN", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Honest Guided Direct Hotspot with Spinner & Live WIFI: QR
        item(key = "hotspot") {
            val liveWifiQr = if (state.hotspotActive && state.hotspotSsid.isNotBlank()) {
                state.hotspotWifiQr.ifBlank {
                    RealAndroidHardwareAdapter.formatWifiQrString(state.hotspotSsid, state.hotspotPass)
                }
            } else {
                ""
            }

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
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = NexSendIcons.WifiDirect,
                                contentDescription = null,
                                tint = scheme.primary
                            )
                            Column {
                                Text(
                                    text = "Guided Direct Hotspot",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = when {
                                        state.isStartingHotspot -> "Starting Local-Only Hotspot..."
                                        state.hotspotActive && state.hotspotSsid.isNotBlank() ->
                                            "Active • Scan Wi-Fi QR or copy credentials below"
                                        else -> "Direct phone-hosted Wi-Fi AP without a router"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = {
                                if (state.hotspotActive) {
                                    bridge.stopGuidedHotspot()
                                } else {
                                    val requiredPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        Manifest.permission.NEARBY_WIFI_DEVICES
                                    } else {
                                        Manifest.permission.ACCESS_FINE_LOCATION
                                    }
                                    if (ContextCompat.checkSelfPermission(context, requiredPerm) == PackageManager.PERMISSION_GRANTED) {
                                        bridge.startGuidedHotspot()
                                    } else {
                                        hotspotPermLauncher.launch(requiredPerm)
                                    }
                                }
                            },
                            enabled = !state.isStartingHotspot,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            if (state.isStartingHotspot) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Text(if (state.hotspotActive) "Stop" else "Start", maxLines = 1)
                            }
                        }
                    }

                    if (state.hotspotActive && state.hotspotSsid.isNotBlank()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (liveWifiQr.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(Color(0xFF0B1224))
                                        .padding(12.dp)
                                ) {
                                    RealQrCodeView(
                                        payload = liveWifiQr,
                                        modifier = Modifier.size(144.dp)
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = scheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "SSID: ${state.hotspotSsid}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (state.hotspotPass.isNotBlank()) {
                                        Text(
                                            text = "Passphrase: ${state.hotspotPass}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                bridge.copyTextToClipboard("Hotspot SSID", state.hotspotSsid)
                                            },
                                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                                        ) {
                                            Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Copy SSID", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        if (state.hotspotPass.isNotBlank()) {
                                            OutlinedButton(
                                                onClick = {
                                                    bridge.copyTextToClipboard("Hotspot Key", state.hotspotPass, isSensitive = true)
                                                },
                                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                                            ) {
                                                Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Copy Key", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Text(
                            text = "Android 8–12 requires Location permission enabled for Local-Only Hotspot.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 4. Multi-Peer Group Broadcast Room
        item(key = "groupRoom") {
            val otherRoomPeersCount = state.nearbyPeers.count { p ->
                p.deviceId != state.deviceId && state.roomMembers.any { m -> m.deviceId == p.deviceId }
            }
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
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = NexSendIcons.Group,
                                contentDescription = null,
                                tint = scheme.secondary
                            )
                            Column {
                                Text(
                                    text = "Multi-Peer Room Broadcast",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = state.activeRoomCode?.let {
                                        "Room #$it • $otherRoomPeersCount other online peer(s)"
                                    } ?: "Broadcast files simultaneously to room members on Wi-Fi",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = onOpenGroupSheet,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(if (state.activeRoomCode != null) "Manage" else "Open", maxLines = 1)
                        }
                    }
                    state.activeRoomCode?.let { roomCode ->
                        OutlinedButton(
                            onClick = { bridge.copyTextToClipboard("NexSend Room Code", roomCode) },
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Room Code ($roomCode)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        // 4b. Cross-Network Wormhole / Relay
        item(key = "wormholeRelay") {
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
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Cross-Network Wormhole / Relay",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.semantics { heading() }
                            )
                            Text(
                                text = "End-to-end encrypted transfer across different networks, 5G cellular, or AP-isolated Wi-Fi",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (state.enableInternetRelayOptIn) ext.successBg else scheme.surfaceContainerHighest
                        ) {
                            Text(
                                text = if (state.enableInternetRelayOptIn) "Opt-In • E2EE" else "On-Demand",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (state.enableInternetRelayOptIn) ext.successFg else scheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = wormholeCodeInput,
                        onValueChange = { wormholeCodeInput = it.take(40) },
                        label = { Text("Wormhole Code") },
                        placeholder = { Text("e.g. 482-nexus-91") },
                        singleLine = true,
                        trailingIcon = {
                            Row {
                                TextButton(
                                    onClick = {
                                        wormholeCodeInput = NexSendAndroidBridge.generateWormholeCode()
                                    },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("New")
                                }
                                IconButton(
                                    onClick = {
                                        if (wormholeCodeInput.isNotBlank()) {
                                            bridge.copyTextToClipboard("Wormhole Code", wormholeCodeInput, isSensitive = true)
                                        }
                                    },
                                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                ) {
                                    Icon(NexSendIcons.Copy, contentDescription = "Copy Wormhole Code")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (state.relayServerUrl.isNotBlank()) {
                        Text(
                            text = "Relay: ${state.relayServerUrl}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = scheme.primary
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { bridge.sendStagedViaWormhole(wormholeCodeInput) },
                            enabled = wormholeCodeInput.isNotBlank(),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = if (state.stagedItems.isNotEmpty()) {
                                    "Send Staged (${state.stagedItems.size})"
                                } else {
                                    "Send Staged"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalButton(
                            onClick = { bridge.receiveViaWormhole(wormholeCodeInput) },
                            enabled = wormholeCodeInput.isNotBlank(),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Receive via Code", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        // 5. Responsive Device Toolbar & Lazy Peer List
        item(key = "endpointsHeader") {
            val pairedCount = state.nearbyPeers.count {
                it.trustLevel.equals("Trusted", ignoreCase = true) ||
                    it.trustLevel.equals("Paired", ignoreCase = true) ||
                    it.trustLevel.equals("MyDevice", ignoreCase = true)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Nearby & Connected Devices",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = "${state.nearbyPeers.size} online • $pairedCount paired",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onOpenQrSheet,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(NexSendIcons.QrScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scan QR", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { bridge.scanNetwork() },
                        enabled = !state.isScanning,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (state.isScanning) "Scanning…" else "Rescan", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onOpenLanConfig,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("+ Code / IP", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (state.nearbyPeers.isEmpty()) {
            item(key = "emptyEndpoints") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "No online peers discovered right now. Tap Scan QR, Rescan, or + Code / IP.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            itemsIndexed(sortedNearbyPeers, key = { _, peer -> "online-${peer.deviceId}" }) { idx, peer ->
                val isTrusted = peer.trustLevel.equals("Trusted", ignoreCase = true) ||
                    peer.trustLevel.equals("Paired", ignoreCase = true)
                val isMyDevice = peer.trustLevel.equals("MyDevice", ignoreCase = true)
                val isBlocked = peer.trustLevel.equals("Blocked", ignoreCase = true)
                val statusLabel = when {
                    isMyDevice -> "My Device"
                    isTrusted -> "Paired"
                    isBlocked -> "Blocked"
                    else -> "Unpaired"
                }
                val statusBg = when {
                    isMyDevice -> scheme.primaryContainer
                    isTrusted -> ext.successBg
                    isBlocked -> scheme.errorContainer
                    else -> scheme.surfaceContainerHighest
                }
                val statusFg = when {
                    isMyDevice -> scheme.onPrimaryContainer
                    isTrusted -> ext.successFg
                    isBlocked -> scheme.onErrorContainer
                    else -> scheme.onSurfaceVariant
                }
                val deviceIcon = if (
                    peer.formFactor.equals("Phone", ignoreCase = true) ||
                    peer.platform.contains("Android", ignoreCase = true) ||
                    peer.platform.contains("iOS", ignoreCase = true)
                ) {
                    NexSendIcons.PhoneClone
                } else {
                    NexSendIcons.Devices
                }

                WashCard(
                    shape = rememberConnectedTileShape(idx, sortedNearbyPeers.size),
                    modifier = Modifier
                        .fillMaxWidth()
                        .nexSendPressable(onClick = { onSendToPeer(peer) })
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(scheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = deviceIcon,
                                    contentDescription = null,
                                    tint = scheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isBlocked) scheme.error else ext.successFg)
                                    )
                                    Text(
                                        text = peer.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = statusBg
                                    ) {
                                        Text(
                                            text = statusLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = statusFg,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "${peer.platform} • ${peer.ipPort} • ${peer.transportLabel}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            IconButton(
                                onClick = { bridge.setPeerFavorite(peer.deviceId, !peer.isFavorite) },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = if (peer.isFavorite) "Remove favorite" else "Pin favorite",
                                    tint = if (peer.isFavorite) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.45f)
                                )
                            }
                            IconButton(
                                onClick = {
                                    noteTargetPeer = peer
                                    noteDraft = ""
                                },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Send text note to ${peer.displayName}",
                                    tint = scheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    trustTargetDevice = TrustedDeviceUiModel(
                                        deviceId = peer.deviceId,
                                        displayName = peer.displayName,
                                        deviceModel = peer.formFactor,
                                        platform = peer.platform,
                                        trustLevel = peer.trustLevel,
                                        isFavorite = peer.isFavorite,
                                        lastSeenUnixMs = System.currentTimeMillis()
                                    )
                                },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(
                                    text = when {
                                        isMyDevice -> "My Device"
                                        isTrusted -> "Paired"
                                        isBlocked -> "Blocked"
                                        else -> "Trust"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!isMyDevice && !isBlocked) {
                                TextButton(
                                    onClick = { bridge.setPeerTrust(peer.deviceId, "MyDevice") },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("Mark as My Device", maxLines = 1)
                                }
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            FilledTonalButton(
                                onClick = { onSendToPeer(peer) },
                                enabled = !isBlocked,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(
                                    text = if (state.stagedItems.isEmpty()) "Select" else "Send (${state.stagedItems.size})",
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

        // 5b. Collapsible Saved Devices (Offline) + Queue Until Online
        if (offlineSavedPeers.isNotEmpty()) {
            item(key = "offlineSaved") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .nexSendPressable(onClick = { showOfflineSaved = !showOfflineSaved }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Saved Devices — Offline (${offlineSavedPeers.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Queue staged files to deliver automatically when a saved device comes online",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = { showOfflineSaved = !showOfflineSaved },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text(if (showOfflineSaved) "Hide" else "Show")
                            }
                        }
                        AnimatedVisibility(visible = showOfflineSaved) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                offlineSavedPeers.forEach { rec ->
                                    val recIsMyDevice = rec.trustLevel.equals("MyDevice", ignoreCase = true)
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = scheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Text(
                                                            text = rec.displayName + if (rec.isFavorite) " ★" else "",
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            fontWeight = FontWeight.Bold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f, fill = false)
                                                        )
                                                        Surface(
                                                            shape = RoundedCornerShape(999.dp),
                                                            color = if (recIsMyDevice) scheme.primaryContainer else ext.successBg
                                                        ) {
                                                            Text(
                                                                text = if (recIsMyDevice) "My Device" else "Paired",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = FontWeight.Bold,
                                                                color = if (recIsMyDevice) scheme.onPrimaryContainer else ext.successFg,
                                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                    Text(
                                                        text = "${rec.platform} • Offline",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = scheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                FilledTonalButton(
                                                    onClick = {
                                                        bridge.queueForOfflinePeer(rec.deviceId, rec.displayName)
                                                    },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .defaultMinSize(minHeight = 48.dp)
                                                ) {
                                                    Text(
                                                        text = "Queue for When Online",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                OutlinedButton(
                                                    onClick = { trustTargetDevice = rec },
                                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                                ) {
                                                    Text("Manage", maxLines = 1)
                                                }
                                            }
                                        }
                                    }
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
                        .defaultMinSize(minHeight = 56.dp)
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = NexSendIcons.Share,
                        contentDescription = null,
                        tint = scheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("System Share Sheet", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "Export staged files or web link via Android Sharesheet",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    noteTargetPeer?.let { target ->
        AlertDialog(
            onDismissRequest = { noteTargetPeer = null },
            title = { Text("Send Note to ${target.displayName}", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = noteDraft,
                    onValueChange = { noteDraft = it },
                    label = { Text("Message or link") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        bridge.sendTextToPeer(target, noteDraft)
                        noteTargetPeer = null
                        noteDraft = ""
                    },
                    enabled = noteDraft.isNotBlank(),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Send")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { noteTargetPeer = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Cancel", maxLines = 1)
                }
            }
        )
    }

    trustTargetDevice?.let { target ->
        PeerTrustDialog(
            deviceId = target.deviceId,
            displayName = target.displayName,
            platform = target.platform,
            trustLevel = target.trustLevel,
            onSetTrust = { newLevel -> bridge.setPeerTrust(target.deviceId, newLevel) },
            onForget = { bridge.forgetPeer(target.deviceId) },
            onDismiss = { trustTargetDevice = null }
        )
    }
}
