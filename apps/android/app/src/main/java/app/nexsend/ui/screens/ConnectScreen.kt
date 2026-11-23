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
import androidx.compose.ui.platform.testTag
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
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.soft.FaceMood
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftFaceAvatar
import app.nexsend.ui.soft.SoftFileRow
import app.nexsend.ui.soft.SoftPastelTile
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftSectionHeader
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftSwitch
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import org.json.JSONObject
import java.security.SecureRandom

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    contentPadding: PaddingValues,
    onOpenQrSheet: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onOpenGroupSheet: () -> Unit,
    onManageSharedFiles: () -> Unit,
    onSendToPeer: (PeerUiModel) -> Unit,
) {
    val context = LocalContext.current
    val s = soft

    var pinInput by remember { mutableStateOf(state.largeFileLinkPassword) }
    var pinVisible by rememberSaveable { mutableStateOf(false) }
    var showWebSecurity by rememberSaveable { mutableStateOf(false) }
    var showHotspotDetails by rememberSaveable { mutableStateOf(state.hotspotActive) }
    var showOfflineSaved by rememberSaveable { mutableStateOf(true) }
    var manualEndpointInput by rememberSaveable { mutableStateOf("") }
    var editingWormhole by rememberSaveable { mutableStateOf(false) }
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
            showHotspotDetails = true
        } else {
            bridge.showToast("Hotspot permission denied — enable Nearby Wi-Fi / Location permission in Settings")
        }
    }

    LaunchedEffect(state.largeFileLinkPassword, state.largeFileLinkPasswordEnabled) {
        pinInput = if (state.largeFileLinkPasswordEnabled) state.largeFileLinkPassword else ""
    }
    LaunchedEffect(state.hotspotActive) {
        if (state.hotspotActive) showHotspotDetails = true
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

    val canRenderWebQr = NexSendAndroidBridge.isWebShareQrRenderable(
        browserShareRunning = state.browserShareRunning,
        browserShareUrl = state.browserShareUrl,
    )
    val webShareQrPayload = remember(state.browserShareUrl) {
        state.browserShareUrl.trim().trimEnd('/')
    }

    fun startOrStopHotspot() {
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
                showHotspotDetails = true
            } else {
                hotspotPermLauncher.launch(requiredPerm)
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1. Lavender Web Share Card (matches NexSend Soft reference)
        item(key = "webSharePortal") {
            val savedPin = state.browserSharePin.ifBlank { state.largeFileLinkPassword }
            val hasUnsavedPin = state.largeFileLinkPasswordEnabled && pinInput.trim() != savedPin
            val portalStatus = when {
                !state.browserShareRunning -> "Stopped"
                !canRenderWebQr -> "Loopback"
                state.browserShareHasApprovedVisitor -> "Awake"
                else -> "Live"
            }

            SoftRiseIn(index = 0) {
                SoftCard(
                    backgroundColor = SoftPalette.Lavender,
                    shape = RoundedCornerShape(32.dp),
                    contentPadding = PaddingValues(20.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Web Share", style = SoftType.tileTitle, color = SoftPalette.OnPastelInk)
                            Text(
                                text = "Anyone on your Wi-Fi · ${state.stagedItems.size} file(s)",
                                style = SoftType.meta.copy(fontSize = 13.sp),
                                color = SoftPalette.OnPastelSub,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (state.browserShareRunning && canRenderWebQr) SoftPalette.OnPastelInk
                                    else Color.White.copy(alpha = 0.65f),
                                    CircleShape,
                                )
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = portalStatus,
                                style = SoftType.pill,
                                color = if (state.browserShareRunning && canRenderWebQr) Color.White else SoftPalette.OnPastelInk,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Live URL White Pill
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White, RoundedCornerShape(18.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            LucideIcons.Globe,
                            contentDescription = null,
                            tint = SoftPalette.Indigo,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (canRenderWebQr) state.browserShareUrl else "Start server on Wi-Fi to get link",
                            style = SoftType.body.copy(fontWeight = FontWeight.Bold),
                            color = SoftPalette.OnPastelInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (canRenderWebQr) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(SoftPalette.Lavender.copy(alpha = 0.45f), CircleShape)
                                    .softPressable { bridge.copyTextToClipboard("NexSend Web Portal", state.browserShareUrl) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    LucideIcons.Copy,
                                    contentDescription = "Copy Web Share URL",
                                    tint = SoftPalette.OnPastelInk,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Clean Web Share URL QR Code (native pairing lives in Pair QR)
                    if (canRenderWebQr && webShareQrPayload.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .clip(RoundedCornerShape(22.dp))
                                .background(Color.White, RoundedCornerShape(22.dp))
                                .padding(14.dp),
                        ) {
                            RealQrCodeView(payload = webShareQrPayload, modifier = Modifier.size(180.dp))
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Scan with any phone camera or browser to open the Web Share portal. Use Pair QR / Show My QR for native device pairing.",
                            style = SoftType.meta,
                            color = SoftPalette.OnPastelSub,
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color.White.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                                .padding(14.dp),
                        ) {
                            Text(
                                text = if (!state.browserShareRunning) {
                                    "Web Share server is stopped. Tap Start Sharing below to generate a live QR code."
                                } else {
                                    "No active Wi-Fi or Hotspot IPv4 detected (127.0.0.1). Connect to Wi-Fi or start Hotspot below."
                                },
                                style = SoftType.meta.copy(fontSize = 13.sp),
                                color = SoftPalette.OnPastelInk,
                            )
                        }
                    }

                    if (state.browserLinkExpired) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Link expired or one-time download consumed. Update expiry in security options to refresh.",
                            style = SoftType.meta.copy(fontWeight = FontWeight.Bold),
                            color = SoftPalette.Bad,
                        )
                    }

                    Spacer(Modifier.height(14.dp))

                    // Quick Toggles Row (Require PIN + Approve Uploads) matching reference
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("PIN", style = SoftType.pill, color = SoftPalette.OnPastelInk)
                            SoftSwitch(
                                checked = state.largeFileLinkPasswordEnabled,
                                compact = true,
                                contentDesc = "Protect Web Share with PIN",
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
                                    if (enabled) showWebSecurity = true
                                },
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("Approve", style = SoftType.pill, color = SoftPalette.OnPastelInk)
                            SoftSwitch(
                                checked = state.browserShareRequireApproval,
                                compact = true,
                                contentDesc = "Require host approval for uploads",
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
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White, CircleShape)
                                .softPressable { showWebSecurity = !showWebSecurity }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = if (showWebSecurity) "Less" else "Options",
                                style = SoftType.pill,
                                color = SoftPalette.OnPastelInk,
                            )
                        }
                    }

                    // Expandable Web Access & Link Security Panel (Expiry, Visitor Approval, PIN Editor)
                    AnimatedVisibility(visible = showWebSecurity) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color.White.copy(alpha = 0.72f), RoundedCornerShape(20.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("Link expiry", style = SoftType.pill, color = SoftPalette.OnPastelInk)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                expiryChoices.forEach { (value, label) ->
                                    val sel = currentExpiry.equals(value, ignoreCase = true)
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (sel) SoftPalette.OnPastelInk else Color.White, CircleShape)
                                            .softPressable {
                                                val cmd = JSONObject().apply {
                                                    put("command", "set_large_file_link_options")
                                                    put("expiry", value)
                                                    put("password_enabled", state.largeFileLinkPasswordEnabled)
                                                    put("password", pinInput.trim())
                                                }
                                                bridge.dispatchCommand(cmd.toString(), "Web link expiry set to $label")
                                            }
                                            .padding(horizontal = 12.dp, vertical = 7.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            style = SoftType.pill,
                                            color = if (sel) Color.White else SoftPalette.OnPastelInk,
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Approve first browser open",
                                        style = SoftType.body.copy(fontWeight = FontWeight.Bold),
                                        color = SoftPalette.OnPastelInk,
                                    )
                                    Text(
                                        "Keeps device awake once approved until stopped",
                                        style = SoftType.meta,
                                        color = SoftPalette.OnPastelSub,
                                    )
                                }
                                SoftSwitch(
                                    checked = state.browserShareRequireVisitorApproval,
                                    compact = true,
                                    contentDesc = "Require host approval on first browser open",
                                    onCheckedChange = { bridge.setBrowserShareRequireVisitorApproval(it) },
                                )
                            }

                            if (state.largeFileLinkPasswordEnabled) {
                                SoftTextField(
                                    value = pinInput,
                                    onValueChange = { pinInput = it.take(32) },
                                    placeholder = "Web Share PIN (4+ chars)",
                                    backgroundColor = Color.White,
                                    visualTransformation = if (pinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailing = {
                                        SoftPill(
                                            text = if (pinVisible) "Hide" else "Show",
                                            tone = SoftPillTone.Canvas,
                                            onClick = { pinVisible = !pinVisible },
                                        )
                                    },
                                )
                                if (hasUnsavedPin) {
                                    Text("Unsaved PIN — tap Apply PIN", style = SoftType.meta, color = SoftPalette.Orange)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SoftButton(
                                        label = if (hasUnsavedPin) "Apply PIN *" else "Apply PIN",
                                        variant = SoftButtonVariant.OnPastelInk,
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
                                        SoftButton(
                                            label = "Copy PIN",
                                            leadingIcon = LucideIcons.Copy,
                                            variant = SoftButtonVariant.OnPastelWhite,
                                            onClick = { bridge.copyTextToClipboard("Web Share PIN", savedPin, isSensitive = true) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Primary Web Share Action Buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SoftButton(
                            label = if (state.browserShareRunning) "Stop Sharing" else "Start Sharing",
                            variant = SoftButtonVariant.OnPastelInk,
                            onClick = { bridge.setBrowserShareStatus(!state.browserShareRunning) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("connect_web_toggle_btn"),
                        )
                        SoftButton(
                            label = "Manage Files",
                            variant = SoftButtonVariant.OnPastelWhite,
                            onClick = onManageSharedFiles,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    if (canRenderWebQr) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SoftButton(
                                label = "Open Link",
                                leadingIcon = LucideIcons.ExternalLink,
                                variant = SoftButtonVariant.OnPastelWhite,
                                onClick = { bridge.openUrlInBrowser(state.browserShareUrl) },
                                modifier = Modifier.weight(1f),
                            )
                            if (state.browserShareSlugUrl.isNotBlank()) {
                                SoftButton(
                                    label = "Copy /s/ Link",
                                    leadingIcon = LucideIcons.Link2,
                                    variant = SoftButtonVariant.OnPastelWhite,
                                    onClick = {
                                        bridge.copyTextToClipboard(
                                            label = "Capability Share Link",
                                            text = state.browserShareSlugUrl,
                                            isSensitive = true,
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Dark Wormhole Card with Yellow #FDBA2D Code (matches NexSend Soft reference)
        item(key = "wormholeRelay") {
            SoftRiseIn(index = 2) {
                SoftCard(
                    backgroundColor = s.darkCard,
                    shape = RoundedCornerShape(30.dp),
                    contentPadding = PaddingValues(20.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Wormhole · Cross-network",
                            style = SoftType.meta.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                            color = Color.White.copy(alpha = 0.72f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.14f), CircleShape)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = if (state.enableInternetRelayOptIn) "Opt-In · E2EE" else "E2EE",
                                style = SoftType.pill,
                                color = SoftPalette.Mint,
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    if (editingWormhole) {
                        SoftTextField(
                            value = wormholeCodeInput,
                            onValueChange = { wormholeCodeInput = it.take(40) },
                            placeholder = "e.g. 482-nexus-91",
                            trailing = {
                                SoftPill(
                                    text = "Done",
                                    tone = SoftPillTone.SoftOrange,
                                    onClick = { editingWormhole = false },
                                )
                            },
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .softPressable { editingWormhole = true },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = wormholeCodeInput.ifBlank { "Tap to enter code" },
                                style = SoftType.wormholeCode,
                                color = SoftPalette.Yellow,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                LucideIcons.Pencil,
                                contentDescription = "Edit wormhole code",
                                tint = Color.White.copy(alpha = 0.65f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    Text(
                        text = if (state.relayServerUrl.isNotBlank()) {
                            "Relay: ${state.relayServerUrl} · End-to-end encrypted"
                        } else {
                            "Send across 5G or different Wi-Fi. Tap code to type a sender's code."
                        },
                        style = SoftType.meta,
                        color = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.padding(top = 6.dp),
                    )

                    Spacer(Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftButton(
                            label = "Copy Code",
                            leadingIcon = LucideIcons.Copy,
                            variant = SoftButtonVariant.Yellow,
                            enabled = wormholeCodeInput.isNotBlank(),
                            onClick = {
                                bridge.copyTextToClipboard("Wormhole Code", wormholeCodeInput, isSensitive = true)
                            },
                            modifier = Modifier.weight(1f),
                        )
                        SoftButton(
                            label = "New Code",
                            variant = SoftButtonVariant.Glass,
                            onClick = {
                                wormholeCodeInput = NexSendAndroidBridge.generateWormholeCode()
                                editingWormhole = false
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Spacer(Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftButton(
                            label = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send Staged",
                            variant = SoftButtonVariant.Primary,
                            enabled = wormholeCodeInput.isNotBlank(),
                            onClick = { bridge.sendStagedViaWormhole(wormholeCodeInput) },
                            modifier = Modifier.weight(1f),
                        )
                        SoftButton(
                            label = "Receive",
                            variant = SoftButtonVariant.Glass,
                            enabled = wormholeCodeInput.isNotBlank(),
                            onClick = { bridge.receiveViaWormhole(wormholeCodeInput) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // 4. Two Pastel Tiles: Hotspot (Butter) + Room (Mint)
        item(key = "hotspotAndRoomTiles") {
            val otherRoomPeersCount = state.nearbyPeers.count { p ->
                p.deviceId != state.deviceId && state.roomMembers.any { m -> m.deviceId == p.deviceId }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SoftPastelTile(
                    title = "Hotspot",
                    subtitle = when {
                        state.isStartingHotspot -> "Starting AP..."
                        state.hotspotActive -> state.hotspotSsid.ifBlank { "Active" }
                        else -> "Direct Wi-Fi"
                    },
                    backgroundColor = SoftPalette.Butter,
                    height = 136.dp,
                    onClick = {
                        if (state.hotspotActive) {
                            showHotspotDetails = !showHotspotDetails
                        } else {
                            startOrStopHotspot()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                SoftPastelTile(
                    title = "Room",
                    subtitle = state.activeRoomCode?.let { "#$it · $otherRoomPeersCount peer(s)" } ?: "Group broadcast",
                    backgroundColor = SoftPalette.Mint,
                    height = 136.dp,
                    onClick = onOpenGroupSheet,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Expandable Guided Direct Hotspot Panel when active or toggled
        if (showHotspotDetails || state.hotspotActive || state.isStartingHotspot) {
            item(key = "hotspotDetails") {
                val liveWifiQr = if (state.hotspotActive && state.hotspotSsid.isNotBlank()) {
                    state.hotspotWifiQr.ifBlank {
                        RealAndroidHardwareAdapter.formatWifiQrString(state.hotspotSsid, state.hotspotPass)
                    }
                } else ""

                SoftCard(shape = RoundedCornerShape(26.dp), contentPadding = PaddingValues(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Guided Direct Hotspot", style = SoftType.sectionTitle, color = s.ink)
                            Text(
                                text = when {
                                    state.isStartingHotspot -> "Starting Local-Only Hotspot..."
                                    state.hotspotActive -> "SSID: ${state.hotspotSsid}"
                                    else -> "Phone-hosted Wi-Fi AP without a router"
                                },
                                style = SoftType.meta,
                                color = s.ink2,
                            )
                        }
                        if (state.isStartingHotspot) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = s.orange)
                        } else {
                            SoftButton(
                                label = if (state.hotspotActive) "Stop" else "Start",
                                variant = if (state.hotspotActive) SoftButtonVariant.Danger else SoftButtonVariant.Primary,
                                onClick = ::startOrStopHotspot,
                            )
                        }
                    }

                    if (state.hotspotActive && state.hotspotSsid.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        if (liveWifiQr.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color.White, RoundedCornerShape(18.dp))
                                    .border(1.dp, s.line, RoundedCornerShape(18.dp))
                                    .padding(12.dp),
                            ) {
                                RealQrCodeView(payload = liveWifiQr, modifier = Modifier.size(144.dp))
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        if (state.hotspotPass.isNotBlank()) {
                            Text("Passphrase: ${state.hotspotPass}", style = SoftType.body, color = s.ink)
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SoftButton(
                                label = "Copy SSID",
                                variant = SoftButtonVariant.Soft,
                                onClick = { bridge.copyTextToClipboard("Hotspot SSID", state.hotspotSsid) },
                                modifier = Modifier.weight(1f),
                            )
                            if (state.hotspotPass.isNotBlank()) {
                                SoftButton(
                                    label = "Copy Key",
                                    variant = SoftButtonVariant.Ink,
                                    onClick = { bridge.copyTextToClipboard("Hotspot Key", state.hotspotPass, isSensitive = true) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Active Room Copy Shortcut
        state.activeRoomCode?.let { roomCode ->
            item(key = "activeRoomStrip") {
                SoftCard(shape = RoundedCornerShape(22.dp), contentPadding = PaddingValues(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Active Room #$roomCode", style = SoftType.itemTitle, color = s.ink)
                            Text("Share room code with peers on Wi-Fi", style = SoftType.meta, color = s.ink2)
                        }
                        SoftButton(
                            label = "Copy",
                            leadingIcon = LucideIcons.Copy,
                            variant = SoftButtonVariant.Ink,
                            onClick = { bridge.copyTextToClipboard("NexSend Room Code", roomCode) },
                        )
                    }
                }
            }
        }

        // 5. Manual Connect Pill Field (matches NexSend Soft reference)
        item(key = "manualConnect") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftSectionHeader(title = "Manual connect")
                SoftTextField(
                    value = manualEndpointInput,
                    onValueChange = { manualEndpointInput = it.take(128) },
                    placeholder = "192.168.0.x or a pairing code",
                    shape = RoundedCornerShape(28.dp),
                    trailing = {
                        SoftCircleButton(
                            icon = LucideIcons.ArrowUpRight,
                            contentDescription = "Connect manually",
                            backgroundColor = s.orange,
                            iconTint = Color.White,
                            size = 40.dp,
                            onClick = {
                                val trimmed = manualEndpointInput.trim()
                                if (trimmed.isEmpty()) {
                                    onOpenLanConfig()
                                } else {
                                    bridge.connectScannedQrPayload(trimmed)
                                    manualEndpointInput = ""
                                }
                            },
                            modifier = Modifier.testTag("connect_manual_go_btn"),
                        )
                    },
                )
            }
        }

        // 6. Nearby & Connected Devices
        item(key = "endpointsHeader") {
            SoftSectionHeader(
                title = "Nearby & connected (${state.nearbyPeers.size})",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SoftPill(
                            text = "Scan QR",
                            tone = SoftPillTone.Ink,
                            onClick = onOpenQrSheet,
                        )
                        SoftPill(
                            text = if (state.isScanning) "Scanning" else "Rescan",
                            tone = SoftPillTone.Ghost,
                            onClick = { if (!state.isScanning) bridge.scanNetwork() },
                        )
                    }
                },
            )
        }

        if (sortedNearbyPeers.isEmpty()) {
            item(key = "emptyEndpoints") {
                SoftEmptyState(
                    icon = LucideIcons.Smartphone,
                    title = "No online peers discovered",
                    subtitle = "Scan a peer's QR code, enter an IP or pairing code above, or tap Rescan.",
                    iconBg = SoftPalette.Peach,
                    iconTint = SoftPalette.Orange,
                )
            }
        } else {
            val colors = listOf(SoftPalette.Lavender, SoftPalette.Mint, SoftPalette.Peach, SoftPalette.Butter)
            val moods = listOf(FaceMood.Smile, FaceMood.Wink, FaceMood.Grin, FaceMood.Calm)
            itemsIndexed(sortedNearbyPeers, key = { _, peer -> "online-${peer.deviceId}" }) { idx, peer ->
                val isTrusted = peer.trustLevel.equals("Trusted", ignoreCase = true) ||
                    peer.trustLevel.equals("Paired", ignoreCase = true)
                val isMyDevice = peer.trustLevel.equals("MyDevice", ignoreCase = true)
                val isBlocked = peer.trustLevel.equals("Blocked", ignoreCase = true)
                val statusLabel = when {
                    isMyDevice -> "My Device"
                    isTrusted -> "Paired"
                    isBlocked -> "Blocked"
                    else -> "Nearby"
                }
                val statusTone = when {
                    isMyDevice -> SoftPillTone.Ok
                    isTrusted -> SoftPillTone.SoftOrange
                    isBlocked -> SoftPillTone.Bad
                    else -> SoftPillTone.Canvas
                }

                SoftCard(shape = RoundedCornerShape(24.dp), contentPadding = PaddingValues(15.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SoftFaceAvatar(
                            backgroundColor = colors[idx % colors.size],
                            mood = moods[idx % moods.size],
                            size = 42.dp,
                        )
                        Column(Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = peer.displayName,
                                    style = SoftType.itemTitle,
                                    color = s.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                SoftPill(text = statusLabel, tone = statusTone)
                                if (peer.protocolKind != "NexSend") {
                                    SoftPill(text = peer.protocolKind, tone = SoftPillTone.Canvas)
                                }
                            }
                            Text(
                                text = "${peer.platform} · ${peer.ipPort} · ${peer.transportLabel}",
                                style = SoftType.meta,
                                color = s.ink2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SoftCircleButton(
                            icon = LucideIcons.Star,
                            contentDescription = "Favorite ${peer.displayName}",
                            onClick = { bridge.setPeerFavorite(peer.deviceId, !peer.isFavorite) },
                            size = 36.dp,
                            backgroundColor = if (peer.isFavorite) SoftPalette.Butter else s.canvas,
                            iconTint = if (peer.isFavorite) SoftPalette.OnPastelInk else s.ink2,
                            iconSize = 16.dp,
                        )
                        SoftCircleButton(
                            icon = LucideIcons.Pencil,
                            contentDescription = "Send note to ${peer.displayName}",
                            onClick = {
                                noteTargetPeer = peer
                                noteDraft = ""
                            },
                            size = 36.dp,
                            backgroundColor = s.canvas,
                            iconSize = 16.dp,
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftButton(
                            label = if (state.stagedItems.isNotEmpty()) "Send (${state.stagedItems.size})" else "Send",
                            leadingIcon = LucideIcons.Send,
                            variant = SoftButtonVariant.Primary,
                            onClick = { onSendToPeer(peer) },
                        )
                        if (!isMyDevice && !isBlocked) {
                            SoftChip(
                                label = "Mark as My Device",
                                selected = false,
                                onClick = { bridge.setPeerTrust(peer.deviceId, "MyDevice") },
                            )
                        }
                        SoftChip(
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

        // 7. Saved Offline Peers
        if (offlineSavedPeers.isNotEmpty()) {
            item(key = "offlineSaved") {
                SoftCard(shape = RoundedCornerShape(24.dp), contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Saved devices · Offline (${offlineSavedPeers.size})",
                            style = SoftType.itemTitle,
                            color = s.ink,
                        )
                        SoftPill(
                            text = if (showOfflineSaved) "Hide" else "Show",
                            tone = SoftPillTone.Canvas,
                            onClick = { showOfflineSaved = !showOfflineSaved },
                        )
                    }
                    AnimatedVisibility(visible = showOfflineSaved) {
                        Column(
                            modifier = Modifier.padding(top = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            offlineSavedPeers.forEach { rec ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(s.canvas, RoundedCornerShape(16.dp))
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(rec.displayName, style = SoftType.itemTitle, color = s.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${rec.platform} · ${rec.trustLevel}", style = SoftType.meta, color = s.ink2)
                                    }
                                    SoftPill(
                                        text = "Queue",
                                        tone = SoftPillTone.Ink,
                                        onClick = { bridge.queueForOfflinePeer(rec.deviceId, rec.displayName) },
                                    )
                                    SoftPill(
                                        text = "Manage",
                                        tone = SoftPillTone.Ghost,
                                        onClick = { trustTargetDevice = rec },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 8. System Share Sheet Bridge
        item(key = "shareBridge") {
            SoftFileRow(
                title = "System Share Sheet",
                meta = "Export staged files or web link via Android Sharesheet",
                onClick = { bridge.shareViaSystemOrCloud("Share Staged Files / Link") },
                leading = {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(SoftPalette.Sky, RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(LucideIcons.Share2, contentDescription = null, tint = SoftPalette.Cobalt, modifier = Modifier.size(20.dp))
                    }
                },
                trailing = {
                    Icon(LucideIcons.ChevronRight, contentDescription = null, tint = s.ink3, modifier = Modifier.size(18.dp))
                },
            )
        }
    }

    noteTargetPeer?.let { target ->
        SoftSheetContainer(
            onDismiss = { noteTargetPeer = null },
            title = "Send note to ${target.displayName}",
        ) {
            SoftTextField(
                value = noteDraft,
                onValueChange = { noteDraft = it },
                placeholder = "Type a message or link...",
                singleLine = false,
                minLines = 3,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SoftButton(
                    label = "Cancel",
                    variant = SoftButtonVariant.Soft,
                    onClick = { noteTargetPeer = null },
                    modifier = Modifier.weight(1f),
                )
                SoftButton(
                    label = "Send",
                    variant = SoftButtonVariant.Primary,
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
