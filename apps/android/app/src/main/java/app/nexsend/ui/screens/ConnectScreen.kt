package app.nexsend.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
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
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.theme.LocalNexSendColors
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.SecureRandom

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
    val context = LocalContext.current
    val ext = LocalNexSendColors.current
    val coroutineScope = rememberCoroutineScope()
    var pinInput by remember {
        mutableStateOf(state.largeFileLinkPassword)
    }
    var manualPairInput by remember { mutableStateOf("") }
    var manualPairError by remember { mutableStateOf<String?>(null) }
    var isPairingManually by remember { mutableStateOf(false) }
    var noteTargetPeer by remember { mutableStateOf<PeerUiModel?>(null) }
    var noteDraft by remember { mutableStateOf("") }
    var trustTargetPeer by remember { mutableStateOf<PeerUiModel?>(null) }

    val submitManualPair: () -> Unit = submit@{
        if (isPairingManually) return@submit
        val validationErr = NexSendAndroidBridge.validateManualPairingInput(manualPairInput)
        if (validationErr != null) {
            manualPairError = validationErr
            return@submit
        }
        manualPairError = null
        isPairingManually = true
        val submitted = manualPairInput.trim()
        coroutineScope.launch {
            val res = bridge.connectManualPairingCode(submitted)
            isPairingManually = false
            res.onSuccess {
                manualPairInput = ""
                manualPairError = null
            }.onFailure { err ->
                manualPairError = err.message ?: "Unable to connect using this pairing code."
            }
        }
    }

    val hotspotPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            bridge.dispatchCommand(
                """{"command":"start_guided_hotspot"}""",
                "Starting Local-Only Hotspot..."
            )
        } else {
            bridge.showToast("Hotspot permission denied — enable nearby Wi-Fi/Location permission in Settings")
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

        // 1. Showcase Dark-Framed Direct Web Link QR Portal
        item(key = "qrPortal") {
            val portalAwake = state.browserShareRunning && state.browserShareHasApprovedVisitor
            val portalStatusLabel = when {
                !state.browserShareRunning -> "Stopped"
                portalAwake -> "Active • Awake"
                else -> "Live"
            }
            val portalStatusBg = when {
                !state.browserShareRunning -> MaterialTheme.colorScheme.surfaceContainerHighest
                portalAwake -> ext.successBg
                else -> MaterialTheme.colorScheme.primaryContainer
            }
            val portalStatusFg = when {
                !state.browserShareRunning -> MaterialTheme.colorScheme.onSurfaceVariant
                portalAwake -> ext.successFg
                else -> MaterialTheme.colorScheme.onPrimaryContainer
            }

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
                                text = "Web Share Link",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = state.browserShareUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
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
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    // Dark Showcase QR Backdrop Frame (directly encodes the Web Share URL)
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

                    Text(
                        text = if (state.browserShareRunning) {
                            "Scan this QR code with any phone camera to open the Web Share page directly. First visit requests host approval."
                        } else {
                            "Web Share server is stopped. Start the server to allow browser access."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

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
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Copy URL", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(
                            onClick = { bridge.openUrlInBrowser(state.browserShareUrl) },
                            enabled = state.browserShareRunning,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Open Link", maxLines = 1, softWrap = false)
                        }
                    }

                    OutlinedButton(
                        onClick = { bridge.setBrowserShareStatus(!state.browserShareRunning) },
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(
                            1.dp,
                            if (state.browserShareRunning) {
                                MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                            } else {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                            }
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (state.browserShareRunning) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            text = if (state.browserShareRunning) "Stop Web Server" else "Start Web Server",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        // 1b. Dedicated Manual Peer Pairing Code & QR Scanner Entry (Outside Scanner)
        item(key = "manualPairing") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Pair with Device Code",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.semantics { heading() }
                            )
                            Text(
                                text = "Your Peer Pairing Code for NexSend apps",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = onOpenQrSheet,
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) {
                            Text("Scan QR", maxLines = 1, softWrap = false)
                        }
                    }

                    SegmentedCodeStrip(code = state.browserShareCode)

                    OutlinedTextField(
                        value = manualPairInput,
                        onValueChange = {
                            manualPairInput = it
                            if (manualPairError != null) manualPairError = null
                        },
                        label = { Text("Enter 6-digit pairing code, nexsend:// link, or IP") },
                        placeholder = { Text("482-910 or 192.168.1.42") },
                        singleLine = true,
                        isError = manualPairError != null,
                        supportingText = manualPairError?.let { err ->
                            { Text(err, color = MaterialTheme.colorScheme.error) }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitManualPair() }),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = submitManualPair,
                            enabled = manualPairInput.isNotBlank() && !isPairingManually,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            if (isPairingManually) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.size(8.dp))
                                Text("Connecting…", maxLines = 1, softWrap = false)
                            } else {
                                Text("Pair Device", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                            }
                        }
                        if (manualPairInput.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    manualPairInput = ""
                                    manualPairError = null
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Clear", maxLines = 1, softWrap = false)
                            }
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
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "Require host approval on first browser open",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Keeps server running and device awake once approved until stopped",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.browserShareRequireVisitorApproval,
                            onCheckedChange = { require ->
                                bridge.setBrowserShareRequireVisitorApproval(require)
                            }
                        )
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
                                if (state.hotspotActive) {
                                    bridge.dispatchCommand(
                                        """{"command":"stop_guided_hotspot"}""",
                                        "Stopped hotspot"
                                    )
                                } else {
                                    val requiredPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        Manifest.permission.NEARBY_WIFI_DEVICES
                                    } else {
                                        Manifest.permission.ACCESS_FINE_LOCATION
                                    }
                                    if (ContextCompat.checkSelfPermission(context, requiredPerm) == PackageManager.PERMISSION_GRANTED) {
                                        bridge.dispatchCommand(
                                            """{"command":"start_guided_hotspot"}""",
                                            "Starting Local-Only Hotspot..."
                                        )
                                    } else {
                                        hotspotPermLauncher.launch(requiredPerm)
                                    }
                                }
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

        // 5. Organized Device List
        item(key = "endpoints") {
            val pairedCount = state.nearbyPeers.count {
                it.trustLevel.equals("Trusted", ignoreCase = true) ||
                    it.trustLevel.equals("Paired", ignoreCase = true) ||
                    it.trustLevel.equals("MyDevice", ignoreCase = true)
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Nearby & Connected Devices",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { heading() }
                            )
                            Text(
                                text = "${state.nearbyPeers.size} discovered • $pairedCount paired",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = { bridge.scanNetwork() },
                                enabled = !state.isScanning
                            ) {
                                Text(if (state.isScanning) "Scanning…" else "Scan", maxLines = 1, softWrap = false)
                            }
                            TextButton(onClick = onOpenLanConfig) {
                                Text("+ IP", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    if (state.nearbyPeers.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "No devices discovered yet. Tap Scan, enter a 6-digit Pairing Code above, or add an IP manually.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    } else {
                        state.nearbyPeers.forEachIndexed { idx, peer ->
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
                                isMyDevice || isTrusted -> ext.successBg
                                isBlocked -> MaterialTheme.colorScheme.errorContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            }
                            val statusFg = when {
                                isMyDevice || isTrusted -> ext.successFg
                                isBlocked -> MaterialTheme.colorScheme.onErrorContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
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
                                shape = rememberConnectedTileShape(idx, state.nearbyPeers.size),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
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
                                                .background(MaterialTheme.colorScheme.primaryContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = deviceIcon,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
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
                                                        .background(if (isBlocked) MaterialTheme.colorScheme.error else ext.successFg)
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
                                                        softWrap = false,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "${peer.platform} • ${peer.ipPort} • ${peer.transportLabel}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        IconButton(
                                            onClick = { bridge.setPeerFavorite(peer.deviceId, !peer.isFavorite) }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Star,
                                                contentDescription = if (peer.isFavorite) "Remove favorite" else "Pin favorite",
                                                tint = if (peer.isFavorite) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                                }
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                noteTargetPeer = peer
                                                noteDraft = ""
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Edit,
                                                contentDescription = "Send text note to ${peer.displayName}",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = { trustTargetPeer = peer },
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                                        ) {
                                            Text(
                                                text = if (isBlocked) "Blocked" else "Trust",
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        Spacer(modifier = Modifier.weight(1f))
                                        FilledTonalButton(
                                            onClick = { onSendToPeer(peer) },
                                            enabled = !isBlocked,
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                            modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                                        ) {
                                            Text(
                                                text = if (state.stagedItems.isEmpty()) "Select" else "Send (${state.stagedItems.size})",
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false
                                            )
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
                    enabled = noteDraft.isNotBlank()
                ) {
                    Text("Send")
                }
            },
            dismissButton = {
                TextButton(onClick = { noteTargetPeer = null }) {
                    Text("Cancel", maxLines = 1, softWrap = false)
                }
            }
        )
    }

    trustTargetPeer?.let { target ->
        PeerTrustDialog(
            deviceId = target.deviceId,
            displayName = target.displayName,
            platform = target.platform,
            trustLevel = target.trustLevel,
            onSetTrust = { newLevel -> bridge.setPeerTrust(target.deviceId, newLevel) },
            onDismiss = { trustTargetPeer = null }
        )
    }
}
