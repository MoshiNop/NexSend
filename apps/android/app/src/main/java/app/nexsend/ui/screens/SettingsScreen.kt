package app.nexsend.ui.screens

import androidx.compose.ui.graphics.Brush
import app.nexsend.bridge.CORE_VISIBILITY_MODES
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
import app.nexsend.ui.soft.SoftFileRow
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
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftAvatar
import app.nexsend.ui.soft.SoftGroupHeader
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftRiseIn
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
    var trustDialogDevice by remember { mutableStateOf<TrustedDeviceUiModel?>(null) }

    BackHandler(onBack = onBack)

    val savedTrustPeers = remember(state.trustedDevices) {
        state.trustedDevices.filter {
            !it.trustLevel.equals("Unknown", ignoreCase = true) || it.isFavorite
        }
    }

    val visibilityValues = CORE_VISIBILITY_MODES
    val visibilityLabels = listOf("Everyone", "Contacts", "Hidden")
    val selectedVisIdx = visibilityValues.indexOfFirst { it.equals(state.visibilityMode, ignoreCase = true) }
        .takeIf { it >= 0 } ?: 0

    val quickSaveValues = listOf("Off", "Favorites", "On")
    val quickSaveLabels = listOf("Off", "Trusted", "All")
    val selectedQuickSaveIdx = quickSaveValues.indexOfFirst { it.equals(state.quickSaveMode, ignoreCase = true) }
        .takeIf { it >= 0 } ?: 0

    val conflictValues = listOf("Rename", "Overwrite", "SkipIdentical")
    val conflictLabels = listOf("Rename", "Overwrite", "Skip")
    val selectedConflictIdx = conflictValues.indexOfFirst { it.equals(state.conflictResolutionPolicy, ignoreCase = true) }
        .takeIf { it >= 0 } ?: 0

    val primaryThemeValues = listOf("Light", "Dark", "System")
    val primaryThemeLabels = listOf("Light", "Dark", "Auto")
    val selectedThemeIdx = primaryThemeValues.indexOfFirst { it.equals(state.themeMode, ignoreCase = true) }

    LazyColumn(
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
                                text = "${state.localIps.firstOrNull() ?: "Local LAN"} · Port ${state.transferPort}",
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

                    Spacer(Modifier.height(14.dp))

                    SoftSegmentedControl(
                        options = visibilityLabels,
                        selectedIndex = selectedVisIdx,
                        onPastel = true,
                        onSelect = { idx ->
                            val visValue = visibilityValues[idx]
                            val cmd = JSONObject().apply {
                                put("command", "set_visibility_mode")
                                put("mode", visValue)
                            }
                            bridge.dispatchCommand(cmd.toString(), "Visibility set to ${visibilityLabels[idx]}")
                        },
                    )
                }
            }
        }

        // 3. Receiving Group
        item(key = "receivingHeader") { SoftGroupHeader("Receiving") }
        item(key = "receivingGroup") {
            SoftSettingGroup {
                SoftSettingRow(
                    icon = LucideIcons.Folder,
                    iconBg = soft.sky,
                    iconTint = soft.skyInk,
                    title = "Save location",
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
                        title = "Media to gallery",
                        subtitle = "Photos, videos & music saved to MediaStore",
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
                    Text("Quick Save", style = SoftType.itemTitle, color = s.ink)
                    Text("Auto-accept incoming files without asking", style = SoftType.meta, color = s.ink2)
                    Spacer(Modifier.height(8.dp))
                    SoftSegmentedControl(
                        options = quickSaveLabels,
                        selectedIndex = selectedQuickSaveIdx,
                        onCanvas = true,
                        onSelect = { idx ->
                            val cmd = JSONObject().apply {
                                put("command", "set_quick_save_mode")
                                put("mode", quickSaveValues[idx])
                            }
                            bridge.dispatchCommand(cmd.toString(), "Quick Save set to ${quickSaveLabels[idx]}")
                        },
                    )
                }
                SoftSettingDivider()
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("Duplicate files", style = SoftType.itemTitle, color = s.ink)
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
                            bridge.dispatchCommand(cmd.toString(), "Conflict policy set to ${conflictLabels[idx]}")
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
                    subtitle = "Confirm 6-digit SAS code & emojis on first connect",
                    trailing = {
                        SoftSwitch(
                            checked = state.requireSasOnFirstConnect,
                            contentDesc = "Verify new devices with SAS code",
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
                    subtitle = "Don't record transfer history",
                    trailing = {
                        SoftSwitch(
                            checked = state.privacyNoHistoryMode,
                            contentDesc = "Private mode no history",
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
                    subtitle = "Encrypted plain-text sync with My Devices",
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
                            label = "Sync Clipboard to My Devices",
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
        item(key = "trustedHeader") { SoftGroupHeader("Trusted & blocked peers (${savedTrustPeers.size})") }
        item(key = "trustedGroup") {
            Column {
                if (savedTrustPeers.isEmpty()) {
                    SoftCard(contentPadding = PaddingValues(16.dp)) {
                        Text(
                            text = "No paired or blocked peer records yet. Trust or block a device from Connect to manage it here.",
                            style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp),
                            color = s.ink2,
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        savedTrustPeers.forEach { rec ->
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
                            val badgeTone = when {
                                isMyDevice -> SoftPillTone.Ok
                                isTrusted -> SoftPillTone.SoftOrange
                                isBlocked -> SoftPillTone.Bad
                                else -> SoftPillTone.Canvas
                            }
                            val (toneBg, toneInk) = softSeedTone(rec.displayName)
                            SoftFileRow(
                                title = rec.displayName,
                                meta = "${rec.platform} · ${rec.deviceId.take(12)}…",
                                onClick = { trustDialogDevice = rec },
                                leading = {
                                    SoftAvatar(
                                        backgroundColor = if (isBlocked) s.muted else toneBg,
                                        icon = softPlatformIcon(rec.platform),
                                        iconTint = if (isBlocked) s.ink2 else toneInk,
                                        size = 44.dp,
                                    )
                                },
                                trailing = { SoftPill(text = badgeLabel, tone = badgeTone) },
                                actions = {
                                    SoftPill(
                                        text = "Manage",
                                        tone = SoftPillTone.Ghost,
                                        onClick = { trustDialogDevice = rec },
                                    )
                                    if (!isMyDevice && !isBlocked) {
                                        SoftPill(
                                            text = "Mark as My Device",
                                            tone = SoftPillTone.Ghost,
                                            onClick = { bridge.setPeerTrust(rec.deviceId, "MyDevice") },
                                        )
                                    }
                                },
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

                if (onToggleReduceMotion != null) {
                    SoftSettingDivider()
                    SoftSettingRow(
                        icon = LucideIcons.Sparkles,
                        iconBg = soft.peach,
                        iconTint = soft.peachInk,
                        title = "Reduce motion",
                        subtitle = "Calm transitions & disable floating radar bob",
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
                    subtitle = "Heads-up alerts for incoming files & browser requests",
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
                    subtitle = "Tactile feedback on buttons, pairing & transfers",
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
                    title = "Network and compatibility",
                    subtitle = "Ports ${state.discoveryPort} / ${state.transferPort} · speed limits, LocalSend, PairDrop & diagnostics",
                    onClick = onOpenNetwork,
                    modifier = Modifier.testTag("settings_network_row"),
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.TabletSmartphone,
                    iconBg = soft.blush,
                    iconTint = soft.blushInk,
                    title = "Device migration",
                    subtitle = "Transfer contacts, media & apps to a new phone",
                    onClick = onOpenPhoneClone,
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Info,
                    iconBg = soft.lavender,
                    iconTint = soft.lavenderInk,
                    title = "About NexSend",
                    subtitle = "Encrypted LAN & Web Share",
                    onClick = onOpenInfo,
                    trailing = { SoftSettingValueChevron("v0.1.0") },
                )
            }
        }

        item(key = "stopExit") {
            Spacer(Modifier.height(4.dp))
            SoftButton(
                label = "Stop Background Service & Exit",
                variant = SoftButtonVariant.Danger,
                large = true,
                onClick = onStopServiceAndExit,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_stop_exit_btn"),
            )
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

/**
 * A small picture of a surface palette: its page washed with the palette's own hue, a card on it
 * and a stroke of the accent.
 */
@Composable
private fun SoftSkinSwatch(
    skin: SoftSkin,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    val edge by animateColorAsState(
        targetValue = if (selected) s.accent else s.line,
        animationSpec = tween(250, easing = SoftEase),
        label = "skinEdge",
    )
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
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(
                    Brush.linearGradient(
                        0f to skin.wash(s.isDark),
                        1f to skin.canvas(s.isDark),
                    ),
                )
                .border(1.dp, s.line, RoundedCornerShape(11.dp)),
        ) {
            Box(
                modifier = Modifier
                    .padding(start = 7.dp, end = 7.dp, top = 8.dp)
                    .fillMaxWidth()
                    .height(19.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(skin.card(s.isDark))
                    .border(1.dp, s.line, RoundedCornerShape(6.dp)),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 7.dp, bottom = 8.dp)
                    .size(width = 22.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(s.accent),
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
