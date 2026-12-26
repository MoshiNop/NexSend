package app.nexsend.ui.screens

import app.nexsend.R
import app.nexsend.ui.theme.AppIcon
import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.art.SceneColors
import app.nexsend.ui.art.StillLandscape
import app.nexsend.ui.art.rememberMotionStill
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.TransformOrigin
import app.nexsend.ui.art.rememberSceneryListState
import androidx.compose.runtime.saveable.rememberSaveable
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.components.visibilitySummary
import app.nexsend.ui.components.trustLabel
import app.nexsend.ui.components.acceptLabel
import app.nexsend.ui.components.ReceiveChoices
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import app.nexsend.ui.soft.SoftEase
import app.nexsend.ui.soft.SoftLabel
import app.nexsend.ui.theme.SoftAccent
import app.nexsend.ui.theme.SoftSkin
import app.nexsend.ui.soft.softMonogram
import app.nexsend.ui.soft.softSeedTone
import app.nexsend.ui.soft.softPlatformIcon
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.TrustedDeviceUiModel
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.sheets.ClearDevicesSheet
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftAvatar
import app.nexsend.ui.soft.SoftGroupHeader
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftSectionHeader
import app.nexsend.ui.soft.SoftSegmentedControl
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.SoftSettingRow
import app.nexsend.ui.soft.SoftSettingValueChevron
import app.nexsend.ui.soft.SoftSubScreenTopBar
import app.nexsend.ui.soft.SoftSwitch
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import org.json.JSONObject

