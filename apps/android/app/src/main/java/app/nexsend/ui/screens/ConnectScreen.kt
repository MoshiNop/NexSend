package app.nexsend.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.TrustedDeviceUiModel
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.glass.EmptyHero
import app.nexsend.ui.glass.GlassChip
import app.nexsend.ui.glass.GlassCircle
import app.nexsend.ui.glass.GlassDialog
import app.nexsend.ui.glass.GlassIcon
import app.nexsend.ui.glass.GlassPanel
import app.nexsend.ui.glass.GlassPill
import app.nexsend.ui.glass.GlassTextField
import app.nexsend.ui.glass.Section
import app.nexsend.ui.glass.ToggleRow
import app.nexsend.ui.glass.WashPanel
import app.nexsend.ui.glass.cardPaint
import app.nexsend.ui.glass.pressable
import app.nexsend.ui.glass.riseIn
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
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
    onSendToPeer: (PeerUiModel) -> Unit,
) {
    val context = LocalContext.current
    val c = clear

    var pinInput by remember { mutableStateOf(state.largeFileLinkPassword) }
    var pinVisible by rememberSaveable { mutableStateOf(false) }
    var showOfflineSaved by rememberSaveable { mutableStateOf(true) }
    var wormholeCodeInput by rememberSaveable {
        mutableStateOf(
            state.activeWormholeCode.ifBlank { NexSendAndroidBridge.generateWormholeCode() },
        )
    }
    var noteTargetPeer by remember { mutableStateOf<PeerUiModel?>(null) }
    var noteDraft by remember { mutableStateOf("") }
    var trustTargetDevice by remember { mutableStateOf<TrustedDeviceUiModel?>(null) }

    val hotspotPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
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
        "7d" to "7 Days",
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
                .thenByDescending { it.isFavorite },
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
        browserShareUrl = state.browserShareUrl,
    )
    val smartWebQrPayload = remember(state.browserShareUrl, effectivePairUri) {
        NexSendAndroidBridge.buildSmartWebShareQrPayload(state.browserShareUrl, effectivePairUri)
    }

    val chromeInsets = app.nexsend.ui.glass.LocalScreenChromeInsets.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = chromeInsets.top, bottom = chromeInsets.bottom),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // 0. My Devices
        if (onlineMyDevices.isNotEmpty() || offlineMyDevices.isNotEmpty()) {
            item(key = "myDevicesTop") {
                Section(title = "My Devices (${onlineMyDevices.size + offlineMyDevices.size})") {
                    WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Persistent personal devices • Direct LAN or offline auto-queue",
                                style = ClearType.sub,
                                color = c.muted,
                            )
                            onlineMyDevices.forEach { myPeer ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(if (c.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.56f))
                                        .pressable(onClick = { onSendToPeer(myPeer) }, role = Role.Button)
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    GlassIcon(tint = Candy.Lime, size = 38.dp) {
                                        Icon(LucideIcons.TabletSmartphone, null, modifier = Modifier.size(18.dp))
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(myPeer.displayName, style = ClearType.item, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${myPeer.platform} • Online • ${myPeer.transportLabel}", style = ClearType.hint, color = Candy.Lime)
                                    }
                                    GlassPill(
                                        label = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Select",
                                        accent = Candy.Sky,
                                        onClick = { onSendToPeer(myPeer) },
                                    )
                                }
                            }
                            offlineMyDevices.forEach { dev ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(if (c.isDark) Color.White.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.42f))
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        GlassIcon(tint = Candy.InkBlue, size = 38.dp) {
                                            Icon(LucideIcons.Monitor, null, modifier = Modifier.size(18.dp))
                                        }
                                        Column(Modifier.weight(1f)) {
                                            Text(dev.displayName, style = ClearType.item, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${dev.platform} • Offline", style = ClearType.hint, color = c.muted)
                                        }
                                    }
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        GlassChip(
                                            label = "Queue When Online",
                                            selected = false,
                                            onClick = { bridge.queueForOfflinePeer(dev.deviceId, dev.displayName) },
                                        )
                                        GlassChip(
                                            label = "Manage",
                                            selected = false,
                                            onClick = { trustTargetDevice = dev },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 1. Live Web Share Portal + Dual QR
        item(key = "webSharePortal") {
            val portalTint = when {
                !state.browserShareRunning -> Candy.InkBlue
                !canRenderWebQr -> Candy.Tangerine
                else -> Candy.Lime
            }
            val portalLabel = when {
                !state.browserShareRunning -> "Stopped"
                !canRenderWebQr -> "Offline (Loopback)"
                state.browserShareHasApprovedVisitor -> "Active • Awake"
                else -> "Live"
            }

            GlassPanel(shape = RoundedCornerShape(30.dp), modifier = Modifier.fillMaxWidth().riseIn(0, "webPortal")) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Web Share Link", style = ClearType.card, color = c.ink)
                            Text(
                                text = if (canRenderWebQr) state.browserShareUrl else "Not serving on LAN",
                                style = ClearType.hint,
                                color = if (canRenderWebQr) Candy.Sky else c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = portalLabel,
                            style = ClearType.label,
                            color = portalTint,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(portalTint.copy(alpha = if (c.isDark) 0.22f else 0.14f))
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }

                    if (canRenderWebQr) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color.White)
                                .border(1.5.dp, Candy.Sky.copy(alpha = 0.45f), RoundedCornerShape(24.dp))
                                .padding(14.dp),
                        ) {
                            RealQrCodeView(payload = smartWebQrPayload, modifier = Modifier.size(168.dp))
                        }
                        Text(
                            text = "Smart Dual QR: phone cameras open the Web Portal; NexSend's scanner pairs natively app-to-app.",
                            style = ClearType.sub,
                            color = c.muted,
                        )
                    } else {
                        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = if (!state.browserShareRunning) {
                                    "Web Share server is stopped. Start the server below to generate a live QR code."
                                } else {
                                    "No active Wi-Fi or Hotspot IPv4 detected (127.0.0.1). Connect to Wi-Fi or start Guided Hotspot below."
                                },
                                style = ClearType.sub,
                                color = c.muted,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (c.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.54f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${state.stagedItems.size} file(s) shared on portal",
                            style = ClearType.sub.copy(fontWeight = FontWeight.SemiBold),
                            color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        GlassChip(
                            label = "Manage Shared Files",
                            selected = true,
                            accent = Candy.Sky,
                            onClick = onManageSharedFiles,
                        )
                    }

                    if (state.browserLinkExpired) {
                        Text(
                            text = "Browser link expired or one-time download consumed. Update expiry below to refresh.",
                            style = ClearType.sub,
                            color = Candy.Tomato,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        GlassPill(
                            label = "Copy URL",
                            enabled = canRenderWebQr,
                            accent = Candy.Sky,
                            leading = { Icon(LucideIcons.Copy, null, modifier = Modifier.size(15.dp)) },
                            onClick = { bridge.copyTextToClipboard("NexSend Web Portal", state.browserShareUrl) },
                            modifier = Modifier.weight(1f),
                        )
                        GlassPill(
                            label = "Open Link",
                            enabled = canRenderWebQr,
                            leading = { Icon(LucideIcons.Globe, null, modifier = Modifier.size(15.dp)) },
                            onClick = { bridge.openUrlInBrowser(state.browserShareUrl) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    if (canRenderWebQr && state.browserShareSlugUrl.isNotBlank()) {
                        GlassPill(
                            label = "Copy Secret /s/ Capability Link",
                            leading = { Icon(LucideIcons.Link2, null, modifier = Modifier.size(15.dp)) },
                            onClick = {
                                bridge.copyTextToClipboard(
                                    label = "Capability Share Link",
                                    text = state.browserShareSlugUrl,
                                    isSensitive = true,
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    GlassPill(
                        label = if (state.browserShareRunning) "Stop Web Server" else "Start Web Server",
                        accent = if (state.browserShareRunning) Candy.Tomato else Candy.Lime,
                        onClick = { bridge.setBrowserShareStatus(!state.browserShareRunning) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 2. Link Expiry, Host Approval & PIN
        item(key = "linkSecurity") {
            val savedPin = state.browserSharePin.ifBlank { state.largeFileLinkPassword }
            val hasUnsavedPin = state.largeFileLinkPasswordEnabled && pinInput.trim() != savedPin

            Section(title = "Web Access & Link Security") {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            expiryChoices.forEach { (value, label) ->
                                GlassChip(
                                    label = label,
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
                                    accent = Candy.Sky,
                                )
                            }
                        }

                        ToggleRow(
                            icon = LucideIcons.ShieldCheck,
                            iconTint = Candy.Sky,
                            title = "Require host approval on first browser open",
                            subtitle = "Keeps server running and device awake once approved until stopped",
                            checked = state.browserShareRequireVisitorApproval,
                            onCheckedChange = { bridge.setBrowserShareRequireVisitorApproval(it) },
                        )
                        ToggleRow(
                            icon = LucideIcons.Upload,
                            iconTint = Candy.Mint,
                            title = "Require host approval for uploads",
                            checked = state.browserShareRequireApproval,
                            onCheckedChange = { require ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_browser_share_require_approval")
                                    put("require_approval", require)
                                }
                                bridge.dispatchCommand(
                                    cmd.toString(),
                                    if (require) "Browser upload approval enabled" else "Browser uploads auto-accepted",
                                )
                            },
                        )
                        ToggleRow(
                            icon = LucideIcons.Lock,
                            iconTint = Candy.Grape,
                            title = "Protect Web Share with PIN",
                            checked = state.largeFileLinkPasswordEnabled,
                            onCheckedChange = { enabled ->
                                val effectivePin = if (enabled) {
                                    pinInput.trim().takeIf { it.length >= 4 }
                                        ?: (100000 + SecureRandom().nextInt(900000)).toString()
                                } else ""
                                pinInput = effectivePin
                                val cmd = JSONObject().apply {
                                    put("command", "set_large_file_link_options")
                                    put("expiry", currentExpiry)
                                    put("password_enabled", enabled)
                                    put("password", effectivePin)
                                }
                                bridge.dispatchCommand(
                                    cmd.toString(),
                                    if (enabled) "Browser Share PIN enabled" else "Browser Share PIN disabled",
                                )
                            },
                            showDivider = false,
                        )

                        if (state.largeFileLinkPasswordEnabled) {
                            GlassTextField(
                                value = pinInput,
                                onValueChange = { pinInput = it.take(32) },
                                placeholder = "Web Share PIN (4+ chars)",
                                visualTransformation = if (pinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                trailing = {
                                    GlassChip(
                                        label = if (pinVisible) "Hide" else "Show",
                                        selected = pinVisible,
                                        onClick = { pinVisible = !pinVisible },
                                    )
                                },
                            )
                            if (hasUnsavedPin) {
                                Text("Unsaved changes — tap Apply PIN to activate", style = ClearType.hint, color = Candy.Tangerine)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                GlassPill(
                                    label = if (hasUnsavedPin) "Apply PIN *" else "Apply PIN",
                                    accent = Candy.Sky,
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
                                    modifier = Modifier.weight(1f),
                                )
                                if (savedPin.isNotBlank()) {
                                    GlassPill(
                                        label = "Copy PIN",
                                        leading = { Icon(LucideIcons.Copy, null, modifier = Modifier.size(15.dp)) },
                                        onClick = { bridge.copyTextToClipboard("Web Share PIN", savedPin, isSensitive = true) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Guided Direct Hotspot
        item(key = "hotspot") {
            val liveWifiQr = if (state.hotspotActive && state.hotspotSsid.isNotBlank()) {
                state.hotspotWifiQr.ifBlank {
                    RealAndroidHardwareAdapter.formatWifiQrString(state.hotspotSsid, state.hotspotPass)
                }
            } else ""

            WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        GlassIcon(tint = Candy.Tangerine, size = 40.dp) {
                            Icon(LucideIcons.Wifi, null, modifier = Modifier.size(20.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Guided Direct Hotspot", style = ClearType.item, color = c.ink)
                            Text(
                                text = when {
                                    state.isStartingHotspot -> "Starting Local-Only Hotspot..."
                                    state.hotspotActive && state.hotspotSsid.isNotBlank() ->
                                        "Active • Scan Wi-Fi QR or copy credentials"
                                    else -> "Direct phone-hosted Wi-Fi AP without a router"
                                },
                                style = ClearType.sub,
                                color = c.muted,
                            )
                        }
                        GlassPill(
                            label = when {
                                state.isStartingHotspot -> "Starting"
                                state.hotspotActive -> "Stop"
                                else -> "Start"
                            },
                            enabled = !state.isStartingHotspot,
                            accent = if (state.hotspotActive) Candy.Tomato else Candy.Sky,
                            leading = if (state.isStartingHotspot) {
                                { CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White) }
                            } else null,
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
                        )
                    }

                    if (state.hotspotActive && state.hotspotSsid.isNotBlank()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (liveWifiQr.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(Color.White)
                                        .padding(12.dp),
                                ) {
                                    RealQrCodeView(payload = liveWifiQr, modifier = Modifier.size(144.dp))
                                }
                            }
                            Text("SSID: ${state.hotspotSsid}", style = ClearType.item, color = c.ink)
                            if (state.hotspotPass.isNotBlank()) {
                                Text("Passphrase: ${state.hotspotPass}", style = ClearType.sub, color = c.muted)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GlassPill(
                                    label = "Copy SSID",
                                    onClick = { bridge.copyTextToClipboard("Hotspot SSID", state.hotspotSsid) },
                                    modifier = Modifier.weight(1f),
                                )
                                if (state.hotspotPass.isNotBlank()) {
                                    GlassPill(
                                        label = "Copy Key",
                                        onClick = { bridge.copyTextToClipboard("Hotspot Key", state.hotspotPass, isSensitive = true) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Text(
                            text = "Android 8–12 requires Location permission enabled for Local-Only Hotspot.",
                            style = ClearType.hint,
                            color = c.muted,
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
            WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        GlassIcon(tint = Candy.Grape, size = 40.dp) {
                            Icon(LucideIcons.Users, null, modifier = Modifier.size(20.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Multi-Peer Room Broadcast", style = ClearType.item, color = c.ink)
                            Text(
                                text = state.activeRoomCode?.let {
                                    "Room #$it • $otherRoomPeersCount other online peer(s)"
                                } ?: "Broadcast files simultaneously to room members on Wi-Fi",
                                style = ClearType.sub,
                                color = c.muted,
                            )
                        }
                        GlassPill(
                            label = if (state.activeRoomCode != null) "Manage" else "Open",
                            accent = Candy.Grape,
                            onClick = onOpenGroupSheet,
                        )
                    }
                    state.activeRoomCode?.let { roomCode ->
                        GlassPill(
                            label = "Copy Room Code ($roomCode)",
                            leading = { Icon(LucideIcons.Copy, null, modifier = Modifier.size(15.dp)) },
                            onClick = { bridge.copyTextToClipboard("NexSend Room Code", roomCode) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 4b. Cross-Network Wormhole / Relay
        item(key = "wormholeRelay") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .cardPaint(CardTone.Lavender, radius = 26.dp)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Cross-Network Wormhole / Relay", style = ClearType.card, color = c.ink)
                        Text(
                            text = "End-to-end encrypted transfer across cellular or isolated Wi-Fi",
                            style = ClearType.sub,
                            color = c.muted,
                        )
                    }
                    Text(
                        text = if (state.enableInternetRelayOptIn) "Opt-In • E2EE" else "On-Demand",
                        style = ClearType.label,
                        color = if (state.enableInternetRelayOptIn) Candy.Lime else c.muted,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (state.enableInternetRelayOptIn) Candy.Lime.copy(alpha = 0.16f)
                                else Color.White.copy(alpha = 0.25f),
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                GlassTextField(
                    value = wormholeCodeInput,
                    onValueChange = { wormholeCodeInput = it.take(40) },
                    placeholder = "Wormhole Code (e.g. 482-nexus-91)",
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            GlassChip(
                                label = "New",
                                selected = false,
                                onClick = { wormholeCodeInput = NexSendAndroidBridge.generateWormholeCode() },
                            )
                            GlassCircle(
                                onClick = {
                                    if (wormholeCodeInput.isNotBlank()) {
                                        bridge.copyTextToClipboard("Wormhole Code", wormholeCodeInput, isSensitive = true)
                                    }
                                },
                                size = 36.dp,
                            ) {
                                Icon(LucideIcons.Copy, contentDescription = "Copy Wormhole Code", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                )

                if (state.relayServerUrl.isNotBlank()) {
                    Text("Relay: ${state.relayServerUrl}", style = ClearType.hint, color = Candy.Sky)
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassPill(
                        label = if (state.stagedItems.isNotEmpty()) "Send Staged (${state.stagedItems.size})" else "Send Staged",
                        enabled = wormholeCodeInput.isNotBlank(),
                        accent = Candy.Sky,
                        onClick = { bridge.sendStagedViaWormhole(wormholeCodeInput) },
                        modifier = Modifier.weight(1f),
                    )
                    GlassPill(
                        label = "Receive via Code",
                        enabled = wormholeCodeInput.isNotBlank(),
                        accent = Candy.Grape,
                        onClick = { bridge.receiveViaWormhole(wormholeCodeInput) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 5. Nearby & Connected Devices
        item(key = "endpointsHeader") {
            val pairedCount = state.nearbyPeers.count {
                it.trustLevel.equals("Trusted", ignoreCase = true) ||
                    it.trustLevel.equals("Paired", ignoreCase = true) ||
                    it.trustLevel.equals("MyDevice", ignoreCase = true)
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Section(title = "Nearby & Connected Devices (${state.nearbyPeers.size} online • $pairedCount paired)") {}
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassPill(
                        label = "Scan QR",
                        accent = Candy.Sky,
                        leading = { Icon(LucideIcons.QrCode, null, modifier = Modifier.size(16.dp)) },
                        onClick = onOpenQrSheet,
                    )
                    GlassChip(
                        label = if (state.isScanning) "Scanning…" else "Rescan",
                        selected = state.isScanning,
                        onClick = { if (!state.isScanning) bridge.scanNetwork() },
                        accent = Candy.Sky,
                    )
                    GlassChip(label = "+ Code / IP", selected = false, onClick = onOpenLanConfig)
                }
            }
        }

        if (state.nearbyPeers.isEmpty()) {
            item(key = "emptyEndpoints") {
                EmptyHero(
                    icon = LucideIcons.Smartphone,
                    title = "No online peers discovered",
                    subtitle = "Tap Scan QR, Rescan, or + Code / IP to pair a device on this LAN.",
                    tint = Candy.Tangerine,
                )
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
                val statusTint = when {
                    isMyDevice -> Candy.Lime
                    isTrusted -> Candy.Sky
                    isBlocked -> Candy.Tomato
                    else -> Candy.InkBlue
                }
                val deviceIcon = if (
                    peer.formFactor.equals("Phone", ignoreCase = true) ||
                    peer.platform.contains("Android", ignoreCase = true)
                ) LucideIcons.Smartphone else LucideIcons.Monitor

                WashPanel(
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .riseIn(idx.coerceAtMost(6), "connPeer-${peer.deviceId}"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            GlassIcon(tint = statusTint, size = 40.dp) {
                                Icon(deviceIcon, null, modifier = Modifier.size(19.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = peer.displayName,
                                        style = ClearType.item,
                                        color = c.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Text(
                                        text = statusLabel,
                                        style = ClearType.hint.copy(fontWeight = FontWeight.Bold),
                                        color = statusTint,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(statusTint.copy(alpha = if (c.isDark) 0.22f else 0.12f))
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                    if (peer.protocolKind != "NexSend") {
                                        Text(
                                            text = peer.protocolKind,
                                            style = ClearType.hint.copy(fontWeight = FontWeight.Bold),
                                            color = Candy.Sky,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(Candy.Sky.copy(alpha = if (c.isDark) 0.22f else 0.12f))
                                                .padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = "${peer.platform} • ${peer.ipPort} • ${peer.transportLabel}",
                                    style = ClearType.hint,
                                    color = c.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            GlassCircle(
                                onClick = { bridge.setPeerFavorite(peer.deviceId, !peer.isFavorite) },
                                size = 38.dp,
                                tint = if (peer.isFavorite) Candy.Lemon else c.muted,
                            ) {
                                Icon(LucideIcons.Star, contentDescription = "Favorite ${peer.displayName}", modifier = Modifier.size(17.dp))
                            }
                            GlassCircle(
                                onClick = {
                                    noteTargetPeer = peer
                                    noteDraft = ""
                                },
                                size = 38.dp,
                            ) {
                                Icon(LucideIcons.Pencil, contentDescription = "Send note to ${peer.displayName}", modifier = Modifier.size(17.dp))
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassPill(
                                label = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Select",
                                accent = Candy.Sky,
                                onClick = { onSendToPeer(peer) },
                            )
                            if (!isMyDevice && !isBlocked) {
                                GlassChip(
                                    label = "Mark as My Device",
                                    selected = false,
                                    onClick = { bridge.setPeerTrust(peer.deviceId, "MyDevice") },
                                )
                            }
                            GlassChip(
                                label = "Trust",
                                selected = false,
                                onClick = {
                                    trustTargetDevice = TrustedDeviceUiModel(
                                        deviceId = peer.deviceId,
                                        displayName = peer.displayName,
                                        deviceModel = peer.platform,
                                        platform = peer.platform,
                                        trustLevel = peer.trustLevel,
                                        isFavorite = peer.isFavorite,
                                        lastSeenUnixMs = 0L,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        // Saved Offline Peers (Collapsible)
        if (offlineSavedPeers.isNotEmpty()) {
            item(key = "offlineSavedHeader") {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Saved Devices — Offline (${offlineSavedPeers.size})",
                                style = ClearType.item,
                                color = c.ink,
                            )
                            GlassChip(
                                label = if (showOfflineSaved) "Hide" else "Show",
                                selected = showOfflineSaved,
                                onClick = { showOfflineSaved = !showOfflineSaved },
                            )
                        }
                        AnimatedVisibility(visible = showOfflineSaved) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                offlineSavedPeers.forEach { rec ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(if (c.isDark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.45f))
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(Modifier.fillMaxWidth()) {
                                            Text(rec.displayName, style = ClearType.item, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${rec.platform} • ${rec.trustLevel}", style = ClearType.hint, color = c.muted)
                                        }
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            GlassChip(
                                                label = "Queue",
                                                selected = false,
                                                onClick = { bridge.queueForOfflinePeer(rec.deviceId, rec.displayName) },
                                            )
                                            GlassChip(
                                                label = "Manage",
                                                selected = false,
                                                onClick = { trustTargetDevice = rec },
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
            WashPanel(
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .pressable(onClick = { bridge.shareViaSystemOrCloud("Share Staged Files / Link") }, role = Role.Button),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlassIcon(tint = Candy.Sky, size = 40.dp) {
                        Icon(LucideIcons.Share2, contentDescription = null, modifier = Modifier.size(19.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("System Share Sheet", style = ClearType.item, color = c.ink)
                        Text(
                            text = "Export staged files or web link via Android Sharesheet",
                            style = ClearType.sub,
                            color = c.muted,
                        )
                    }
                }
            }
        }
    }

    noteTargetPeer?.let { target ->
        GlassDialog(onDismiss = { noteTargetPeer = null }) {
            Text("Send Note to ${target.displayName}", style = ClearType.card, color = c.ink)
            Spacer(Modifier.height(10.dp))
            GlassTextField(
                value = noteDraft,
                onValueChange = { noteDraft = it },
                placeholder = "Message or link",
                singleLine = false,
                maxLines = 5,
            )
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassPill(label = "Cancel", onClick = { noteTargetPeer = null }, modifier = Modifier.weight(1f))
                GlassPill(
                    label = "Send",
                    accent = Candy.Sky,
                    enabled = noteDraft.isNotBlank(),
                    onClick = {
                        bridge.sendTextToPeer(target, noteDraft)
                        noteTargetPeer = null
                        noteDraft = ""
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    trustTargetDevice?.let { target ->
        PeerTrustDialog(
            deviceId = target.deviceId,
            displayName = target.displayName,
            platform = target.platform,
            trustLevel = target.trustLevel,
            onSetTrust = { newLevel -> bridge.setPeerTrust(target.deviceId, newLevel) },
            onForget = { bridge.forgetPeer(target.deviceId) },
            onDismiss = { trustTargetDevice = null },
        )
    }
}
