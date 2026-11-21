package app.nexsend.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.TrustedDeviceUiModel
import app.nexsend.service.RealAndroidHardwareAdapter
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.glass.DeskChip
import app.nexsend.ui.glass.GlassChip
import app.nexsend.ui.glass.GlassIcon
import app.nexsend.ui.glass.GlassPill
import app.nexsend.ui.glass.GlassSettings
import app.nexsend.ui.glass.GlassSlider
import app.nexsend.ui.glass.GlassStyle
import app.nexsend.ui.glass.GlassTextField
import app.nexsend.ui.glass.MotionSettings
import app.nexsend.ui.glass.MotionStyle
import app.nexsend.ui.glass.Section
import app.nexsend.ui.glass.ThemePickerRow
import app.nexsend.ui.glass.ToggleRow
import app.nexsend.ui.glass.ToneBentoTile
import app.nexsend.ui.glass.WallpaperPickerRow
import app.nexsend.ui.glass.WashPanel
import app.nexsend.ui.glass.chipRowFade
import app.nexsend.ui.glass.pressable
import app.nexsend.ui.glass.riseIn
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.Jakarta
import app.nexsend.ui.theme.clear
import org.json.JSONObject
import kotlin.math.roundToInt

private val BANDWIDTH_PRESETS_BYTES_PER_SEC: List<Pair<String, Long>> = listOf(
    "Unlimited" to 0L,
    "2 MB/s" to 2L * 1024L * 1024L,
    "5 MB/s" to 5L * 1024L * 1024L,
    "10 MB/s" to 10L * 1024L * 1024L,
    "25 MB/s" to 25L * 1024L * 1024L,
    "50 MB/s" to 50L * 1024L * 1024L,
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
    onToggleReduceMotion: ((Boolean) -> Unit)? = null,
) {
    val c = clear
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hwAdapter = remember(context) { RealAndroidHardwareAdapter(context.applicationContext) }
    var ignoringBattery by remember { mutableStateOf(hwAdapter.isIgnoringBatteryOptimizations()) }
    var trustDialogDevice by remember { mutableStateOf<TrustedDeviceUiModel?>(null) }
    var relayUrlDraft by remember(state.relayServerUrl) { mutableStateOf(state.relayServerUrl) }
    var localSendPinDraft by remember(state.localSendPin) { mutableStateOf(state.localSendPin) }
    var pairDropUrlDraft by remember(state.pairDropServerUrl) { mutableStateOf(state.pairDropServerUrl) }
    var pairDropKeyDraft by remember { mutableStateOf("") }
    var pairDropRoomDraft by remember { mutableStateOf("") }

    LaunchedEffect(state.relayServerUrl) {
        relayUrlDraft = state.relayServerUrl
    }
    LaunchedEffect(state.localSendPin) {
        localSendPinDraft = state.localSendPin
    }
    LaunchedEffect(state.pairDropServerUrl) {
        pairDropUrlDraft = state.pairDropServerUrl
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

    val chromeInsets = app.nexsend.ui.glass.LocalScreenChromeInsets.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = chromeInsets.top, bottom = chromeInsets.bottom),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // 1. Toolbox
        item(key = "toolbox") {
            Section(title = "Toolbox") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ToneBentoTile(
                        tone = CardTone.Blush,
                        icon = LucideIcons.TabletSmartphone,
                        title = "Device Migration",
                        subtitle = "Contacts, media & apps",
                        onClick = onOpenPhoneClone,
                        modifier = Modifier.weight(1f).fillMaxHeight().riseIn(0, "toolClone"),
                    )
                    ToneBentoTile(
                        tone = CardTone.Honey,
                        icon = LucideIcons.Wifi,
                        title = "LAN & Ports",
                        subtitle = "${state.discoveryPort} / ${state.transferPort}",
                        onClick = onOpenLanConfig,
                        modifier = Modifier.weight(1f).fillMaxHeight().riseIn(1, "toolLan"),
                    )
                }
            }
        }

        // 2. Save Destination
        item(key = "saveDest") {
            Section(title = "Save Destination") {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = state.downloadDir,
                            style = ClearType.sub.copy(fontFamily = Jakarta, color = Candy.Sky, fontWeight = FontWeight.SemiBold),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassPill(
                                label = "Choose Custom Folder",
                                onClick = onPickCustomDownloadFolder,
                                accent = Candy.Sky,
                                leading = { Icon(LucideIcons.Folder, null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.weight(1f),
                            )
                            if (state.customDownloadTreeUriString != null) {
                                GlassPill(
                                    label = "Reset",
                                    onClick = { bridge.resetDefaultDownloadFolder() },
                                )
                            }
                        }
                        if (state.customDownloadTreeUriString == null) {
                            HorizontalDivider(color = c.hair)
                            ToggleRow(
                                icon = LucideIcons.Image,
                                iconTint = Candy.Bubblegum,
                                title = "Save photos, videos & audio to Gallery",
                                subtitle = "Routes images, clips, and music to MediaStore Pictures/Movies/Music",
                                checked = state.saveToGallery,
                                onCheckedChange = { bridge.setSaveToGallery(it) },
                                showDivider = false,
                            )
                        }
                    }
                }
            }
        }

        // 3. Appearance, Liquid Glass & Motion Studio
        item(key = "appearance") {
            Section(title = "Appearance & Liquid Glass") {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text("Theme", style = ClearType.label, color = c.muted)
                        ThemePickerRow(
                            modes = themes,
                            selectedMode = state.themeMode,
                            onSelectMode = { mode ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_theme_preference")
                                    put("theme", mode)
                                }
                                bridge.dispatchCommand(cmd.toString(), "Theme set to $mode")
                            },
                        )

                        Text("Wallpaper Canvas", style = ClearType.label, color = c.muted)
                        WallpaperPickerRow()

                        Text("Glass Clarity", style = ClearType.label, color = c.muted)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .chipRowFade()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassStyle.Presets.forEach { preset ->
                                DeskChip(
                                    label = preset.name,
                                    selected = GlassSettings.style.name == preset.name,
                                    onClick = { GlassSettings.selectStyle(context, preset) },
                                )
                            }
                        }
                        Text(
                            text = GlassSettings.style.subtitle,
                            style = ClearType.hint,
                            color = Candy.Sky,
                        )

                        Text("Motion Feel", style = ClearType.label, color = c.muted)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .chipRowFade()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MotionStyle.Presets.forEach { preset ->
                                DeskChip(
                                    label = preset.name,
                                    selected = MotionSettings.style.name == preset.name,
                                    onClick = { MotionSettings.selectStyle(context, preset) },
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Animation Speed Scale", style = ClearType.sub, color = c.ink)
                                Text(
                                    text = "${(MotionSettings.durationScale * 100).roundToInt()}%",
                                    style = ClearType.num,
                                    color = Candy.Sky,
                                )
                            }
                            GlassSlider(
                                value = MotionSettings.durationScale,
                                onValueChange = { MotionSettings.updateDurationScale(context, it) },
                                valueRange = 0.5f..1.6f,
                                accent = Candy.Sky,
                            )
                        }

                        HorizontalDivider(color = c.hair)

                        if (onToggleReduceMotion != null) {
                            ToggleRow(
                                icon = LucideIcons.Sparkles,
                                iconTint = Candy.Grape,
                                title = "Reduce Motion",
                                subtitle = "Minimize transitions and ambient animations",
                                checked = reduceMotion,
                                onCheckedChange = onToggleReduceMotion,
                            )
                        }
                        ToggleRow(
                            icon = LucideIcons.Info,
                            iconTint = Candy.Sky,
                            title = "Transfer Notifications",
                            subtitle = "Show heads-up prompts for incoming transfers and browser requests",
                            checked = state.enableNotifications,
                            onCheckedChange = { bridge.setEnableNotifications(it) },
                        )
                        ToggleRow(
                            icon = LucideIcons.Zap,
                            iconTint = Candy.Tangerine,
                            title = "Sound & Haptic Feedback",
                            subtitle = "Tactile primitives on buttons, pairing, and transfer actions",
                            checked = state.enableSoundAndHaptics,
                            onCheckedChange = { bridge.setEnableSoundAndHaptics(it) },
                            showDivider = false,
                        )

                        HorizontalDivider(color = c.hair)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Language", style = ClearType.label, color = c.muted)
                            if (state.isRtl || NexSendAndroidBridge.isRtlLocale(state.localeCode)) {
                                Text(
                                    text = "RTL Layout",
                                    style = ClearType.label,
                                    color = Candy.Sky,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Candy.Sky.copy(alpha = if (c.isDark) 0.24f else 0.14f))
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .chipRowFade()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            NexSendAndroidBridge.SUPPORTED_LOCALES.forEach { (code, nativeLabel) ->
                                GlassChip(
                                    label = nativeLabel,
                                    selected = state.localeCode.equals(code, ignoreCase = true),
                                    onClick = { bridge.setLocale(code) },
                                    accent = Candy.Sky,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Visibility, Privacy & Receive Rules
        item(key = "visibility") {
            Section(title = "Visibility, Privacy & Receive Rules") {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Discovery Visibility", style = ClearType.label, color = c.muted)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "Everyone" to "Everyone",
                                "ContactsOnly" to "Trusted Only",
                                "Hidden" to "Hidden",
                            ).forEach { (visValue, visLabel) ->
                                GlassChip(
                                    label = visLabel,
                                    selected = state.visibilityMode.equals(visValue, ignoreCase = true),
                                    onClick = {
                                        val cmd = JSONObject().apply {
                                            put("command", "set_visibility_mode")
                                            put("mode", visValue)
                                        }
                                        bridge.dispatchCommand(cmd.toString(), "Visibility set to $visLabel")
                                    },
                                    accent = Candy.Lime,
                                )
                            }
                        }

                        Text("Quick Save", style = ClearType.label, color = c.muted)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "Off" to "Off",
                                "Favorites" to "Trusted / Favorites",
                                "On" to "All",
                            ).forEach { (modeValue, modeLabel) ->
                                GlassChip(
                                    label = modeLabel,
                                    selected = state.quickSaveMode.equals(modeValue, ignoreCase = true),
                                    onClick = {
                                        val cmd = JSONObject().apply {
                                            put("command", "set_quick_save_mode")
                                            put("mode", modeValue)
                                        }
                                        bridge.dispatchCommand(cmd.toString(), "Quick Save set to $modeLabel")
                                    },
                                    accent = Candy.Sky,
                                )
                            }
                        }

                        Text("Duplicate-File Conflict Policy", style = ClearType.label, color = c.muted)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "Rename" to "Rename (copy)",
                                "Overwrite" to "Overwrite",
                                "SkipIdentical" to "Skip Identical",
                            ).forEach { (policyValue, policyLabel) ->
                                GlassChip(
                                    label = policyLabel,
                                    selected = state.conflictResolutionPolicy.equals(policyValue, ignoreCase = true),
                                    onClick = {
                                        val cmd = JSONObject().apply {
                                            put("command", "set_conflict_resolution_policy")
                                            put("policy", policyValue)
                                        }
                                        bridge.dispatchCommand(cmd.toString(), "Conflict policy set to $policyLabel")
                                    },
                                    accent = Candy.Grape,
                                )
                            }
                        }

                        HorizontalDivider(color = c.hair)

                        ToggleRow(
                            icon = LucideIcons.ShieldCheck,
                            iconTint = Candy.Sky,
                            title = "Require SAS Security Code on First Connect",
                            subtitle = "Verify 6-digit code & emojis before trusting a new peer",
                            checked = state.requireSasOnFirstConnect,
                            onCheckedChange = { bridge.setRequireSasOnFirstConnect(it) },
                        )
                        ToggleRow(
                            icon = LucideIcons.EyeOff,
                            iconTint = Candy.Tangerine,
                            title = "Privacy Mode (No History)",
                            subtitle = "Do not record completed or failed transfers in history",
                            checked = state.privacyNoHistoryMode,
                            onCheckedChange = { bridge.setPrivacyNoHistoryMode(it) },
                        )
                        ToggleRow(
                            icon = LucideIcons.ClipboardPaste,
                            iconTint = Candy.Grape,
                            title = "Clipboard Sync (My Devices Only)",
                            subtitle = "Opt-in E2EE plain-text clipboard sync with My Devices; skips sensitive passwords",
                            checked = state.enableClipboardSync,
                            onCheckedChange = { bridge.setClipboardSyncEnabled(it) },
                            showDivider = state.enableClipboardSync,
                        )

                        if (state.enableClipboardSync) {
                            GlassPill(
                                label = "Sync Clipboard to My Devices",
                                onClick = { bridge.pushClipboardToMyDevices() },
                                accent = Candy.Grape,
                                leading = { Icon(LucideIcons.ClipboardPaste, null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        // 5. Network, Speed & Encryption
        item(key = "securityNetwork") {
            Section(
                title = "Network, Speed & Encryption",
                actionLabel = "Configure",
                onAction = onOpenLanConfig,
            ) {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "UDP ${state.discoveryPort} • TCP ${state.transferPort} • Web ${state.browserSharePort} • ${state.multicastAddress}",
                            style = ClearType.label.copy(color = c.muted),
                        )

                        ToggleRow(
                            icon = LucideIcons.Zap,
                            iconTint = Candy.Sky,
                            title = "Speed Boost (adaptive buffers)",
                            subtitle = "Tunes socket chunk sizes for high-throughput Wi-Fi",
                            checked = state.speedBoostEnabled,
                            onCheckedChange = { enabled ->
                                val cmd = JSONObject().apply {
                                    put("command", "set_transfer_options")
                                    put("speed_boost_enabled", enabled)
                                    put("auto_close_when_done", state.autoCloseWhenDone)
                                }
                                bridge.dispatchCommand(cmd.toString(), if (enabled) "Speed Boost enabled" else "Speed Boost disabled")
                            },
                        )

                        Text("Upload Bandwidth Limit", style = ClearType.label, color = c.muted)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BANDWIDTH_PRESETS_BYTES_PER_SEC.forEach { (label, bps) ->
                                GlassChip(
                                    label = label,
                                    selected = state.maxUploadBytesPerSec == bps,
                                    onClick = { bridge.setBandwidthLimits(bps, state.maxDownloadBytesPerSec) },
                                    accent = Candy.Sky,
                                )
                            }
                        }

                        Text("Download Bandwidth Limit", style = ClearType.label, color = c.muted)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BANDWIDTH_PRESETS_BYTES_PER_SEC.forEach { (label, bps) ->
                                GlassChip(
                                    label = label,
                                    selected = state.maxDownloadBytesPerSec == bps,
                                    onClick = { bridge.setBandwidthLimits(state.maxUploadBytesPerSec, bps) },
                                    accent = Candy.Mint,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(Candy.Lime.copy(alpha = if (c.isDark) 0.18f else 0.12f))
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("End-to-End Wire Encryption", style = ClearType.item, color = Candy.Lime)
                                Text("ChaCha20-Poly1305 + BLAKE3 verification", style = ClearType.sub, color = c.muted)
                            }
                            Text("Always On", style = ClearType.label, color = Candy.Lime)
                        }

                        ToggleRow(
                            icon = LucideIcons.Wifi,
                            iconTint = Candy.Mint,
                            title = "Ignore VPN & virtual adapters",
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
                            },
                        )

                        ToggleRow(
                            icon = LucideIcons.Globe,
                            iconTint = Candy.InkBlue,
                            title = "LocalSend v2 Compatibility",
                            subtitle = "Discover and exchange files with LocalSend v2 peers on port 53317",
                            checked = state.enableLocalSendCompat,
                            onCheckedChange = { bridge.setLocalSendCompatEnabled(it, localSendPinDraft) },
                        )

                        if (state.enableLocalSendCompat) {
                            Text("Optional LocalSend PIN (blank = no PIN)", style = ClearType.label, color = c.muted)
                            GlassTextField(
                                value = localSendPinDraft,
                                onValueChange = { localSendPinDraft = it.take(32) },
                                placeholder = "Optional PIN",
                            )
                            GlassPill(
                                label = "Save LocalSend PIN",
                                onClick = { bridge.setLocalSendCompatEnabled(true, localSendPinDraft) },
                                accent = Candy.Sky,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        ToggleRow(
                            icon = LucideIcons.Share2,
                            iconTint = Candy.Sky,
                            title = "PairDrop Compatibility (WebRTC)",
                            subtitle = if (state.pairDropConnected) {
                                "Connected to ${state.pairDropServerUrl}" +
                                    (state.pairDropDisplayName?.let { " as $it" } ?: "")
                            } else {
                                "Exchange files & text with PairDrop web and mobile peers"
                            },
                            checked = state.enablePairDropCompat,
                            onCheckedChange = { bridge.setPairDropCompat(it, pairDropUrlDraft) },
                        )

                        if (state.enablePairDropCompat) {
                            state.pairDropLastError?.let { errTxt ->
                                Text(errTxt, style = ClearType.sub, color = Candy.Tomato)
                            }
                            Text("PairDrop Server URL", style = ClearType.label, color = c.muted)
                            GlassTextField(
                                value = pairDropUrlDraft,
                                onValueChange = { pairDropUrlDraft = it.take(128) },
                                placeholder = "https://pairdrop.net",
                            )
                            GlassPill(
                                label = "Connect PairDrop Server",
                                onClick = { bridge.setPairDropCompat(true, pairDropUrlDraft) },
                                accent = Candy.Sky,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (state.pairDropActivePairKey != null) {
                                Text(
                                    "Active PairDrop 6-Digit Key: ${state.pairDropActivePairKey}",
                                    style = ClearType.item,
                                    color = Candy.Lime,
                                )
                                GlassPill(
                                    label = "Cancel Pairing Key",
                                    onClick = { bridge.pairDropCancelPair() },
                                    accent = Candy.Tomato,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                GlassPill(
                                    label = "Generate 6-Digit Pair Key (${state.pairDropPairedRoomCount} paired)",
                                    onClick = { bridge.pairDropInitiatePair() },
                                    accent = Candy.Lime,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            GlassTextField(
                                value = pairDropKeyDraft,
                                onValueChange = { pairDropKeyDraft = it.filter(Char::isDigit).take(6) },
                                placeholder = "Enter 6-digit Pair Key",
                            )
                            if (pairDropKeyDraft.length == 6) {
                                GlassPill(
                                    label = "Join PairDrop Key",
                                    onClick = {
                                        val k = pairDropKeyDraft
                                        pairDropKeyDraft = ""
                                        bridge.pairDropJoinPairKey(k)
                                    },
                                    accent = Candy.Sky,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (state.pairDropPublicRoomId != null) {
                                Text(
                                    "Public Room Code: ${state.pairDropPublicRoomId}",
                                    style = ClearType.item,
                                    color = Candy.Sky,
                                )
                                GlassPill(
                                    label = "Leave Public Room",
                                    onClick = { bridge.pairDropLeavePublicRoom() },
                                    accent = Candy.Tomato,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                GlassPill(
                                    label = "Create 5-Char Public Room",
                                    onClick = { bridge.pairDropJoinPublicRoom(null) },
                                    accent = Candy.Grape,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                GlassTextField(
                                    value = pairDropRoomDraft,
                                    onValueChange = {
                                        pairDropRoomDraft = it.lowercase().filter { ch -> ch in 'a'..'z' }.take(5)
                                    },
                                    placeholder = "Join 5-letter Public Room",
                                )
                                if (pairDropRoomDraft.length == 5) {
                                    GlassPill(
                                        label = "Join Public Room",
                                        onClick = {
                                            val r = pairDropRoomDraft
                                            pairDropRoomDraft = ""
                                            bridge.pairDropJoinPublicRoom(r)
                                        },
                                        accent = Candy.Grape,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }

                        ToggleRow(
                            icon = LucideIcons.Link2,
                            iconTint = Candy.Grape,
                            title = "Cross-Network Relay / Wormhole (Opt-In E2EE)",
                            subtitle = "Allow encrypted wormhole transfers across 5G cellular or isolated Wi-Fi",
                            checked = state.enableInternetRelayOptIn,
                            onCheckedChange = { optIn -> bridge.setRelaySettings(optIn, relayUrlDraft) },
                            showDivider = false,
                        )

                        Text("Relay Server (host:port)", style = ClearType.label, color = c.muted)
                        GlassTextField(
                            value = relayUrlDraft,
                            onValueChange = { relayUrlDraft = it.take(128) },
                            placeholder = "relay.nexsend.app:53321",
                        )

                        if (relayUrlDraft.trim() != state.relayServerUrl) {
                            GlassPill(
                                label = "Save Relay Server",
                                onClick = { bridge.setRelaySettings(state.enableInternetRelayOptIn, relayUrlDraft) },
                                accent = Candy.Sky,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        HorizontalDivider(color = c.hair)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Background battery reliability", style = ClearType.item, color = c.ink)
                                Text(
                                    text = if (ignoringBattery) "Unrestricted background transfers active"
                                    else "Battery saver may pause large screen-off transfers",
                                    style = ClearType.sub,
                                    color = c.muted,
                                )
                                Text(
                                    text = "Wake & Wi-Fi lock: ${if (state.powerLocksActive) "Held for active transfer" else "Standby (auto during transfer)"} • ${state.activeNetworkSummary}",
                                    style = ClearType.hint,
                                    color = Candy.Sky,
                                )
                            }
                            if (!ignoringBattery) {
                                GlassPill(
                                    label = "Allow",
                                    accent = Candy.Tangerine,
                                    onClick = {
                                        runCatching { context.startActivity(hwAdapter.buildBatteryOptimizationSettingsIntent()) }
                                        ignoringBattery = hwAdapter.isIgnoringBatteryOptimizations()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5b. Network & Discovery Diagnostics
        item(key = "diagnostics") {
            Section(title = "Network Diagnostics") {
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
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Check LAN interfaces", style = ClearType.item, color = c.ink)
                                Text(
                                    text = "Inspect UDP multicast & TCP listener health",
                                    style = ClearType.sub,
                                    color = c.muted,
                                )
                            }
                            GlassPill(
                                label = if (state.isRunningDiagnostics) "Checking..." else "Run Check",
                                enabled = !state.isRunningDiagnostics,
                                accent = Candy.Sky,
                                leading = if (state.isRunningDiagnostics) {
                                    { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White) }
                                } else null,
                                onClick = { bridge.runDiagnostics() },
                            )
                        }

                        state.diagnosticOverallHealthy?.let { healthy ->
                            val bannerTint = if (healthy) Candy.Lime else Candy.Tangerine
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(bannerTint.copy(alpha = if (c.isDark) 0.20f else 0.12f))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = if (healthy) "Network health checks passed" else "Attention needed on one or more network checks",
                                    style = ClearType.label,
                                    color = bannerTint,
                                )
                            }
                        }

                        state.diagnosticFindings.forEach { finding ->
                            val healthyFinding = finding.severity.equals("Healthy", ignoreCase = true)
                            val fColor = if (healthyFinding) Candy.Lime else Candy.Tangerine
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (c.isDark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.50f))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(finding.title, style = ClearType.item.copy(fontSize = 14.5.sp), color = c.ink, modifier = Modifier.weight(1f))
                                    Text(finding.severity, style = ClearType.label, color = fColor)
                                }
                                Text(finding.plainExplanation, style = ClearType.sub, color = c.muted)
                                finding.suggestedFix?.takeIf { it.isNotBlank() }?.let { fix ->
                                    Text("Tip: $fix", style = ClearType.hint, color = Candy.Sky)
                                }
                            }
                        }

                        if (state.diagnosticScrubbedLog.isNotBlank()) {
                            GlassPill(
                                label = "Copy Diagnostic Report",
                                leading = { Icon(LucideIcons.Copy, null, modifier = Modifier.size(16.dp)) },
                                onClick = { bridge.copyTextToClipboard("NexSend Diagnostics", state.diagnosticScrubbedLog) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        // 6. Trusted & Blocked Peers
        item(key = "trustedPeers") {
            Section(title = "Trusted & Blocked Peers (${savedTrustPeers.size})") {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (savedTrustPeers.isEmpty()) {
                            Text(
                                text = "No paired or blocked peer records yet. Trust or block a device from Connect to manage it here.",
                                style = ClearType.sub,
                                color = c.muted,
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
                                val badgeTint = when {
                                    isMyDevice -> Candy.Lime
                                    isTrusted -> Candy.Sky
                                    isBlocked -> Candy.Tomato
                                    else -> Candy.Grape
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .pressable(onClick = { trustDialogDevice = rec }, role = Role.Button)
                                        .padding(vertical = 8.dp, horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = rec.displayName,
                                                style = ClearType.item,
                                                color = c.ink,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            Text(
                                                text = badgeLabel,
                                                style = ClearType.hint.copy(fontWeight = FontWeight.Bold),
                                                color = badgeTint,
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(badgeTint.copy(alpha = if (c.isDark) 0.22f else 0.12f))
                                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                        Text(
                                            text = "${rec.platform} • ${rec.deviceId.take(12)}…",
                                            style = ClearType.hint,
                                            color = c.muted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (!isMyDevice && !isBlocked) {
                                        GlassChip(
                                            label = "My Device",
                                            selected = false,
                                            onClick = { bridge.setPeerTrust(rec.deviceId, "MyDevice") },
                                        )
                                    }
                                    GlassChip(
                                        label = "Manage",
                                        selected = true,
                                        onClick = { trustDialogDevice = rec },
                                        accent = Candy.Sky,
                                    )
                                }
                                if (idx < savedTrustPeers.lastIndex) {
                                    HorizontalDivider(color = c.hair)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 7. About & Exit
        item(key = "aboutAndExit") {
            WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        NexSendBrandMark(size = 46.dp)
                        Column(Modifier.weight(1f)) {
                            Text("NexSend", style = ClearType.card, color = c.ink)
                            Text("Version 0.1.0 • Encrypted LAN & Web Share", style = ClearType.sub, color = c.muted)
                        }
                    }
                    GlassPill(
                        label = "Stop Background Service & Exit",
                        onClick = onStopServiceAndExit,
                        accent = Candy.Tomato,
                        modifier = Modifier.fillMaxWidth(),
                    )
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
            onDismiss = { trustDialogDevice = null },
        )
    }
}