@Composable
fun SettingsScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenPhoneClone: () -> Unit,
    onOpenInfo: () -> Unit,
    onPickCustomDownloadFolder: () -> Unit,
    onStopServiceAndExit: () -> Unit = { bridge.stopServiceAndExit() },
    reduceMotion: Boolean = false,
    onToggleReduceMotion: ((Boolean) -> Unit)? = null,
) {
    val s = soft
    var showReceiveChoices by rememberSaveable { mutableStateOf(false) }
    var trustDialogDevice by remember { mutableStateOf<TrustedDeviceUiModel?>(null) }

    BackHandler(onBack = onBack)

    val savedTrustPeers = remember(state.trustedDevices) {
        state.trustedDevices.filter {
            !it.trustLevel.equals("Unknown", ignoreCase = true) || it.isFavorite
        }
    }

    // Your own devices and the blocked ones are not cleared together with the rest.
    val clearableDevices = remember(state.trustedDevices) {
        state.trustedDevices.filter { trustLabel(it.trustLevel) !in setOf("My device", "Blocked") }
    }
    var confirmClearDevices by remember { mutableStateOf(false) }

    val conflictValues = listOf("Rename", "Overwrite", "SkipIdentical")
    val conflictLabels = listOf("Keep both", "Replace", "Skip same")
    val selectedConflictIdx = conflictValues.indexOfFirst { it.equals(state.conflictResolutionPolicy, ignoreCase = true) }
        .takeIf { it >= 0 } ?: 0

    val primaryThemeValues = listOf("Light", "Dark", "System")
    val primaryThemeLabels = listOf("Light", "Dark", "Auto")
    val selectedThemeIdx = primaryThemeValues.indexOfFirst { it.equals(state.themeMode, ignoreCase = true) }

    LazyColumn(
        state = rememberSceneryListState(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Sub-Screen Top Bar
        item(key = "topBar") {
            SoftSubScreenTopBar(
                title = "Settings",
                onBack = onBack,
            )
        }

        // 2. Peach Device Identity Card (matches NexSend Soft reference)
        item(key = "identityCard") {
            SoftRiseIn(index = 0) {
                SoftCard(
                    backgroundColor = s.accentSoft,
                    shape = RoundedCornerShape(28.dp),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .softPressable(onClick = onOpenProfile)
                            .testTag("settings_identity_card"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SoftAvatar(
                            backgroundColor = s.accent,
                            iconTint = s.onAccent,
                            monogram = softMonogram(state.alias.ifBlank { "My Device" }),
                            size = 56.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.alias.ifBlank { "My Device" },
                                style = SoftType.tileTitle,
                                color = s.onAccentSoft,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "The name other devices see. Tap to change it.",
                                style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp),
                                color = s.onAccentSoft.copy(alpha = 0.76f),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            LucideIcons.ChevronRight,
                            contentDescription = "Edit device profile",
                            tint = s.onAccentSoft,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                }
            }
        }

        // 3. Receiving Group
        item(key = "receivingHeader") { SoftGroupHeader("Receiving") }
        item(key = "receivingGroup") {
            SoftSettingGroup {
                SoftSettingRow(
                    icon = LucideIcons.Radio,
                    iconBg = soft.mint,
                    iconTint = soft.mintInk,
                    title = "Who can find this device",
                    subtitle = visibilitySummary(state.visibilityMode, state.timerRemainingSecs),
                    onClick = { showReceiveChoices = true },
                    modifier = Modifier.testTag("settings_visibility_row"),
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Download,
                    iconBg = soft.butter,
                    iconTint = soft.butterInk,
                    title = "When files arrive",
                    subtitle = acceptLabel(state.quickSaveMode),
                    onClick = { showReceiveChoices = true },
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Folder,
                    iconBg = soft.sky,
                    iconTint = soft.skyInk,
                    title = "Save files to",
                    subtitle = state.downloadDir,
                    onClick = onPickCustomDownloadFolder,
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (state.customDownloadTreeUriString != null) {
                                SoftPill(
                                    text = "Reset",
                                    tone = SoftPillTone.Canvas,
                                    onClick = { bridge.resetDefaultDownloadFolder() },
                                )
                            }
                            Icon(LucideIcons.ChevronRight, null, tint = s.ink3, modifier = Modifier.size(18.dp))
                        }
                    },
                )
                if (state.customDownloadTreeUriString == null) {
                    SoftSettingDivider()
                    SoftSettingRow(
                        icon = LucideIcons.Image,
                        iconBg = soft.pink,
                        iconTint = soft.pinkInk,
                        title = "Show photos in the gallery",
                        subtitle = "Received photos, videos and music appear in your gallery apps",
                        trailing = {
                            SoftSwitch(
                                checked = state.saveToGallery,
                                contentDesc = "Save media to gallery",
                                onCheckedChange = { bridge.setSaveToGallery(it) },
                            )
                        },
                    )
                }
                SoftSettingDivider()
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("When a file with that name exists", style = SoftType.itemTitle, color = s.ink)
                    Spacer(Modifier.height(8.dp))
                    SoftSegmentedControl(
                        options = conflictLabels,
                        selectedIndex = selectedConflictIdx,
                        onCanvas = true,
                        onSelect = { idx ->
                            val cmd = JSONObject().apply {
                                put("command", "set_conflict_resolution_policy")
                                put("policy", conflictValues[idx])
                            }
                            bridge.dispatchCommand(cmd.toString(), "Files with the same name: ${conflictLabels[idx]}")
                        },
                    )
                }
            }
        }

        // 4. Privacy & Security Group
        item(key = "privacyHeader") { SoftGroupHeader("Privacy & security") }
        item(key = "privacyGroup") {
            SoftSettingGroup {
                SoftSettingRow(
                    icon = LucideIcons.ShieldCheck,
                    iconBg = soft.mint,
                    iconTint = soft.ok,
                    title = "Verify new devices",
                    subtitle = "Compare a 6-digit code the first time you connect",
                    trailing = {
                        SoftSwitch(
                            checked = state.requireSasOnFirstConnect,
                            contentDesc = "Verify new devices with a code",
                            onCheckedChange = { bridge.setRequireSasOnFirstConnect(it) },
                        )
                    },
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.EyeOff,
                    iconBg = soft.lavender,
                    iconTint = soft.lavenderInk,
                    title = "Private mode",
                    subtitle = "Keep no history of transfers",
                    trailing = {
                        SoftSwitch(
                            checked = state.privacyNoHistoryMode,
                            contentDesc = "Private mode",
                            onCheckedChange = { bridge.setPrivacyNoHistoryMode(it) },
                        )
                    },
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.ClipboardPaste,
                    iconBg = soft.butter,
                    iconTint = soft.butterInk,
                    title = "Clipboard sync",
                    subtitle = "Share copied text between the devices marked as My device",
                    trailing = {
                        SoftSwitch(
                            checked = state.enableClipboardSync,
                            contentDesc = "Enable clipboard sync",
                            onCheckedChange = { bridge.setClipboardSyncEnabled(it) },
                        )
                    },
                )
                if (state.enableClipboardSync) {
                    Box(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                        SoftButton(
                            label = "Send clipboard now",
                            leadingIcon = LucideIcons.ClipboardPaste,
                            variant = SoftButtonVariant.Ink,
                            onClick = { bridge.pushClipboardToMyDevices() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // Trusted & Blocked Peers Card
        item(key = "trustedHeader") {
            SoftSectionHeader(
                title = "Paired and blocked devices",
                trailing = if (clearableDevices.isEmpty()) null else {
                    {
                        SoftPill(
                            text = "Clear devices",
                            tone = SoftPillTone.Ghost,
                            onClick = { confirmClearDevices = true },
                        )
                    }
                },
            )
        }
        item(key = "trustedGroup") {
            Column {
                if (savedTrustPeers.isEmpty()) {
                    SoftCard(contentPadding = PaddingValues(16.dp)) {
                        Text(
                            text = "None yet. Devices you pair or block are listed here.",
                            style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp),
                            color = s.ink2,
                        )
                    }
                } else {
                    SoftSettingGroup {
                        savedTrustPeers.forEachIndexed { index, rec ->
                            if (index > 0) SoftSettingDivider()
                            val isBlocked = rec.trustLevel.equals("Blocked", ignoreCase = true)
                            val (toneBg, toneInk) = softSeedTone(rec.displayName)
                            SoftSettingRow(
                                icon = softPlatformIcon(rec.platform),
                                iconBg = if (isBlocked) s.muted else toneBg,
                                iconTint = if (isBlocked) s.ink2 else toneInk,
                                picture = {
                                    DevicePicture(rec.platform, rec.displayName, size = 46.dp, away = isBlocked)
                                },
                                title = rec.displayName,
                                subtitle = "${rec.platform} · ${trustLabel(rec.trustLevel)}",
                                onClick = { trustDialogDevice = rec },
                            )
                        }
                    }
                }
            }
        }

        // 5. Appearance Group (matches NexSend Soft reference — no legacy wallpaper/glass sliders)
        item(key = "appearanceHeader") { SoftGroupHeader("Appearance") }
        item(key = "appearanceGroup") {
            SoftSettingGroup {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Mode", style = SoftType.itemTitle, color = s.ink)
                    SoftSegmentedControl(
                        options = primaryThemeLabels,
                        selectedIndex = selectedThemeIdx,
                        onCanvas = true,
                        onSelect = { idx ->
                            val mode = primaryThemeValues[idx]
                            val cmd = JSONObject().apply {
                                put("command", "set_theme_preference")
                                put("theme", mode)
                            }
                            bridge.dispatchCommand(cmd.toString(), "Mode set to ${primaryThemeLabels[idx]}")
                        },
                    )
                }

                SoftSettingDivider()
                val activeSkin = SoftSkin.fromId(state.uiSkin)
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SoftTextWithPillRow(title = "Theme", value = activeSkin.label)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftSkin.entries.forEach { skin ->
                            SoftSkinSwatch(
                                skin = skin,
                                selected = skin == activeSkin,
                                onClick = {
                                    val cmd = JSONObject().apply {
                                        put("command", "set_appearance")
                                        put("skin", skin.id)
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Theme set to ${skin.label}")
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                SoftSettingDivider()
                val dynamicChosen = SoftAccent.isDynamic(state.uiAccent)
                val dynamicOffered = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                val activeAccent = SoftAccent.fromId(state.uiAccent)
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SoftTextWithPillRow(
                        title = "Accent",
                        value = if (dynamicChosen && dynamicOffered) "System colors" else activeAccent.label,
                    )
                    // One row at every width: the discs keep their size where there is room and
                    // shrink together where there is not.
                    val dotModifier = Modifier.weight(1f, fill = false).widthIn(max = 44.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SoftAccent.entries.forEach { accent ->
                            SoftAccentDot(
                                modifier = dotModifier,
                                color = accent.color(s.isDark),
                                checkColor = s.onAccent,
                                selected = accent == activeAccent && !(dynamicChosen && dynamicOffered),
                                label = "${accent.label} accent",
                                onClick = {
                                    val cmd = JSONObject().apply {
                                        put("command", "set_appearance")
                                        put("accent", accent.id)
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Accent set to ${accent.label}")
                                },
                            )
                        }
                        if (dynamicOffered) {
                            // The accent of the system's own colors (wallpaper colors on Android 12 and later).
                            SoftAccentDot(
                                modifier = dotModifier,
                                color = MaterialTheme.colorScheme.primary.takeIf { dynamicChosen } ?: s.ink3,
                                checkColor = if (dynamicChosen) s.onAccent else s.card,
                                selected = dynamicChosen,
                                label = "System colors accent",
                                icon = LucideIcons.Sparkles,
                                onClick = {
                                    val cmd = JSONObject().apply {
                                        put("command", "set_appearance")
                                        put("accent", SoftAccent.DYNAMIC_ID)
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Accent follows system colors")
                                },
                            )
                        }
                    }
                }

                SoftSettingDivider()
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("App icon", style = SoftType.itemTitle, color = s.ink)
                    val context = LocalContext.current
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppIconChoice(
                            label = "Original",
                            background = R.drawable.ic_launcher_background,
                            foreground = R.drawable.ic_launcher_foreground,
                            selected = !AppIcon.folded,
                            onClick = { AppIcon.setFolded(context, false) },
                            modifier = Modifier.weight(1f),
                        )
                        AppIconChoice(
                            label = "Folded",
                            background = R.drawable.ic_folded_background,
                            foreground = R.drawable.ic_folded_foreground,
                            selected = AppIcon.folded,
                            onClick = { AppIcon.setFolded(context, true) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = "The icon on your home screen changes when you leave the app.",
                        style = SoftType.meta,
                        color = s.ink2,
                    )
                }

                if (onToggleReduceMotion != null) {
                    SoftSettingDivider()
                    SoftSettingRow(
                        icon = LucideIcons.Sparkles,
                        iconBg = soft.peach,
                        iconTint = soft.peachInk,
                        title = "Reduce motion",
                        subtitle = "Fewer animations",
                        trailing = {
                            SoftSwitch(
                                checked = reduceMotion,
                                contentDesc = "Reduce motion",
                                onCheckedChange = onToggleReduceMotion,
                            )
                        },
                    )
                }

                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Bell,
                    iconBg = soft.sky,
                    iconTint = soft.skyInk,
                    title = "Notifications",
                    subtitle = "When files arrive or a browser asks to connect",
                    trailing = {
                        SoftSwitch(
                            checked = state.enableNotifications,
                            contentDesc = "Transfer notifications",
                            onCheckedChange = { bridge.setEnableNotifications(it) },
                        )
                    },
                )

                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Zap,
                    iconBg = soft.butter,
                    iconTint = soft.butterInk,
                    title = "Sound & haptics",
                    subtitle = "Sounds and vibration for buttons and transfers",
                    trailing = {
                        SoftSwitch(
                            checked = state.enableSoundAndHaptics,
                            contentDesc = "Sound and haptic feedback",
                            onCheckedChange = { bridge.setEnableSoundAndHaptics(it) },
                        )
                    },
                )

            }
        }

        // 6. More Group (Network, Phone Clone, About, Stop & Exit)
        item(key = "moreHeader") { SoftGroupHeader("More") }
        item(key = "moreGroup") {
            SoftSettingGroup {
                SoftSettingRow(
                    icon = LucideIcons.Wifi,
                    iconBg = soft.mint,
                    iconTint = soft.ok,
                    title = "Network and other apps",
                    subtitle = "Speed limits, LocalSend, PairDrop, relay, network check",
                    onClick = onOpenNetwork,
                    modifier = Modifier.testTag("settings_network_row"),
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.TabletSmartphone,
                    iconBg = soft.blush,
                    iconTint = soft.blushInk,
                    title = "Move to a new phone",
                    subtitle = "Contacts, photos, videos, music and apps",
                    onClick = onOpenPhoneClone,
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Info,
                    iconBg = soft.lavender,
                    iconTint = soft.lavenderInk,
                    title = "About NexSend",
                    subtitle = "Version, encryption, this device's fingerprint",
                    onClick = onOpenInfo,
                    trailing = { SoftSettingValueChevron("v0.1.0") },
                )
            }
        }

        item(key = "stopExit") {
            Spacer(Modifier.height(4.dp))
            SoftButton(
                label = "Stop NexSend and close",
                variant = SoftButtonVariant.Danger,
                large = true,
                onClick = onStopServiceAndExit,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_stop_exit_btn"),
            )
        }
    }

    if (showReceiveChoices) {
        SoftSheetContainer(onDismiss = { showReceiveChoices = false }, title = "Receiving") {
            ReceiveChoices(state, bridge)
        }
    }

    if (confirmClearDevices) {
        ClearDevicesSheet(
            devices = clearableDevices,
            onClear = { includePaired ->
                confirmClearDevices = false
                bridge.clearKnownDevices(includePaired)
            },
            onDismiss = { confirmClearDevices = false },
        )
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

/** A setting's name on the left and its current value, as a quiet label, on the right. */
@Composable
private fun SoftTextWithPillRow(title: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = SoftType.itemTitle, color = soft.ink, modifier = Modifier.weight(1f))
        SoftLabel(text = value, color = soft.ink3, maxLines = 1)
    }
}

/** A theme to pick, shown by its landscape. The view draws closer when it is the chosen one. */
@Composable
private fun SoftSkinSwatch(
    skin: SoftSkin,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    val still = rememberMotionStill()
    val edge by animateColorAsState(
        targetValue = if (selected) s.accent else s.line,
        animationSpec = tween(250, easing = SoftEase),
        label = "skinEdge",
    )
    val closer by animateFloatAsState(
        targetValue = if (selected) 1.16f else 1f,
        animationSpec = if (still) snap() else tween(700, easing = SoftEase),
        label = "skinZoom",
    )
    val scene = remember(skin, s.isDark, s.accent) { SceneColors(skin, s.isDark, s.accent, skin.canvas(s.isDark)) }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .border(1.5.dp, edge, RoundedCornerShape(16.dp))
            .softPressable(onClick = onClick)
            .semantics {
                contentDescription = "${skin.label} theme"
                role = Role.RadioButton
                this.selected = selected
            }
            .padding(start = 5.dp, end = 5.dp, top = 5.dp, bottom = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(82.dp)
                .clip(RoundedCornerShape(12.dp)),
        ) {
            StillLandscape(
                colors = scene,
                modifier = Modifier.graphicsLayer {
                    scaleX = closer
                    scaleY = closer
                    transformOrigin = TransformOrigin(0.62f, 0.5f)
                },
            )
        }
        SoftLabel(
            text = skin.label,
            color = if (selected) s.ink else s.ink3,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/** One of the two home screen icons, as a launcher shows it. */
@Composable
private fun AppIconChoice(
    label: String,
    background: Int,
    foreground: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    val edge by animateColorAsState(
        targetValue = if (selected) s.accent else s.line,
        animationSpec = tween(250, easing = SoftEase),
        label = "iconEdge",
    )
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .border(1.5.dp, edge, RoundedCornerShape(16.dp))
            .softPressable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "$label app icon"
                role = Role.RadioButton
                this.selected = selected
            }
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(13.dp)),
        ) {
            // An icon's outer edge is cut off by the launcher; the same share is cut here.
            for (layer in listOf(background, foreground)) {
                Image(
                    painter = painterResource(layer),
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.5f
                            scaleY = 1.5f
                        },
                )
            }
        }
        SoftLabel(
            text = label,
            color = if (selected) s.ink else s.ink3,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/** One accent to pick: a disc of the color, ringed and checked when it is the chosen one. */
@Composable
private fun SoftAccentDot(
    color: Color,
    checkColor: Color,
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val ring by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(250, easing = SoftEase),
        label = "accentRing",
    )
    // The touch target is taller than the disc, so a narrow disc is still easy to hit.
    Box(
        modifier = modifier
            .height(48.dp)
            .softPressable(onClick = onClick)
            .semantics {
                contentDescription = label
                role = Role.RadioButton
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .drawBehind {
                    // The ring sits outside the disc, with a gap of the card between them.
                    drawCircle(
                        color = color.copy(alpha = ring),
                        radius = size.minDimension / 2f - 1.dp.toPx(),
                        style = Stroke(2.dp.toPx()),
                    )
                }
                .padding(4.dp)
                .clip(CircleShape)
                .background(color),
            contentAlignment = Alignment.Center,
        ) {
            AccentDotMark(icon = icon, selected = selected, tint = checkColor, ring = ring)
        }
    }
}

@Composable
private fun AccentDotMark(icon: ImageVector?, selected: Boolean, tint: Color, ring: Float) {
    if (icon != null && !selected) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
    } else {
        // The check fades and grows in with the ring.
        Icon(
            LucideIcons.Check,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .size(16.dp)
                .graphicsLayer {
                    alpha = ring
                    scaleX = 0.5f + 0.5f * ring
                    scaleY = 0.5f + 0.5f * ring
                },
        )
    }
}
