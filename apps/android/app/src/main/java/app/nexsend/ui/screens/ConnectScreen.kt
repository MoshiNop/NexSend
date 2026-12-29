package app.nexsend.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.TrustedDeviceUiModel
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.art.ConnectWay
import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.art.PaperObject
import app.nexsend.ui.art.WayPicture
import app.nexsend.ui.art.WebLinkFlight
import app.nexsend.ui.art.landing
import app.nexsend.ui.art.rememberSceneryListState
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.components.countOf
import app.nexsend.ui.components.trustLabel
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.soft.SoftAnimatedItem
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftFileRow
import app.nexsend.ui.soft.SoftFitText
import app.nexsend.ui.soft.SoftLabel
import app.nexsend.ui.soft.SoftPastelTile
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftScreenTitle
import app.nexsend.ui.soft.SoftSectionHeader
import app.nexsend.ui.soft.SoftSegmentedControl
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftSwitch
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import java.security.SecureRandom
import org.json.JSONObject

/** The two pages of the Connect screen. */
const val CONNECT_WEB_LINK = 0
const val CONNECT_DEVICES = 1

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    contentPadding: PaddingValues,
    section: Int,
    onSectionChange: (Int) -> Unit,
    onScanQr: () -> Unit,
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
        "unlimited" to "No limit",
        "one-time" to "One download",
        "1h" to "1 hour",
        "24h" to "24 hours",
        "7d" to "7 days",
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
        state = rememberSceneryListState(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "title") {
            SoftRiseIn(index = 0) {
                SoftScreenTitle(title = "Connect")
            }
        }

        item(key = "sections") {
            SoftSegmentedControl(
                options = listOf("Web link", "Devices"),
                selectedIndex = section,
                onSelect = onSectionChange,
                modifier = Modifier.testTag("connect_section_control"),
            )
        }

        if (section == CONNECT_WEB_LINK) {
            // 1. Web Share card
            item(key = "webSharePortal") {
                val savedPin = state.browserSharePin.ifBlank { state.largeFileLinkPassword }
                val hasUnsavedPin = state.largeFileLinkPasswordEnabled && pinInput.trim() != savedPin
                val portalStatus = when {
                    !state.browserShareRunning -> "Off"
                    !canRenderWebQr -> "No network"
                    state.browserShareHasApprovedVisitor -> "In use"
                    else -> "On"
                }

                SoftRiseIn(index = 0) {
                    val portalLive = state.browserShareRunning && canRenderWebQr
                    // Panels inside the tinted card: the card color, let through a little.
                    val inset = s.card.copy(alpha = if (s.isDark) 0.38f else 0.66f)
                    SoftCard(
                        backgroundColor = s.accentSoft,
                        shape = RoundedCornerShape(28.dp),
                        contentPadding = PaddingValues(20.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Web link", style = SoftType.tileTitle, color = s.onAccentSoft)
                                Text(
                                    text = "Any browser on this network · ${countOf(state.stagedItems.size, "file")}",
                                    style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp),
                                    color = s.onAccentSoft.copy(alpha = 0.76f),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .clip(CircleShape)
                                    .background(if (portalLive) s.accent else inset, CircleShape)
                                    .padding(horizontal = 11.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (portalLive) {
                                    Box(
                                        Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(SoftPalette.OnlineDot, CircleShape),
                                    )
                                }
                                Text(
                                    text = portalStatus.uppercase(),
                                    style = SoftType.pill,
                                    color = if (portalLive) s.onAccent else s.onAccentSoft,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        // The address is shown whole: it wraps instead of being cut.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(s.card, RoundedCornerShape(16.dp))
                                .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                LucideIcons.Globe,
                                contentDescription = null,
                                tint = s.accentText,
                                modifier = Modifier.size(18.dp),
                            )
                            SoftFitText(
                                text = when {
                                    canRenderWebQr -> state.browserShareUrl
                                    state.browserShareRunning -> "Join a Wi-Fi network or start a hotspot to get a link"
                                    else -> "The link appears here when you turn it on"
                                },
                                style = SoftType.body.copy(
                                    fontSize = 14.sp,
                                    lineHeight = 19.sp,
                                    fontWeight = FontWeight.Medium,
                                    lineBreak = LineBreak.Simple,
                                ),
                                color = s.ink,
                                minScale = 0.8f,
                                fallbackLines = 3,
                                textAlign = TextAlign.Start,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 6.dp),
                            )
                            if (canRenderWebQr) {
                                SoftCircleButton(
                                    icon = LucideIcons.Copy,
                                    contentDescription = "Copy web link",
                                    onClick = { bridge.copyTextToClipboard("Web link", state.browserShareUrl) },
                                    size = 40.dp,
                                    backgroundColor = s.accentSoft,
                                    iconTint = s.onAccentSoft,
                                    iconSize = 17.dp,
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        // Clean Web Share URL QR Code (native pairing lives in Pair QR)
                        if (canRenderWebQr && webShareQrPayload.isNotBlank()) {
                            WebLinkFlight(live = true, name = state.alias.ifBlank { "NexSend" })
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(Color.White, RoundedCornerShape(22.dp))
                                    .padding(14.dp),
                            ) {
                                RealQrCodeView(payload = webShareQrPayload, modifier = Modifier.size(180.dp))
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "Scan with any phone camera, or type the address in a browser. No app needed.",
                                style = SoftType.meta.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                                color = s.onAccentSoft.copy(alpha = 0.76f),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            WebLinkFlight(
                                live = false,
                                name = state.alias.ifBlank { "NexSend" },
                                modifier = Modifier.padding(bottom = 10.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(inset, RoundedCornerShape(16.dp))
                                    .padding(14.dp),
                            ) {
                                Text(
                                    text = if (!state.browserShareRunning) {
                                        "Turn on the link, and anyone on this network can download your files in a browser and send you theirs. No app needed."
                                    } else {
                                        "This phone is not on a network. Connect to Wi-Fi, or start a hotspot under Devices."
                                    },
                                    style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp),
                                    color = s.onAccentSoft,
                                )
                            }
                        }

                        if (state.browserLinkExpired) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "This link has expired. Choose a new time under Options to get a fresh one.",
                                style = SoftType.meta.copy(fontWeight = FontWeight.Medium),
                                color = soft.bad,
                            )
                        }

                        Spacer(Modifier.height(14.dp))

                        // Access switches: one labelled row each, then the row that opens the rest.
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(inset, RoundedCornerShape(16.dp)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    "Ask for a PIN",
                                    style = SoftType.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = s.onAccentSoft,
                                    modifier = Modifier.weight(1f),
                                )
                                SoftSwitch(
                                    checked = state.largeFileLinkPasswordEnabled,
                                    compact = true,
                                    contentDesc = "Ask web link visitors for a PIN",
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
                                            if (enabled) "Web link asks for a PIN" else "Web link opens without a PIN",
                                        )
                                        if (enabled) showWebSecurity = true
                                    },
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                                    .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    "Ask me before I get files",
                                    style = SoftType.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = s.onAccentSoft,
                                    modifier = Modifier.weight(1f),
                                )
                                SoftSwitch(
                                    checked = state.browserShareRequireApproval,
                                    compact = true,
                                    contentDesc = "Ask before a browser sends files to this phone",
                                    onCheckedChange = { require ->
                                        val cmd = JSONObject().apply {
                                            put("command", "set_browser_share_require_approval")
                                            put("require_approval", require)
                                        }
                                        bridge.dispatchCommand(
                                            cmd.toString(),
                                            if (require) "You approve files from the web link" else "Files from the web link are saved without asking",
                                        )
                                    },
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .softPressable(pressedScale = 0.99f) { showWebSecurity = !showWebSecurity }
                                    .semantics { role = Role.Button }
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = if (showWebSecurity) "Less" else "Options",
                                    style = SoftType.body.copy(fontWeight = FontWeight.Medium),
                                    color = s.accentText,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = if (showWebSecurity) LucideIcons.ChevronUp else LucideIcons.ChevronDown,
                                    contentDescription = null,
                                    tint = s.accentText,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        // Expandable Web Access & Link Security Panel (Expiry, Visitor Approval, PIN Editor)
                        AnimatedVisibility(visible = showWebSecurity) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(s.card, RoundedCornerShape(16.dp))
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                SoftLabel("Link works for", caps = false)
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    expiryChoices.forEach { (value, label) ->
                                        SoftChip(
                                            label = label,
                                            selected = currentExpiry.equals(value, ignoreCase = true),
                                            onClick = {
                                                val cmd = JSONObject().apply {
                                                    put("command", "set_large_file_link_options")
                                                    put("expiry", value)
                                                    put("password_enabled", state.largeFileLinkPasswordEnabled)
                                                    put("password", pinInput.trim())
                                                }
                                                bridge.dispatchCommand(cmd.toString(), "Web link works for: $label")
                                            },
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "Ask me before a new visitor gets in",
                                            style = SoftType.body.copy(fontWeight = FontWeight.Medium),
                                            color = soft.ink,
                                        )
                                        Text(
                                            "The phone stays awake while a visitor is in",
                                            style = SoftType.meta,
                                            color = soft.ink2,
                                        )
                                    }
                                    SoftSwitch(
                                        checked = state.browserShareRequireVisitorApproval,
                                        compact = true,
                                        contentDesc = "Ask before a new visitor opens the web link",
                                        onCheckedChange = { bridge.setBrowserShareRequireVisitorApproval(it) },
                                    )
                                }

                                if (state.largeFileLinkPasswordEnabled) {
                                    SoftTextField(
                                        value = pinInput,
                                        onValueChange = { pinInput = it.take(32) },
                                        placeholder = "PIN, at least 4 characters",
                                        backgroundColor = s.canvas,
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
                                        Text("Not saved yet", style = SoftType.meta, color = soft.accentText)
                                    }
                                    SoftButtonRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        spacing = 8.dp,
                                    ) {
                                        SoftButton(
                                            label = "Save PIN",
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
                                                    bridge.dispatchCommand(cmd.toString(), "Web link PIN saved")
                                                }
                                            },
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
                        SoftButtonRow(
                            modifier = Modifier.fillMaxWidth(),
                            spacing = 10.dp,
                        ) {
                            // While the link is on, giving it to someone is what the page is for.
                            if (canRenderWebQr) {
                                SoftButton(
                                    label = "Copy link",
                                    leadingIcon = LucideIcons.Copy,
                                    variant = SoftButtonVariant.OnPastelInk,
                                    onClick = { bridge.copyTextToClipboard("Web link", state.browserShareUrl) },
                                    modifier = Modifier.testTag("connect_web_copy_btn"),
                                )
                            } else {
                                WebLinkSwitchButton(state, bridge, SoftButtonVariant.OnPastelInk)
                            }
                            SoftButton(
                                label = "Choose files",
                                variant = SoftButtonVariant.OnPastelWhite,
                                onClick = onManageSharedFiles,
                            )
                        }

                        if (canRenderWebQr) {
                            Spacer(Modifier.height(8.dp))
                            SoftButtonRow(
                                modifier = Modifier.fillMaxWidth(),
                                spacing = 8.dp,
                            ) {
                                SoftButton(
                                    label = "Open",
                                    leadingIcon = LucideIcons.ExternalLink,
                                    variant = SoftButtonVariant.OnPastelWhite,
                                    onClick = { bridge.openUrlInBrowser(state.browserShareUrl) },
                                )
                                WebLinkSwitchButton(state, bridge, SoftButtonVariant.OnPastelWhite)
                            }
                            if (state.browserShareSlugUrl.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                SoftButton(
                                    label = "Copy link that expires",
                                    leadingIcon = LucideIcons.Link2,
                                    variant = SoftButtonVariant.OnPastelWhite,
                                    onClick = {
                                        bridge.copyTextToClipboard(
                                            label = "Link that expires",
                                            text = state.browserShareSlugUrl,
                                            isSensitive = true,
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }

            // 8. System Share Sheet Bridge
            item(key = "shareBridge") {
                SoftFileRow(
                    title = "Share with another app",
                    meta = "Send the files or the link through Android sharing",
                    onClick = { bridge.shareViaSystemOrCloud("Share files or link") },
                    leading = {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(soft.sky, RoundedCornerShape(16.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(LucideIcons.Share2, contentDescription = null, tint = soft.skyInk, modifier = Modifier.size(20.dp))
                        }
                    },
                    trailing = {
                        Icon(LucideIcons.ChevronRight, contentDescription = null, tint = s.ink3, modifier = Modifier.size(18.dp))
                    },
                )
            }
        } else {
            item(key = "pairButtons") {
                SoftButtonRow(modifier = Modifier.fillMaxWidth(), spacing = 10.dp) {
                    SoftButton(
                        label = "Scan QR",
                        leadingIcon = LucideIcons.QrCode,
                        variant = SoftButtonVariant.Primary,
                        onClick = onScanQr,
                    )
                    SoftButton(
                        label = "Show my code",
                        variant = SoftButtonVariant.Soft,
                        onClick = onOpenQrSheet,
                    )
                }
            }

            // 6. Nearby & Connected Devices
            item(key = "endpointsHeader") {
                SoftSectionHeader(
                    title = "Nearby devices",
                    trailing = {
                        SoftPill(
                            text = if (state.isScanning) "Searching" else "Search again",
                            tone = SoftPillTone.Ghost,
                            onClick = { if (!state.isScanning) bridge.scanNetwork() },
                        )
                    },
                )
            }

            if (sortedNearbyPeers.isEmpty()) {
                item(key = "emptyEndpoints") {
                    SoftEmptyState(
                        picture = PaperObject.Devices,
                        title = "No devices found yet",
                        subtitle = "Open NexSend on the other device, on the same Wi-Fi. Or pair the two with a QR code.",
                    )
                }
            } else {
                itemsIndexed(sortedNearbyPeers, key = { _, peer -> "online-${peer.deviceId}" }) { _, peer ->
                    SoftAnimatedItem {
                        SoftCard(contentPadding = PaddingValues(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                DevicePicture(peer.platform, peer.displayName, size = 50.dp, form = peer.formFactor)
                                // The name keeps the full width; its status labels sit on their own line.
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = peer.displayName,
                                        style = SoftType.itemTitle,
                                        color = s.ink,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = listOfNotNull(
                                            peer.platform,
                                            when (peer.protocolKind) {
                                                "NexSend" -> null
                                                "QuickShare" -> "Quick Share"
                                                else -> peer.protocolKind
                                            },
                                            peer.transportLabel.takeIf { it.isNotBlank() },
                                        ).joinToString(" · "),
                                        style = SoftType.meta.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                                        color = s.ink2,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }

                            Spacer(Modifier.height(10.dp))

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (trustLabel(peer.trustLevel) != "Blocked") {
                                    SoftPill(
                                        text = if (state.stagedItems.isNotEmpty()) "Send ${countOf(state.stagedItems.size, "file")}" else "Send",
                                        tone = SoftPillTone.Ink,
                                        onClick = { onSendToPeer(peer) },
                                        modifier = Modifier.heightIn(min = 40.dp),
                                    )
                                }
                                SoftChip(
                                    label = trustLabel(peer.trustLevel),
                                    leadingIcon = LucideIcons.ChevronDown,
                                    selected = false,
                                    onClick = {
                                        trustTargetDevice = TrustedDeviceUiModel(
                                            deviceId = peer.deviceId,
                                            displayName = peer.displayName,
                                            deviceModel = peer.ipPort,
                                            platform = peer.platform,
                                            trustLevel = peer.trustLevel,
                                            isFavorite = peer.isFavorite,
                                            lastSeenUnixMs = 0L,
                                        )
                                    },
                                )
                                // Icon actions sit with the others, so the name above keeps the card's width.
                                SoftCircleButton(
                                    icon = LucideIcons.Star,
                                    contentDescription = if (peer.isFavorite) {
                                        "Remove ${peer.displayName} from favorites"
                                    } else {
                                        "Favorite ${peer.displayName}"
                                    },
                                    onClick = { bridge.setPeerFavorite(peer.deviceId, !peer.isFavorite) },
                                    size = 40.dp,
                                    backgroundColor = if (peer.isFavorite) s.warnSoft else s.canvas,
                                    iconTint = if (peer.isFavorite) s.warn else s.ink2,
                                    iconSize = 17.dp,
                                )
                                SoftCircleButton(
                                    icon = LucideIcons.Pencil,
                                    contentDescription = "Send text to ${peer.displayName}",
                                    onClick = {
                                        noteTargetPeer = peer
                                        noteDraft = ""
                                    },
                                    size = 40.dp,
                                    backgroundColor = s.canvas,
                                    iconTint = s.ink2,
                                    iconSize = 17.dp,
                                )
                            }
                        }
                    }
                }
            }

            // 7. Saved Offline Peers
            if (offlineSavedPeers.isNotEmpty()) {
                item(key = "offlineSaved") {
                    SoftCard(contentPadding = PaddingValues(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Paired, away now (${offlineSavedPeers.size})",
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
                                    // Name first at full width; the two actions wrap beneath it.
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(s.canvas, RoundedCornerShape(16.dp))
                                            .padding(14.dp),
                                    ) {
                                        Text(
                                            text = rec.displayName,
                                            style = SoftType.itemTitle,
                                            color = s.ink,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${rec.platform} · ${trustLabel(rec.trustLevel)}",
                                            style = SoftType.meta.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                                            color = s.ink2,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                        FlowRow(
                                            modifier = Modifier.padding(top = 10.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            SoftPill(
                                                text = "Send later",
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
            }

            // 5. Manual Connect Pill Field (matches NexSend Soft reference)
            item(key = "manualConnect") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SoftSectionHeader(title = "Add by code or address")
                    SoftTextField(
                        value = manualEndpointInput,
                        onValueChange = { manualEndpointInput = it.take(128) },
                        placeholder = "Pair code or IP address",
                        shape = RoundedCornerShape(28.dp),
                        trailing = {
                            SoftCircleButton(
                                icon = LucideIcons.ArrowUpRight,
                                contentDescription = "Connect",
                                backgroundColor = s.accent,
                                iconTint = s.onAccent,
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

            // 4. Two Pastel Tiles: Hotspot (Butter) + Room (Mint)
            item(key = "hotspotAndRoomTiles") {
                val otherRoomPeersCount = state.nearbyPeers.count { p ->
                    p.deviceId != state.deviceId && state.roomMembers.any { m -> m.deviceId == p.deviceId }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SoftPastelTile(
                        title = "Hotspot",
                        subtitle = when {
                            state.isStartingHotspot -> "Starting..."
                            state.hotspotActive -> state.hotspotSsid.ifBlank { "Active" }
                            else -> "No Wi-Fi around? Make one."
                        },
                        backgroundColor = if (state.hotspotActive) soft.accentSoft else soft.card,
                        picture = { WayPicture(ConnectWay.Hotspot, Modifier.landing(0), 46.dp) },
                        height = 128.dp,
                        onClick = {
                            if (state.hotspotActive) {
                                showHotspotDetails = !showHotspotDetails
                            } else {
                                startOrStopHotspot()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    SoftPastelTile(
                        title = "Room",
                        subtitle = state.activeRoomCode?.let { "$it · ${countOf(otherRoomPeersCount, "device")}" } ?: "Send to many at once",
                        backgroundColor = if (state.activeRoomCode != null) soft.accentSoft else soft.card,
                        picture = { WayPicture(ConnectWay.Room, Modifier.landing(1), 48.dp) },
                        height = 128.dp,
                        onClick = onOpenGroupSheet,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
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

                    SoftCard(contentPadding = PaddingValues(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Hotspot", style = SoftType.sectionTitle, color = s.ink)
                                Text(
                                    text = when {
                                        state.isStartingHotspot -> "Starting the hotspot..."
                                        state.hotspotActive -> "Network: ${state.hotspotSsid}"
                                        else -> "This phone makes a Wi-Fi network the other device joins"
                                    },
                                    style = SoftType.meta,
                                    color = s.ink2,
                                )
                            }
                            if (state.isStartingHotspot) {
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = s.accentText)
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
                                        .border(1.dp, s.outline, RoundedCornerShape(18.dp))
                                        .padding(12.dp),
                                ) {
                                    RealQrCodeView(payload = liveWifiQr, modifier = Modifier.size(144.dp))
                                }
                                Spacer(Modifier.height(10.dp))
                            }
                            if (state.hotspotPass.isNotBlank()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(s.canvas, RoundedCornerShape(14.dp))
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Text("Password", style = SoftType.meta.copy(fontSize = 12.sp), color = s.ink2)
                                    Text(
                                        text = state.hotspotPass,
                                        style = SoftType.body.copy(fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace),
                                        color = s.ink,
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                            }
                            SoftButtonRow(
                                modifier = Modifier.fillMaxWidth(),
                                spacing = 8.dp,
                            ) {
                                SoftButton(
                                    label = "Copy network name",
                                    variant = SoftButtonVariant.Soft,
                                    onClick = { bridge.copyTextToClipboard("Hotspot SSID", state.hotspotSsid) },
                                )
                                if (state.hotspotPass.isNotBlank()) {
                                    SoftButton(
                                        label = "Copy password",
                                        variant = SoftButtonVariant.Ink,
                                        onClick = { bridge.copyTextToClipboard("Hotspot Key", state.hotspotPass, isSensitive = true) },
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
                    SoftCard(contentPadding = PaddingValues(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Room $roomCode", style = SoftType.itemTitle, color = s.ink)
                                Text("Give this code to the others on this Wi-Fi", style = SoftType.meta, color = s.ink2)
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
        }
    }

    noteTargetPeer?.let { target ->
        SoftSheetContainer(
            onDismiss = { noteTargetPeer = null },
            title = "Send text to ${target.displayName}",
        ) {
            SoftTextField(
                value = noteDraft,
                onValueChange = { noteDraft = it },
                placeholder = "Type a message or paste a link",
                singleLine = false,
                minLines = 3,
            )
            SoftButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                spacing = 10.dp,
            ) {
                SoftButton(
                    label = "Cancel",
                    variant = SoftButtonVariant.Soft,
                    onClick = { noteTargetPeer = null },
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
                )
            }
        }
    }

    trustTargetDevice?.let { target ->
        PeerTrustDialog(
            deviceId = target.deviceId,
            displayName = target.displayName,
            platform = target.platform,
            address = target.deviceModel.takeIf { it.contains(':') },
            trustLevel = target.trustLevel,
            onSetTrust = { newLevel -> bridge.setPeerTrust(target.deviceId, newLevel) },
            onForget = { bridge.forgetPeer(target.deviceId) },
            onDismiss = { trustTargetDevice = null },
        )
    }
}

/** Turns the web link on or off. */
@Composable
private fun WebLinkSwitchButton(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    variant: SoftButtonVariant,
) {
    SoftButton(
        label = if (state.browserShareRunning) "Turn off" else "Turn on link",
        variant = variant,
        onClick = { bridge.setBrowserShareStatus(!state.browserShareRunning) },
        modifier = Modifier.testTag("connect_web_toggle_btn"),
    )
}
