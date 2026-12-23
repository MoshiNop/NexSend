@file:OptIn(ExperimentalLayoutApi::class)

package app.nexsend.ui.screens

import app.nexsend.ui.soft.softMonogram
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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

    val visibilityValues = listOf("Everyone", "ContactsOnly", "Hidden")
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
                    Text("Theme", style = SoftType.itemTitle, color = s.ink)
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
                            bridge.dispatchCommand(cmd.toString(), "Theme set to $mode")
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SoftChip(
                            label = "AMOLED Black",
                            selected = state.themeMode.equals("Amoled", ignoreCase = true),
                            onClick = {
                                val cmd = JSONObject().apply {
                                    put("command", "set_theme_preference")
                                    put("theme", "Amoled")
                                }
                                bridge.dispatchCommand(cmd.toString(), "Theme set to Amoled")
                            },
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            SoftChip(
                                label = "Dynamic",
                                selected = state.themeMode.equals("Dynamic", ignoreCase = true),
                                onClick = {
                                    val cmd = JSONObject().apply {
                                        put("command", "set_theme_preference")
                                        put("theme", "Dynamic")
                                    }
                                    bridge.dispatchCommand(cmd.toString(), "Theme set to Dynamic")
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

                SoftSettingDivider()
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Language", style = SoftType.itemTitle, color = s.ink)
                        if (state.isRtl || NexSendAndroidBridge.isRtlLocale(state.localeCode)) {
                            SoftPill(text = "RTL", tone = SoftPillTone.SoftOrange)
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NexSendAndroidBridge.SUPPORTED_LOCALES.forEach { (code, nativeLabel) ->
                            SoftChip(
                                label = nativeLabel,
                                selected = state.localeCode.equals(code, ignoreCase = true),
                                onClick = { bridge.setLocale(code) },
                            )
                        }
                    }
                }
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
                    subtitle = "Version 0.1.0 · Encrypted LAN & Web Share",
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
