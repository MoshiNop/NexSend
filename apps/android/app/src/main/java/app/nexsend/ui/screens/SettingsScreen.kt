package app.nexsend.ui.screens

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.TrustedDeviceUiModel
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.components.AccessibleSwitchRow
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.design.BentoActionTile
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.theme.LocalNexSendColors
import org.json.JSONObject

private val BANDWIDTH_PRESETS_BYTES_PER_SEC: List<Pair<String, Long>> = listOf(
    "Unlimited" to 0L,
    "2 MB/s" to 2L * 1024L * 1024L,
    "5 MB/s" to 5L * 1024L * 1024L,
    "10 MB/s" to 10L * 1024L * 1024L,
    "25 MB/s" to 25L * 1024L * 1024L,
    "50 MB/s" to 50L * 1024L * 1024L
)

@Composable
fun SettingsScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onOpenPhoneClone: () -> Unit,
    onOpenLanConfig: () -> Unit,
    onPickCustomDownloadFolder: () -> Unit,
    onStopServiceAndExit: () -> Unit = { bridge.stopServiceAndExit() },
    reduceMotion: Boolean = false,
    onToggleReduceMotion: ((Boolean) -> Unit)? = null
) {
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hwAdapter = remember(context) { RealAndroidHardwareAdapter(context.applicationContext) }
    var ignoringBattery by remember { mutableStateOf(hwAdapter.isIgnoringBatteryOptimizations()) }
    var trustDialogDevice by remember { mutableStateOf<TrustedDeviceUiModel?>(null) }
    var relayUrlDraft by remember(state.relayServerUrl) { mutableStateOf(state.relayServerUrl) }

    LaunchedEffect(state.relayServerUrl) {
        relayUrlDraft = state.relayServerUrl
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

    val themes = remember {
        buildList {
            add("System")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add("Dynamic")
            }
            add("Light")
            add("Dark")
            add("Amoled")
        }
    }

    val savedTrustPeers = remember(state.trustedDevices) {
        state.trustedDevices.filter {
            !it.trustLevel.equals("Unknown", ignoreCase = true) || it.isFavorite
        }
    }

    val tileBottom = if (ext.isAmoled) Color.Black else scheme.surfaceContainerLow

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Utilities Toolbox
        item(key = "toolbox") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Toolbox",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.PhoneClone,
                        title = "Device Migration",
                        subtitle = "Contacts, media & apps",
                        toneTop = ext.tilePhotosBg,
                        toneBottom = tileBottom,
                        accentColor = ext.tilePhotosFg,
                        onClick = onOpenPhoneClone,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.WifiDirect,
                        title = "LAN & Ports",
                        subtitle = "${state.discoveryPort} / ${state.transferPort}",
                        toneTop = ext.tileAudioBg,
                        toneBottom = tileBottom,
                        accentColor = ext.tileAudioFg,
                        onClick = onOpenLanConfig,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 2. Save Destination
        item(key = "saveDest") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Save Destination",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = state.downloadDir,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = scheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onPickCustomDownloadFolder,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(NexSendIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Choose Custom Folder",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (state.customDownloadTreeUriString != null) {
                            OutlinedButton(
                                onClick = { bridge.resetDefaultDownloadFolder() },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Reset", maxLines = 1)
                            }
                        }
                    }
                    if (state.customDownloadTreeUriString == null) {
                        AccessibleSwitchRow(
                            label = "Save photos, videos & audio to Gallery",
                            subtitle = "Routes images, clips, and music to MediaStore Pictures/Movies/Music",
                            checked = state.saveToGallery,
                            onCheckedChange = { enabled -> bridge.setSaveToGallery(enabled) }
                        )
                    }
                }
            }
        }

        // 3. Appearance, Motion & Feedback
        item(key = "appearance") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Appearance & Feedback",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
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
                                label = { Text(mode) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }

                    if (onToggleReduceMotion != null) {
                        AccessibleSwitchRow(
                            label = "Reduce Motion",
                            subtitle = "Minimize transitions and ambient animations",
                            checked = reduceMotion,
                            onCheckedChange = onToggleReduceMotion
                        )
                    }

                    AccessibleSwitchRow(
                        label = "Transfer Notifications",
                        subtitle = "Show heads-up prompts for incoming transfers and browser requests",
                        checked = state.enableNotifications,
                        onCheckedChange = { bridge.setEnableNotifications(it) }
                    )

                    AccessibleSwitchRow(
                        label = "Sound & Haptic Feedback",
                        subtitle = "Tactile feedback on buttons, pairing, and transfer actions",
                        checked = state.enableSoundAndHaptics,
                        onCheckedChange = { bridge.setEnableSoundAndHaptics(it) }
                    )

                    HorizontalDivider(color = scheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Language",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        if (state.isRtl || NexSendAndroidBridge.isRtlLocale(state.localeCode)) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = scheme.primaryContainer
                            ) {
                                Text(
                                    text = "RTL Layout",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = scheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        NexSendAndroidBridge.SUPPORTED_LOCALES.forEach { (code, nativeLabel) ->
                            val selected = state.localeCode.equals(code, ignoreCase = true)
                            FilterChip(
                                selected = selected,
                                onClick = { bridge.setLocale(code) },
                                label = { Text(nativeLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
            }
        }

        // 4. Visibility, Privacy & Receive Rules
        item(key = "visibility") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Visibility, Privacy & Receive Rules",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "Everyone" to "Everyone",
                            "ContactsOnly" to "Trusted Only",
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
                                label = { Text(visLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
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
                            "Favorites" to "Trusted / Favorites",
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
                                label = { Text(modeLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }

                    Text("Duplicate-File Conflict Policy", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "Rename" to "Rename (copy)",
                            "Overwrite" to "Overwrite",
                            "SkipIdentical" to "Skip Identical"
                        ).forEach { (policyValue, policyLabel) ->
                            FilterChip(
                                selected = state.conflictResolutionPolicy.equals(policyValue, ignoreCase = true),
                                onClick = {
                                    val cmd = JSONObject().apply {
                                        put("command", "set_conflict_resolution_policy")
                                        put("policy", policyValue)
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Conflict policy set to $policyLabel")
                                },
                                label = { Text(policyLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }

                    HorizontalDivider(color = scheme.outlineVariant)

                    AccessibleSwitchRow(
                        label = "Require SAS Security Code on First Connect",
                        subtitle = "Verify 6-digit code & emojis before trusting a new peer",
                        checked = state.requireSasOnFirstConnect,
                        onCheckedChange = { bridge.setRequireSasOnFirstConnect(it) }
                    )

                    AccessibleSwitchRow(
                        label = "Privacy Mode (No History)",
                        subtitle = "Do not record completed or failed transfers in history",
                        checked = state.privacyNoHistoryMode,
                        onCheckedChange = { bridge.setPrivacyNoHistoryMode(it) }
                    )

                    HorizontalDivider(color = scheme.outlineVariant)

                    AccessibleSwitchRow(
                        label = "Clipboard Sync (My Devices Only)",
                        subtitle = "Opt-in E2EE plain-text clipboard sync with My Devices; skips sensitive passwords",
                        checked = state.enableClipboardSync,
                        onCheckedChange = { bridge.setClipboardSyncEnabled(it) }
                    )

                    if (state.enableClipboardSync) {
                        FilledTonalButton(
                            onClick = { bridge.pushClipboardToMyDevices() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(NexSendIcons.Paste, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Sync Clipboard to My Devices",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 5. Bandwidth Throttling, Security & Network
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
                            text = "Network, Speed & Encryption",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { heading() }
                        )
                        TextButton(
                            onClick = onOpenLanConfig,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Configure", maxLines = 1)
                        }
                    }

                    Text(
                        text = "UDP ${state.discoveryPort} • TCP ${state.transferPort} • Web ${state.browserSharePort} • ${state.multicastAddress}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = scheme.onSurfaceVariant
                    )

                    AccessibleSwitchRow(
                        label = "Speed Boost (adaptive buffers)",
                        subtitle = "Tunes socket chunk sizes for high-throughput Wi-Fi",
                        checked = state.speedBoostEnabled,
                        onCheckedChange = { enabled ->
                            val cmd = JSONObject().apply {
                                put("command", "set_transfer_options")
                                put("speed_boost_enabled", enabled)
                                put("auto_close_when_done", state.autoCloseWhenDone)
                            }
                            bridge.dispatchCommand(
                                cmd.toString(),
                                if (enabled) "Speed Boost enabled" else "Speed Boost disabled"
                            )
                        }
                    )

                    Text("Upload Bandwidth Limit", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BANDWIDTH_PRESETS_BYTES_PER_SEC.forEach { (label, bps) ->
                            FilterChip(
                                selected = state.maxUploadBytesPerSec == bps,
                                onClick = {
                                    bridge.setBandwidthLimits(bps, state.maxDownloadBytesPerSec)
                                },
                                label = { Text(label) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }

                    Text("Download Bandwidth Limit", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BANDWIDTH_PRESETS_BYTES_PER_SEC.forEach { (label, bps) ->
                            FilterChip(
                                selected = state.maxDownloadBytesPerSec == bps,
                                onClick = {
                                    bridge.setBandwidthLimits(state.maxUploadBytesPerSec, bps)
                                },
                                label = { Text(label) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = ext.successBg.copy(alpha = 0.72f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "End-to-End Wire Encryption",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ext.successFg
                                )
                                Text(
                                    text = "ChaCha20-Poly1305 + BLAKE3 verification",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = "Always On",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = ext.successFg
                            )
                        }
                    }

                    AccessibleSwitchRow(
                        label = "Ignore VPN & virtual adapters",
                        subtitle = "Prefer physical Wi-Fi / LAN interfaces for peer discovery",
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

                    AccessibleSwitchRow(
                        label = "LocalSend v2 Compatibility",
                        subtitle = "Discover and receive from LocalSend v2 peers on port 53317",
                        checked = state.enableLocalSendCompat,
                        onCheckedChange = { bridge.setLocalSendCompatEnabled(it) }
                    )

                    HorizontalDivider(color = scheme.outlineVariant)

                    AccessibleSwitchRow(
                        label = "Cross-Network Relay / Wormhole (Opt-In E2EE)",
                        subtitle = "Allow encrypted wormhole transfers across 5G cellular or isolated Wi-Fi",
                        checked = state.enableInternetRelayOptIn,
                        onCheckedChange = { optIn ->
                            bridge.setRelaySettings(optIn, relayUrlDraft)
                        }
                    )

                    OutlinedTextField(
                        value = relayUrlDraft,
                        onValueChange = { relayUrlDraft = it.take(128) },
                        label = { Text("Relay Server (host:port)") },
                        placeholder = { Text("relay.nexsend.app:53321") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (relayUrlDraft.trim() != state.relayServerUrl) {
                        Button(
                            onClick = {
                                bridge.setRelaySettings(state.enableInternetRelayOptIn, relayUrlDraft)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Save Relay Server", maxLines = 1)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Background battery reliability",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (ignoringBattery) "Unrestricted background transfers active"
                                else "Battery saver may pause large screen-off transfers",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant
                            )
                            Text(
                                text = "Wake & Wi-Fi lock: ${if (state.powerLocksActive) "Held for active transfer" else "Standby (auto during transfer)"} • ${state.activeNetworkSummary}",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.primary
                            )
                        }
                        if (!ignoringBattery) {
                            OutlinedButton(
                                onClick = {
                                    runCatching { context.startActivity(hwAdapter.buildBatteryOptimizationSettingsIntent()) }
                                    ignoringBattery = hwAdapter.isIgnoringBatteryOptimizations()
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Allow", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // 5b. Network & Discovery Diagnostics
        item(key = "diagnostics") {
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
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        ) {
                            Text(
                                text = "Network Diagnostics",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.semantics { heading() }
                            )
                            Text(
                                text = "Check LAN interfaces, UDP multicast & TCP listener health",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = { bridge.runDiagnostics() },
                            enabled = !state.isRunningDiagnostics,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            if (state.isRunningDiagnostics) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("Run Check", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    state.diagnosticOverallHealthy?.let { healthy ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (healthy) ext.successBg else ext.warningBg,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (healthy) "Network health checks passed" else "Attention needed on one or more network checks",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (healthy) ext.successFg else ext.warningFg,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    state.diagnosticFindings.forEach { finding ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = scheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = finding.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = finding.severity,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (finding.severity.equals("Healthy", ignoreCase = true)) ext.successFg else ext.warningFg
                                    )
                                }
                                Text(
                                    text = finding.plainExplanation,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant
                                )
                                finding.suggestedFix?.takeIf { it.isNotBlank() }?.let { fix ->
                                    Text(
                                        text = "Tip: $fix",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.primary
                                    )
                                }
                            }
                        }
                    }

                    if (state.diagnosticScrubbedLog.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                bridge.copyTextToClipboard("NexSend Diagnostics", state.diagnosticScrubbedLog)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Copy Diagnostic Report", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        text = "Trusted & Blocked Peers (${savedTrustPeers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (savedTrustPeers.isEmpty()) {
                        Text(
                            text = "No paired or blocked peer records yet. Trust or block a device from Connect to manage it here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    } else {
                        savedTrustPeers.forEachIndexed { idx, rec ->
                            val isTrusted = rec.trustLevel.equals("Trusted", ignoreCase = true) ||
                                rec.trustLevel.equals("Paired", ignoreCase = true)
                            val isMyDevice = rec.trustLevel.equals("MyDevice", ignoreCase = true)
                            val isBlocked = rec.trustLevel.equals("Blocked", ignoreCase = true)
                            val badgeLabel = when {
                                isMyDevice -> "My Device"
                                isTrusted -> "Paired"
                                isBlocked -> "Blocked"
                                rec.isFavorite -> "Pinned"
                                else -> "Saved"
                            }
                            val badgeBg = when {
                                isMyDevice || isTrusted -> ext.successBg
                                isBlocked -> scheme.errorContainer
                                else -> scheme.surfaceContainerHighest
                            }
                            val badgeFg = when {
                                isMyDevice || isTrusted -> ext.successFg
                                isBlocked -> scheme.onErrorContainer
                                else -> scheme.onSurfaceVariant
                            }

                            WashCard(
                                shape = rememberConnectedTileShape(idx, savedTrustPeers.size),
                                containerColor = scheme.surfaceContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .nexSendPressable(onClick = { trustDialogDevice = rec })
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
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
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = badgeBg
                                            ) {
                                                Text(
                                                    text = badgeLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = badgeFg,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = "${rec.platform} • ${rec.deviceId.take(12)}…",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (!isMyDevice && !isBlocked) {
                                        TextButton(
                                            onClick = { bridge.setPeerTrust(rec.deviceId, "MyDevice") },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                        ) {
                                            Text("My Device", maxLines = 1, softWrap = false)
                                        }
                                    }
                                    FilledTonalButton(
                                        onClick = { trustDialogDevice = rec },
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text("Manage", maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 7. About & Stop Background Service
        item(key = "aboutAndExit") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onStopServiceAndExit,
                        border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.65f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            text = "Stop Background Service & Exit",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    trustDialogDevice?.let { rec ->
        PeerTrustDialog(
            deviceId = rec.deviceId,
            displayName = rec.displayName,
            platform = rec.platform,
            trustLevel = rec.trustLevel,
            onSetTrust = { newLevel -> bridge.setPeerTrust(rec.deviceId, newLevel) },
            onForget = { bridge.forgetPeer(rec.deviceId) },
            onDismiss = { trustDialogDevice = null }
        )
    }
}
