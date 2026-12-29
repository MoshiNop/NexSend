@file:OptIn(ExperimentalLayoutApi::class)

package app.nexsend.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.DiagnosticFindingUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.art.rememberSceneryListState
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftFitText
import app.nexsend.ui.soft.SoftGroupHeader
import app.nexsend.ui.soft.SoftIconBox
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.SoftSettingRow
import app.nexsend.ui.soft.SoftSubScreenTopBar
import app.nexsend.ui.soft.SoftSwitch
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import org.json.JSONObject

private val NETWORK_BANDWIDTH_PRESETS: List<Pair<String, Long>> = listOf(
    "Max" to 0L,
    "2 MB/s" to 2L * 1024L * 1024L,
    "5 MB/s" to 5L * 1024L * 1024L,
    "10 MB/s" to 10L * 1024L * 1024L,
    "25 MB/s" to 25L * 1024L * 1024L,
    "50 MB/s" to 50L * 1024L * 1024L,
)

@Composable
fun NetworkScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onOpenPairDropSettings: () -> Unit,
    onOpenQuickShareCode: () -> Unit,
) {
    val s = soft
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hwAdapter = remember(context) { RealAndroidHardwareAdapter(context.applicationContext) }
    var ignoringBattery by remember { mutableStateOf(hwAdapter.isIgnoringBatteryOptimizations()) }

    var relayUrlDraft by remember(state.relayServerUrl) { mutableStateOf(state.relayServerUrl) }
    var localSendPinDraft by remember(state.localSendPin) { mutableStateOf(state.localSendPin) }
    var requireIncomingLocalSendPin by remember { mutableStateOf(state.localSendPin.isNotBlank()) }
    var showLocalSendPin by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    LaunchedEffect(state.relayServerUrl) { relayUrlDraft = state.relayServerUrl }
    LaunchedEffect(state.localSendPin) {
        localSendPinDraft = state.localSendPin
        if (state.localSendPin.isNotBlank()) {
            requireIncomingLocalSendPin = true
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ignoringBattery = hwAdapter.isIgnoringBatteryOptimizations()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LazyColumn(
        state = rememberSceneryListState(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Sub-Screen Top Bar
        item(key = "topBar") {
            SoftSubScreenTopBar(
                title = "Network",
                onBack = onBack,
            )
        }

        // 1. How the network is, in plain words, with the one thing to do about it.
        item(key = "networkState") {
            SoftRiseIn(index = 0) {
                NetworkStateCard(
                    state = state,
                    onCheck = { bridge.runDiagnostics() },
                    onIgnoreVpn = { bridge.setIgnoreVpn(state, true) },
                    onCopyReport = { bridge.copyTextToClipboard("NexSend Diagnostics", state.diagnosticScrubbedLog) },
                )
            }
        }

        // 2. Performance and security
        item(key = "perfHeader") { SoftGroupHeader("Performance & security") }
        item(key = "perfGroup") {
            SoftSettingGroup {
                SoftSettingRow(
                    icon = LucideIcons.Zap,
                    iconBg = soft.peach,
                    iconTint = soft.peachInk,
                    title = "Speed boost",
                    subtitle = "Faster on good Wi-Fi. Turn it off on a weak one.",
                    trailing = {
                        SoftSwitch(
                            checked = state.speedBoostEnabled,
                            contentDesc = "Speed boost",
                            onCheckedChange = { enabled ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_transfer_options")
                                    put("speed_boost_enabled", enabled)
                                    put("auto_close_when_done", state.autoCloseWhenDone)
                                }
                                bridge.dispatchCommand(
                                    cmd.toString(),
                                    if (enabled) "Speed Boost enabled" else "Speed Boost disabled",
                                )
                            },
                        )
                    },
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.ShieldCheck,
                    iconBg = soft.mint,
                    iconTint = soft.ok,
                    title = "Encryption",
                    subtitle = "ChaCha20-Poly1305 · BLAKE3 verified",
                    trailing = { SoftPill(text = "Always on", tone = SoftPillTone.Ok) },
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Wifi,
                    iconBg = soft.sky,
                    iconTint = soft.skyInk,
                    title = "Ignore VPN adapters",
                    subtitle = "Use Wi-Fi or cable even while a VPN is on",
                    trailing = {
                        SoftSwitch(
                            checked = state.ignoreVpn,
                            contentDesc = "Ignore VPN adapters",
                            onCheckedChange = { ignore -> bridge.setIgnoreVpn(state, ignore) },
                        )
                    },
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Gauge,
                    iconBg = soft.butter,
                    iconTint = soft.butterInk,
                    title = "Background reliability",
                    subtitle = buildString {
                        append(if (ignoringBattery) "Unrestricted background active" else "Battery saver may pause screen-off transfers")
                        append(" · ")
                        append(if (state.powerLocksActive) "Wake lock held" else state.activeNetworkSummary)
                    },
                    trailing = {
                        if (ignoringBattery) {
                            SoftPill(text = "Optimal", tone = SoftPillTone.Ok)
                        } else {
                            SoftPill(
                                text = "Allow",
                                tone = SoftPillTone.SoftOrange,
                                onClick = {
                                    runCatching { context.startActivity(hwAdapter.buildBatteryOptimizationSettingsIntent()) }
                                    ignoringBattery = hwAdapter.isIgnoringBatteryOptimizations()
                                },
                            )
                        }
                    },
                )
            }
        }

        // 3. Other apps and the relay
        item(key = "compatHeader") { SoftGroupHeader("Compatibility") }
        item(key = "compatGroup") {
            SoftSettingGroup {
                SoftSettingRow(
                    icon = LucideIcons.Globe,
                    iconBg = soft.lavender,
                    iconTint = soft.lavenderInk,
                    title = "LocalSend",
                    subtitle = "Send to and receive from phones and computers with LocalSend (port 53317)",
                    trailing = {
                        SoftSwitch(
                            checked = state.enableLocalSendCompat,
                            contentDesc = "LocalSend v2 compatibility",
                            onCheckedChange = { bridge.setLocalSendCompatEnabled(it) },
                        )
                    },
                )
                if (state.enableLocalSendCompat) {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SoftCard(
                            backgroundColor = s.canvas,
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "Ask LocalSend senders for a PIN",
                                        style = SoftType.itemTitle,
                                        color = s.ink,
                                    )
                                    Text(
                                        text = "When you send to a device that has a PIN, NexSend asks you for it.",
                                        style = SoftType.meta,
                                        color = s.ink2,
                                    )
                                }
                                SoftSwitch(
                                    checked = requireIncomingLocalSendPin,
                                    contentDesc = "Ask LocalSend senders for a PIN",
                                    onCheckedChange = { required ->
                                        requireIncomingLocalSendPin = required
                                        if (!required) {
                                            localSendPinDraft = ""
                                            showLocalSendPin = false
                                            bridge.setLocalSendCompatEnabled(true, pin = "", clearPin = true)
                                        }
                                    },
                                )
                            }
                        }

                        if (requireIncomingLocalSendPin) {
                            SoftTextField(
                                value = localSendPinDraft,
                                onValueChange = { localSendPinDraft = it.take(32) },
                                placeholder = "PIN",
                                visualTransformation = if (showLocalSendPin) VisualTransformation.None else PasswordVisualTransformation(),
                                trailing = {
                                    IconButton(onClick = { showLocalSendPin = !showLocalSendPin }) {
                                        Icon(
                                            imageVector = if (showLocalSendPin) LucideIcons.EyeOff else LucideIcons.Eye,
                                            contentDescription = if (showLocalSendPin) "Hide PIN" else "Show PIN",
                                            tint = s.ink2,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                },
                                backgroundColor = s.canvas,
                            )
                            SoftButton(
                                label = "Save PIN",
                                variant = SoftButtonVariant.Ink,
                                enabled = localSendPinDraft.trim().isNotEmpty(),
                                onClick = {
                                    val cleanPin = localSendPinDraft.trim()
                                    if (cleanPin.isNotEmpty()) {
                                        bridge.setLocalSendCompatEnabled(true, pin = cleanPin, clearPin = false)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Share2,
                    iconBg = soft.sky,
                    iconTint = soft.skyInk,
                    title = "PairDrop",
                    subtitle = if (!state.enablePairDropCompat) {
                        "Send to and receive from pairdrop.net in any browser"
                    } else if (state.pairDropConnected) {
                        "Connected to ${state.pairDropServerUrl}" + (state.pairDropDisplayName?.let { " as $it" } ?: "")
                    } else {
                        "Connecting to ${state.pairDropServerUrl}…"
                    },
                    trailing = {
                        SoftSwitch(
                            checked = state.enablePairDropCompat,
                            contentDesc = "PairDrop WebRTC compatibility",
                            onCheckedChange = { enabled ->
                                bridge.setPairDropCompat(enabled)
                                if (enabled) {
                                    onOpenPairDropSettings()
                                }
                            },
                        )
                    },
                )
                if (state.enablePairDropCompat) {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.pairDropLastError?.takeIf { it.isNotBlank() }?.let { errTxt ->
                            Text(errTxt, style = SoftType.meta, color = s.bad)
                        }
                        val statusNotes = buildList {
                            state.pairDropActivePairKey?.takeIf { it.isNotBlank() }?.let { add("Pair Key: $it") }
                            state.pairDropPublicRoomId?.takeIf { it.isNotBlank() }?.let { add("Room: $it") }
                        }
                        if (statusNotes.isNotEmpty()) {
                            Text(
                                text = statusNotes.joinToString(" · "),
                                style = SoftType.meta,
                                color = s.ok,
                            )
                        }
                        if (state.pairDropConnected && state.nearbyPeers.none { it.protocolKind == "PairDrop" }) {
                            Text(
                                text = "No PairDrop device found yet. Open the page on the other device. " +
                                    "If it still does not appear, pair it once with a 6-digit key in PairDrop settings.",
                                style = SoftType.meta,
                                color = s.ink2,
                            )
                        }
                        SoftButton(
                            label = "PairDrop settings",
                            variant = SoftButtonVariant.Soft,
                            onClick = onOpenPairDropSettings,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Smartphone,
                    iconBg = soft.mint,
                    iconTint = soft.mintInk,
                    title = "Quick Share",
                    subtitle = "Send to and receive from Android phones with Quick Share",
                    trailing = {
                        SoftSwitch(
                            checked = state.enableQuickShareCompat,
                            contentDesc = "Quick Share compatibility",
                            onCheckedChange = { bridge.setQuickShareCompatEnabled(it) },
                        )
                    },
                )
                if (state.enableQuickShareCompat) {
                    SoftButton(
                        label = "Quick Share code",
                        variant = SoftButtonVariant.Soft,
                        onClick = {
                            bridge.showQuickShareQr()
                            onOpenQuickShareCode()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    )
                }

                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Link2,
                    iconBg = soft.peach,
                    iconTint = soft.peachInk,
                    title = "Use a relay server",
                    subtitle = "Reach your paired devices over the internet. The relay cannot read your files.",
                    trailing = {
                        SoftSwitch(
                            checked = state.enableInternetRelayOptIn,
                            contentDesc = "Enable cross-network relay opt-in",
                            onCheckedChange = { optIn -> bridge.setRelaySettings(optIn, relayUrlDraft) },
                        )
                    },
                )
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SoftTextField(
                        value = relayUrlDraft,
                        onValueChange = { relayUrlDraft = it.take(300) },
                        placeholder = "relay.example.com:53325",
                        backgroundColor = s.canvas,
                    )
                    val relayNote = relayStatusNote(state)
                    if (relayNote != null) {
                        Text(
                            text = relayNote,
                            style = SoftType.meta,
                            color = when {
                                state.relaySaveError != null || state.relayPhase == "failed" -> s.bad
                                state.relayPhase == "connected" -> s.ok
                                else -> s.ink2
                            },
                            modifier = Modifier.testTag("relay_status"),
                        )
                    }
                    if (relayUrlDraft.trim() != state.relayServerUrl) {
                        SoftButton(
                            label = "Save server",
                            variant = SoftButtonVariant.Primary,
                            onClick = { bridge.setRelaySettings(state.enableInternetRelayOptIn, relayUrlDraft) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 4. Speed limits
        item(key = "speedLimits") {
            SoftCard(contentPadding = PaddingValues(18.dp)) {
                Text("Speed limits", style = SoftType.sectionTitle, color = s.ink)
                Spacer(Modifier.height(12.dp))

                Text("Upload", style = SoftType.meta.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium), color = s.ink2)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NETWORK_BANDWIDTH_PRESETS.forEach { (label, bps) ->
                        SoftChip(
                            label = label,
                            selected = state.maxUploadBytesPerSec == bps,
                            onClick = { bridge.setBandwidthLimits(bps, state.maxDownloadBytesPerSec) },
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                Text("Download", style = SoftType.meta.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium), color = s.ink2)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NETWORK_BANDWIDTH_PRESETS.forEach { (label, bps) ->
                        SoftChip(
                            label = label,
                            selected = state.maxDownloadBytesPerSec == bps,
                            onClick = { bridge.setBandwidthLimits(state.maxUploadBytesPerSec, bps) },
                        )
                    }
                }
            }
        }

        // 5. The port numbers, last: only a firewall or another app ever makes them matter.
        item(key = "portsCard") {
            SoftRiseIn(index = 0) {
                SoftCard(contentPadding = PaddingValues(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Ports", style = SoftType.sectionTitle, color = s.ink)
                            Text(
                                text = "Allow these in a firewall, or change them if another app uses one",
                                style = SoftType.meta,
                                color = s.ink2,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PortPastelTile(
                            label = "Discovery",
                            port = state.discoveryPort.toString(),
                            proto = "UDP",
                            bg = soft.lavender,
                            modifier = Modifier.weight(1f),
                        )
                        PortPastelTile(
                            label = "Transfer",
                            port = state.transferPort.toString(),
                            proto = "TCP",
                            bg = soft.mint,
                            modifier = Modifier.weight(1f),
                        )
                        PortPastelTile(
                            label = "Web",
                            port = state.browserSharePort.toString(),
                            proto = "HTTP",
                            bg = soft.butter,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Spacer(Modifier.height(14.dp))

                    SoftButton(
                        label = "Change ports",
                        variant = SoftButtonVariant.Ink,
                        onClick = onOpenLanConfig,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("network_edit_ports_btn"),
                    )
                }
            }
        }
    }
}

private fun NexSendAndroidBridge.setIgnoreVpn(state: AndroidUiState, ignore: Boolean) {
    val cmd = JSONObject().apply {
        put("command", "update_network_config")
        put("discovery_port", state.discoveryPort)
        put("transfer_port", state.transferPort)
        put("browser_share_port", state.browserSharePort)
        put("multicast_address", state.multicastAddress)
        put("encryption_enabled", state.encryptionEnabled)
        put("ignore_vpn", ignore)
    }
    dispatchCommand(cmd.toString(), "Updated network adapter filter")
}

/** The finding to show first: something that must be done before something that might help. */
internal fun firstProblem(findings: List<DiagnosticFindingUiModel>): DiagnosticFindingUiModel? =
    findings.firstOrNull { it.severity == "ActionRequired" } ?: findings.firstOrNull { it.severity == "Warning" }

/**
 * Whether devices can find each other here. A problem comes first, in plain words and with one
 * button that leads to its cause; everything that was checked opens on request.
 */
@Composable
private fun NetworkStateCard(
    state: AndroidUiState,
    onCheck: () -> Unit,
    onIgnoreVpn: () -> Unit,
    onCopyReport: () -> Unit,
) {
    val s = soft
    val context = LocalContext.current
    var showsAll by rememberSaveable { mutableStateOf(false) }
    val healthy = state.diagnosticOverallHealthy
    val problem = if (healthy == false) firstProblem(state.diagnosticFindings) else null
    val confirmed = healthy == true && state.diagnosticOthersHeard
    val running = state.isRunningDiagnostics

    val title = when {
        running -> "Checking your network…"
        problem != null -> problem.title
        healthy == false -> "Something needs your attention"
        confirmed -> "Everything works"
        healthy == true -> "No problem found"
        else -> "Devices do not find each other?"
    }
    val text = when {
        running -> "This takes a few seconds."
        problem != null -> problem.plainExplanation
        confirmed -> "Other devices are heard on this network and can reach this phone."
        healthy == true -> "But no other device was heard yet. Open NexSend on another one, then check again."
        else -> "NexSend can look for what is in the way and tell you what to do."
    }
    SoftCard(contentPadding = PaddingValues(18.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (icon, ground, ink) = when {
                healthy == false && !running -> Triple(LucideIcons.TriangleAlert, s.badSoft, s.bad)
                confirmed && !running -> Triple(LucideIcons.Check, s.okSoft, s.ok)
                else -> Triple(LucideIcons.Wifi, s.accentSoft, s.accentText)
            }
            if (running) {
                Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp, color = s.accentText)
                }
            } else {
                SoftIconBox(icon = icon, background = ground, tint = ink, size = 46.dp)
            }
            Text(text = title, style = SoftType.tileTitle, color = s.ink, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Text(text = text, style = SoftType.body, color = s.ink2)
        problem?.suggestedFix?.takeIf { it.isNotBlank() && !running }?.let { fix ->
            Spacer(Modifier.height(8.dp))
            Text(text = fix, style = SoftType.body.copy(fontWeight = FontWeight.Medium), color = s.ink)
        }
        if (!running) {
            Spacer(Modifier.height(14.dp))
            // The button that fits the problem; checking is the way on from everything else.
            val fix: Pair<String, () -> Unit>? = when {
                problem?.checkId == "network.lan" ->
                    "Open Wi-Fi settings" to { context.openSystemSettings(Settings.ACTION_WIFI_SETTINGS) }
                problem?.checkId == "network.clock" ->
                    "Open date and time" to { context.openSystemSettings(Settings.ACTION_DATE_SETTINGS) }
                problem?.checkId == "android.multicast_lock" ->
                    "Open app permissions" to { context.openAppSettings() }
                problem?.checkId == "network.vpn" && !state.ignoreVpn -> "Ignore the VPN" to onIgnoreVpn
                else -> null
            }
            SoftButtonRow(modifier = Modifier.fillMaxWidth(), spacing = 8.dp) {
                if (fix != null) {
                    SoftButton(
                        label = fix.first,
                        variant = SoftButtonVariant.Primary,
                        onClick = fix.second,
                        modifier = Modifier.testTag("network_fix_btn"),
                    )
                }
                SoftButton(
                    label = if (healthy == null) "Check my network" else "Check again",
                    variant = if (fix == null) SoftButtonVariant.Primary else SoftButtonVariant.Soft,
                    onClick = onCheck,
                    modifier = Modifier.testTag("network_run_diag_btn"),
                )
            }
        }

        if (state.diagnosticFindings.isNotEmpty() && !running) {
            Spacer(Modifier.height(12.dp))
            SoftPill(
                text = if (showsAll) "Hide the checks" else "All ${state.diagnosticFindings.size} checks",
                tone = SoftPillTone.Ghost,
                onClick = { showsAll = !showsAll },
            )
            AnimatedVisibility(visible = showsAll) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.diagnosticFindings.forEach { FindingRow(it) }
                    if (state.diagnosticScrubbedLog.isNotBlank()) {
                        SoftButton(
                            label = "Copy report",
                            leadingIcon = LucideIcons.Copy,
                            variant = SoftButtonVariant.Soft,
                            onClick = onCopyReport,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/** One thing that was checked, and how it stands. */
@Composable
private fun FindingRow(finding: DiagnosticFindingUiModel) {
    val s = soft
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(s.canvas, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = finding.title,
                style = SoftType.body.copy(fontWeight = FontWeight.Medium),
                color = s.ink,
                modifier = Modifier.weight(1f),
            )
            SoftPill(
                text = when (finding.severity) {
                    "Healthy" -> "Fine"
                    "NotConfirmed" -> "Not confirmed"
                    "ActionRequired" -> "Fix this"
                    else -> "Check this"
                },
                tone = when (finding.severity) {
                    "Healthy" -> SoftPillTone.Ok
                    "NotConfirmed" -> SoftPillTone.Ghost
                    else -> SoftPillTone.Bad
                },
            )
        }
        Text(finding.plainExplanation, style = SoftType.meta, color = s.ink2)
        finding.suggestedFix?.takeIf { it.isNotBlank() }?.let { fix ->
            Text(fix, style = SoftType.meta.copy(fontWeight = FontWeight.SemiBold), color = s.accentText)
        }
    }
}

private fun Context.openSystemSettings(action: String) {
    runCatching { startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun Context.openAppSettings() {
    runCatching {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** One line under the relay address: what went wrong, or how far the connection got. */
internal fun relayStatusNote(state: AndroidUiState): String? {
    state.relaySaveError?.let { return it }
    if (!state.enableInternetRelayOptIn) return null
    return when (state.relayPhase) {
        "connecting" -> "Connecting to the relay…"
        "connected" -> "Connected to the relay"
        "failed" -> state.relayFailureReason ?: "The relay server could not be reached."
        else -> null
    }
}

@Composable
private fun PortPastelTile(
    label: String,
    port: String,
    proto: String,
    bg: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(bg, RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SoftFitText(label.uppercase(), style = SoftType.micro, color = soft.ink2)
        SoftFitText(
            text = port,
            style = SoftType.sectionTitle.copy(fontSize = 18.sp, fontFeatureSettings = "tnum"),
            color = soft.ink,
        )
        SoftFitText(proto.uppercase(), style = SoftType.micro, color = soft.ink2)
    }
}
