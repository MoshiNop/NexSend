@file:OptIn(ExperimentalLayoutApi::class)

package app.nexsend.ui.sheets

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.MigrationCountKeys
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.VaultFileUiModel
import app.nexsend.service.StorageAccess
import app.nexsend.ui.art.FileCover
import app.nexsend.ui.art.FileKind
import app.nexsend.ui.art.FileKindCover
import app.nexsend.ui.art.PaperObject
import app.nexsend.ui.art.landing
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.components.ReceiveChoices
import app.nexsend.ui.components.countOf
import app.nexsend.ui.soft.SoftAvatar
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftCheckMark
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCodeBoxes
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftFileRow
import app.nexsend.ui.soft.SoftLabel
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftQuickAction
import app.nexsend.ui.soft.SoftQuickTileRow
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.SoftSettingRow
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftSwitch
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.soft.softSurface
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val appIconCache = LruCache<String, ImageBitmap>(64)

@Composable
fun SendPickerSheet(
    targetPeerName: String? = null,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPasteClipboard: () -> Unit,
    onSendTextNote: (String) -> Unit,
    onPickAudio: () -> Unit = {},
    onPickDocuments: () -> Unit = {},
    onPickApps: () -> Unit = {},
    onPickArchives: () -> Unit = {},
    onDismissForPicker: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val s = soft
    var noteText by rememberSaveable { mutableStateOf("") }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = if (targetPeerName != null) "Send to $targetPeerName" else "What do you want to send?",
        subtitle = if (targetPeerName != null) "It goes there as soon as you choose." else "Choose first. You pick the device next.",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SoftSendOptionTile(
                kind = FileKind.Page,
                sample = "a.pdf",
                order = 0,
                title = "Files",
                subtitle = "Any kind",
                onClick = {
                    onDismissForPicker()
                    onPickFiles()
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("send_pick_files"),
            )
            SoftSendOptionTile(
                kind = FileKind.Folder,
                sample = "",
                order = 1,
                title = "Folder",
                subtitle = "With everything in it",
                onClick = {
                    onDismissForPicker()
                    onPickFolder()
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("send_pick_folder"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SoftSendOptionTile(
                kind = FileKind.Photo,
                sample = "b",
                order = 2,
                title = "Photos",
                subtitle = "From your gallery",
                onClick = {
                    onDismissForPicker()
                    onPickPhotos()
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("send_pick_photos"),
            )
            SoftSendOptionTile(
                kind = FileKind.Video,
                sample = "",
                order = 3,
                title = "Videos",
                subtitle = "Original quality",
                onClick = {
                    onDismissForPicker()
                    onPickVideos()
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("send_pick_videos"),
            )
        }

        fun picker(action: () -> Unit): () -> Unit = {
            onDismissForPicker()
            action()
        }
        SoftQuickTileRow(
            actions = listOf(
                SoftQuickAction("Music", LucideIcons.Headphones, soft.pink, soft.pinkInk, "send_pick_audio", picker(onPickAudio)) { FileKindCover(FileKind.Audio, "", Modifier.landing(4), 46.dp) },
                SoftQuickAction("Docs", LucideIcons.FileText, soft.butter, soft.butterInk, "send_pick_documents", picker(onPickDocuments)) { FileKindCover(FileKind.Page, "a.txt", Modifier.landing(5), 46.dp) },
                SoftQuickAction("Apps", LucideIcons.LayoutGrid, soft.lavender, soft.lavenderInk, "send_pick_apps", picker(onPickApps)) { FileKindCover(FileKind.App, "", Modifier.landing(6), 46.dp) },
                SoftQuickAction("Archives", LucideIcons.FileArchive, soft.sky, soft.skyInk, "send_pick_archives", picker(onPickArchives)) { FileKindCover(FileKind.Archive, "", Modifier.landing(7), 46.dp) },
            ),
        )

        SoftButton(
            label = "Paste from clipboard",
            onClick = {
                onDismissForPicker()
                onPasteClipboard()
            },
            variant = SoftButtonVariant.Soft,
            leadingIcon = LucideIcons.ClipboardPaste,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("send_paste_clipboard"),
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftLabel("Text or link", caps = false)
            SoftTextField(
                value = noteText,
                onValueChange = { noteText = it },
                placeholder = "Type or paste here",
                singleLine = false,
                minLines = 2,
                backgroundColor = s.canvas,
                modifier = Modifier.testTag("send_text_note_input"),
            )
            SoftButton(
                label = if (targetPeerName != null) "Send text" else "Next",
                onClick = {
                    val clean = noteText.trim()
                    if (clean.isNotEmpty()) {
                        onSendTextNote(clean)
                        noteText = ""
                        onDismiss()
                    }
                },
                enabled = noteText.isNotBlank(),
                variant = SoftButtonVariant.Primary,
                leadingIcon = LucideIcons.Send,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("send_text_note_btn"),
            )
        }
    }
}

@Composable
private fun SoftSendOptionTile(
    kind: FileKind,
    sample: String,
    order: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 96.dp)
            .softSurface(soft.card, RoundedCornerShape(22.dp), soft.line)
            .softPressable(onClick = onClick)
            .semantics { contentDescription = "$title, $subtitle" }
            .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
            FileKindCover(kind, sample, Modifier.landing(order), 58.dp)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = SoftType.itemTitle, color = soft.ink)
            Text(subtitle, style = SoftType.meta, color = soft.ink2)
        }
    }
}

@Composable
fun ReceiveRadarSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit,
) {
    val s = soft

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Receive",
        subtitle = "Other devices see this one as ${state.alias}.",
    ) {
        ReceiveChoices(state, bridge)

        SoftLabel("Pair with a code", caps = false)
        SoftCard(
            backgroundColor = soft.butter,
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(18.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RealQrCodeView(
                    payload = state.localPairingUri.ifBlank { state.browserShareUrl },
                    modifier = Modifier.size(186.dp),
                )
                SoftCodeBoxes(
                    code = state.browserShareCode,
                    modifier = Modifier.fillMaxWidth(),
                )
                SoftButton(
                    label = "Copy code",
                    onClick = { bridge.copyTextToClipboard("Pairing Code", state.browserShareCode) },
                    variant = SoftButtonVariant.OnPastelInk,
                    leadingIcon = LucideIcons.Copy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

    }
}

@Composable
fun HotspotAndBluetoothSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit,
) {
    val s = soft
    val context = LocalContext.current

    val hotspotPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms.values.any { it }) {
            bridge.startGuidedHotspot()
        } else {
            bridge.showToast("Location / Nearby Wi-Fi permission is required for Local-Only Hotspot.")
        }
    }

    val wifiDirectPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms.values.any { it }) {
            bridge.startWifiDirect5GhzGroup()
        } else {
            bridge.showToast("Nearby Wi-Fi / Location permission is required for 5 GHz Wi-Fi Direct.")
        }
    }

    val blePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms.values.any { it }) {
            bridge.setBluetoothDiscoveryEnabled(true)
        } else {
            bridge.showToast("Bluetooth Nearby permission not granted — BLE Fast Beacon disabled.")
        }
    }

    fun nearbyWifiPerms(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.ACCESS_FINE_LOCATION)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun hasNearbyWifiPerm(): Boolean = nearbyWifiPerms().any {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun blePerms(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun hasBlePerm(): Boolean = blePerms().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "No Wi-Fi around?",
        subtitle = "This phone can make its own network, and the other device joins it.",
    ) {
        SoftCard(
            backgroundColor = if (state.hotspotActive) s.accentSoft else s.card,
            contentPadding = PaddingValues(16.dp),
        ) {
            val ink = if (state.hotspotActive) soft.ink else s.ink
            val subInk = if (state.hotspotActive) soft.ink2 else s.ink2
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Hotspot", style = SoftType.sectionTitle, color = ink)
                        Text(
                            if (state.hotspotActive) "Scan this code on the other device to join" else "Works with phones and computers",
                            style = SoftType.meta,
                            color = subInk,
                        )
                    }
                    SoftPill(
                        text = if (state.hotspotActive) "Active" else "Off",
                        tone = if (state.hotspotActive) SoftPillTone.Ink else SoftPillTone.Ghost,
                    )
                }

                if (state.hotspotActive && state.hotspotSsid.isNotBlank()) {
                    val wifiQr = "WIFI:T:WPA;S:${state.hotspotSsid};P:${state.hotspotPass};;"
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        RealQrCodeView(payload = wifiQr, modifier = Modifier.size(160.dp))
                    }
                    Text(
                        text = "Network: ${state.hotspotSsid}\nPassword: ${state.hotspotPass}",
                        style = SoftType.mono,
                        color = ink,
                    )
                    SoftButtonRow(
                        modifier = Modifier.fillMaxWidth(),
                        spacing = 8.dp,
                    ) {
                        SoftButton(
                            label = "Copy network name",
                            onClick = { bridge.copyTextToClipboard("Hotspot SSID", state.hotspotSsid) },
                            variant = SoftButtonVariant.OnPastelWhite,
                        )
                        SoftButton(
                            label = "Copy password",
                            onClick = {
                                bridge.copyTextToClipboard("Hotspot Password", state.hotspotPass, isSensitive = true)
                            },
                            variant = SoftButtonVariant.OnPastelWhite,
                        )
                    }
                }

                SoftButton(
                    label = if (state.hotspotActive) "Stop hotspot" else "Start hotspot",
                    onClick = {
                        if (state.hotspotActive) {
                            bridge.stopGuidedHotspot()
                        } else if (hasNearbyWifiPerm()) {
                            bridge.startGuidedHotspot()
                        } else {
                            hotspotPermLauncher.launch(nearbyWifiPerms())
                        }
                    },
                    variant = if (state.hotspotActive) SoftButtonVariant.OnPastelInk else SoftButtonVariant.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        SoftCard(
            backgroundColor = if (state.wifiDirectActive) s.accentSoft else s.card,
            contentPadding = PaddingValues(16.dp),
        ) {
            val ink = if (state.wifiDirectActive) soft.ink else s.ink
            val subInk = if (state.wifiDirectActive) soft.ink2 else s.ink2
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.wifiDirectActive && state.wifiDirectBandLabel.isNotBlank()) {
                                "${state.wifiDirectBandLabel} Wi-Fi Direct"
                            } else {
                                "5 GHz Wi-Fi Direct"
                            },
                            style = SoftType.sectionTitle,
                            color = ink,
                        )
                        Text(
                            text = when {
                                state.wifiDirectActive && state.wifiDirectGatewayIp.isNotBlank() ->
                                    "Gateway: ${state.wifiDirectGatewayIp}"
                                state.wifiDirectActive ->
                                    "Ready for the other phone to join"
                                state.isStartingWifiDirect ->
                                    "Starting…"
                                else ->
                                    "Fastest, between two Android phones"
                            },
                            style = SoftType.meta,
                            color = subInk,
                        )
                    }
                    SoftPill(
                        text = when {
                            state.wifiDirectActive -> "Active"
                            state.isStartingWifiDirect -> "Starting"
                            else -> "Off"
                        },
                        tone = if (state.wifiDirectActive) SoftPillTone.Ink else SoftPillTone.Ghost,
                    )
                }

                if (state.wifiDirectActive && state.wifiDirectSsid.isNotBlank()) {
                    Text(
                        text = "Group: ${state.wifiDirectSsid}\nKey: ${state.wifiDirectPass}",
                        style = SoftType.mono,
                        color = ink,
                    )
                    if (state.wifiDirectQr.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color.White, RoundedCornerShape(18.dp))
                                .padding(10.dp),
                        ) {
                            RealQrCodeView(
                                payload = state.wifiDirectQr,
                                modifier = Modifier.size(144.dp),
                            )
                        }
                    }
                    SoftButtonRow(
                        modifier = Modifier.fillMaxWidth(),
                        spacing = 8.dp,
                    ) {
                        SoftButton(
                            label = "Copy group",
                            onClick = { bridge.copyTextToClipboard("Wi-Fi Direct SSID", state.wifiDirectSsid) },
                            variant = SoftButtonVariant.OnPastelWhite,
                        )
                        SoftButton(
                            label = "Copy key",
                            onClick = {
                                bridge.copyTextToClipboard("Wi-Fi Direct Key", state.wifiDirectPass, isSensitive = true)
                            },
                            variant = SoftButtonVariant.OnPastelWhite,
                        )
                    }
                }

                if (state.isStartingWifiDirect) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = ink,
                        )
                        Text(
                            text = "Initializing Wi-Fi Direct group…",
                            style = SoftType.meta,
                            color = subInk,
                        )
                    }
                }

                SoftButton(
                    label = when {
                        state.wifiDirectActive -> "Stop Wi-Fi Direct"
                        state.isStartingWifiDirect -> "Starting Wi-Fi Direct…"
                        else -> "Start 5 GHz Wi-Fi Direct"
                    },
                    onClick = {
                        if (state.wifiDirectActive) {
                            bridge.stopWifiDirectGroup()
                        } else if (hasNearbyWifiPerm()) {
                            bridge.startWifiDirect5GhzGroup()
                        } else {
                            wifiDirectPermLauncher.launch(nearbyWifiPerms())
                        }
                    },
                    enabled = !state.isStartingWifiDirect,
                    variant = if (state.wifiDirectActive) SoftButtonVariant.OnPastelInk else SoftButtonVariant.Soft,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        SoftSettingGroup {
            SoftSettingRow(
                icon = LucideIcons.Bluetooth,
                iconBg = soft.sky,
                iconTint = soft.skyInk,
                title = "Find devices over Bluetooth",
                subtitle = when {
                    state.enableBluetoothDiscovery && state.bleDiscoveryActive ->
                        "On"
                    state.enableBluetoothDiscovery ->
                        "Starting…"
                    else ->
                        "Helps nearby phones see each other sooner"
                },
                trailing = {
                    SoftSwitch(
                        checked = state.enableBluetoothDiscovery,
                        onCheckedChange = { enabled ->
                            if (enabled && !hasBlePerm()) {
                                blePermLauncher.launch(blePerms())
                            } else {
                                bridge.setBluetoothDiscoveryEnabled(enabled)
                            }
                        },
                        contentDesc = "Find devices over Bluetooth",
                    )
                },
            )
            SoftSettingDivider()
            SoftSettingRow(
                icon = LucideIcons.Wifi,
                iconBg = soft.lavender,
                iconTint = soft.lavenderInk,
                title = "Wi-Fi settings",
                subtitle = "Change network or join the other phone's hotspot",
                onClick = { bridge.openAndroidWifiSettings() },
            )
            SoftSettingDivider()
            SoftSettingRow(
                icon = LucideIcons.Bluetooth,
                iconBg = soft.blush,
                iconTint = soft.blushInk,
                title = "Bluetooth settings",
                subtitle = "Turn Bluetooth on or off",
                onClick = { bridge.openAndroidBluetoothSettings() },
            )
        }
    }
}

@Composable
fun SafeVaultSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onPickFilesForVault: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = soft
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf<String?>(null) }
    var unlocking by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<VaultFileUiModel?>(null) }
    val pinMin = NexSendAndroidBridge.vaultPinMinLength(state.vaultPinInitialized)
    val pinMax = NexSendAndroidBridge.VAULT_PIN_MAX_LENGTH

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Safe Vault",
        subtitle = if (state.vaultUnlocked) {
            "${countOf(state.vaultItems.size, "encrypted file")} • AES-256-GCM"
        } else if (state.vaultPinInitialized) {
            "Enter your PIN to decrypt and manage vault files."
        } else {
            "Create a PIN of $pinMin to $pinMax digits to protect your files."
        },
    ) {
        if (!state.vaultUnlocked) {
            SoftCard(
                backgroundColor = soft.lavender,
                shape = RoundedCornerShape(22.dp),
                contentPadding = PaddingValues(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (state.vaultPinInitialized) "Unlock the vault" else "Choose a vault PIN",
                        style = SoftType.sectionTitle,
                        color = soft.ink,
                    )
                    SoftTextField(
                        value = pinInput,
                        onValueChange = {
                            pinInput = it.filter(Char::isDigit).take(pinMax)
                            pinError = null
                        },
                        placeholder = if (state.vaultPinInitialized) "Your PIN" else "$pinMin–$pinMax digit PIN",
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.testTag("vault_pin_input"),
                    )
                    pinError?.let { err ->
                        Text(err, style = SoftType.meta, color = s.bad)
                    }
                    SoftButton(
                        label = when {
                            unlocking -> "Verifying…"
                            state.vaultPinInitialized -> "Unlock"
                            else -> "Create PIN & Unlock"
                        },
                        onClick = {
                            unlocking = true
                            val vaultExisted = state.vaultPinInitialized
                            bridge.setupOrUnlockSafeVaultAsync(pinInput) { ok ->
                                unlocking = false
                                if (ok) {
                                    pinInput = ""
                                    pinError = null
                                } else {
                                    pinError = if (vaultExisted) {
                                        "Incorrect PIN. Try again."
                                    } else {
                                        "The PIN could not be set. Try again."
                                    }
                                }
                            }
                        },
                        enabled = !unlocking && pinInput.length >= pinMin,
                        variant = SoftButtonVariant.OnPastelInk,
                        leadingIcon = LucideIcons.Lock,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vault_unlock_btn"),
                    )
                }
            }
        } else {
            SoftButtonRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 8.dp,
            ) {
                SoftButton(
                    label = "Lock files",
                    onClick = onPickFilesForVault,
                    variant = SoftButtonVariant.Primary,
                    leadingIcon = LucideIcons.Plus,
                )
                SoftButton(
                    label = "Lock vault",
                    onClick = { bridge.lockSafeVaultSession() },
                    variant = SoftButtonVariant.Soft,
                    leadingIcon = LucideIcons.Lock,
                )
            }

            if (state.vaultItems.isEmpty()) {
                SoftEmptyState(
                    picture = PaperObject.Vault,
                    title = "Safe Vault is empty",
                    subtitle = "Tap Lock files above, or move any received item here from the Files tab.",
                    sceneHeight = 140.dp,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.vaultItems.forEach { item ->
                        SoftFileRow(
                            title = item.name,
                            meta = "${NexSendAndroidBridge.formatShortSize(item.sizeBytes)} • ${item.lockedAtFormatted}",
                            leading = {
                                SoftAvatar(
                                    backgroundColor = soft.lavender,
                                    icon = LucideIcons.Lock,
                                    iconTint = soft.lavenderInk,
                                    size = 44.dp,
                                )
                            },
                            actions = {
                                SoftPill(
                                    text = "Export",
                                    tone = SoftPillTone.Ghost,
                                    onClick = { bridge.unlockFromSafeVault(item, null) },
                                )
                                SoftPill(
                                    text = "Delete",
                                    tone = SoftPillTone.Bad,
                                    onClick = { pendingDelete = item },
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { itemToDelete ->
        SoftSheetContainer(
            onDismiss = { pendingDelete = null },
            title = "Delete this locked file?",
            subtitle = "Permanently remove ${itemToDelete.name} from Safe Vault. This cannot be undone.",
        ) {
            SoftButtonRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 8.dp,
            ) {
                SoftButton(
                    label = "Cancel",
                    onClick = { pendingDelete = null },
                    variant = SoftButtonVariant.Soft,
                )
                SoftButton(
                    label = "Delete forever",
                    onClick = {
                        bridge.deleteFromSafeVault(itemToDelete)
                        pendingDelete = null
                    },
                    variant = SoftButtonVariant.Danger,
                )
            }
        }
    }
}

@Composable
fun TrashRestoreSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit,
) {
    val s = soft
    var confirmEmpty by remember { mutableStateOf(false) }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Trash",
        subtitle = "${countOf(state.trashItems.size, "deleted file")}. Restore them, or empty the trash to free space.",
    ) {
        if (state.trashItems.isEmpty()) {
            SoftEmptyState(
                picture = PaperObject.Trash,
                title = "Trash is empty",
                subtitle = "Items deleted from NexSend appear here until you empty the bin.",
                sceneHeight = 140.dp,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.trashItems.forEach { item ->
                    SoftFileRow(
                        title = item.name,
                        meta = "${NexSendAndroidBridge.formatShortSize(item.sizeBytes)} • ${item.deletedAtFormatted}",
                        leading = { FileCover(item.name, size = 44.dp) },
                        actions = {
                            SoftPill(
                                text = "Restore",
                                tone = SoftPillTone.SoftOrange,
                                onClick = { bridge.restoreFromTrash(item) },
                            )
                        },
                    )
                }
                SoftButton(
                    label = if (confirmEmpty) "Yes, empty the trash" else "Empty trash",
                    onClick = {
                        if (confirmEmpty) {
                            bridge.emptyTrash()
                            confirmEmpty = false
                        } else {
                            confirmEmpty = true
                        }
                    },
                    variant = SoftButtonVariant.Danger,
                    leadingIcon = LucideIcons.Trash2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
fun AppsPickerSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onStagedApp: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = soft
    var query by rememberSaveable { mutableStateOf("") }
    var selectedPackages by remember { mutableStateOf(emptySet<String>()) }
    var staging by remember { mutableStateOf(false) }

    val filteredApps = remember(state.installedApps, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) state.installedApps
        else state.installedApps.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Send apps",
        subtitle = "${countOf(state.installedApps.size, "app")} on this phone",
    ) {
        SoftTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Search apps",
            leadingIcon = LucideIcons.Search,
            backgroundColor = s.canvas,
        )

        if (filteredApps.isEmpty()) {
            SoftEmptyState(
                picture = PaperObject.Apps,
                title = "No matching apps",
                subtitle = "Try clearing the filter or installing user apps.",
                sceneHeight = 140.dp,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filteredApps, key = { it.packageName }) { app ->
                    val checked = app.packageName in selectedPackages
                    val splitSuffix = if (app.splitApkPaths.isNotEmpty()) " • Split" else ""
                    val rowShape = RoundedCornerShape(20.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 64.dp)
                            .clip(rowShape)
                            .background(if (checked) s.accentSoft else s.card, rowShape)
                            .toggleable(
                                value = checked,
                                role = Role.Checkbox,
                                onValueChange = { isChecked ->
                                    selectedPackages = if (isChecked) {
                                        selectedPackages + app.packageName
                                    } else {
                                        selectedPackages - app.packageName
                                    }
                                },
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SoftCheckMark(checked = checked)
                        InstalledAppIconBadge(packageName = app.packageName)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.appName,
                                style = SoftType.itemTitle,
                                color = s.ink,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${NexSendAndroidBridge.formatShortSize(app.sizeBytes)}$splitSuffix • ${app.packageName}",
                                style = SoftType.meta,
                                color = s.ink2,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        SoftButton(
            label = when {
                staging -> "Preparing apps…"
                selectedPackages.isEmpty() -> "Choose apps"
                else -> "Add ${countOf(selectedPackages.size, "app")}"
            },
            onClick = {
                val chosen = state.installedApps.filter { it.packageName in selectedPackages }
                if (chosen.isNotEmpty()) {
                    staging = true
                    bridge.stageInstalledAppsBatch(chosen) {
                        staging = false
                        onStagedApp()
                        onDismiss()
                    }
                }
            },
            enabled = !staging && selectedPackages.isNotEmpty(),
            variant = SoftButtonVariant.Primary,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("apps_stage_btn"),
        )
    }
}

@Composable
internal fun InstalledAppIconBadge(packageName: String) {
    val context = LocalContext.current
    var iconBitmap by remember(packageName) { mutableStateOf(appIconCache.get(packageName)) }

    LaunchedEffect(packageName) {
        if (iconBitmap != null) return@LaunchedEffect
        iconBitmap = withContext(Dispatchers.IO) {
            appIconCache.get(packageName)?.let { return@withContext it }
            val loaded = runCatching {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                val w = drawable.intrinsicWidth.coerceIn(48, 128)
                val h = drawable.intrinsicHeight.coerceIn(48, 128)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                drawable.setBounds(0, 0, w, h)
                drawable.draw(canvas)
                bmp.asImageBitmap()
            }.getOrNull()
            if (loaded != null) appIconCache.put(packageName, loaded)
            loaded
        }
    }

    val bmp = iconBitmap
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = null,
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(soft.sky),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LucideIcons.Smartphone,
                contentDescription = null,
                tint = soft.ink,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
fun PhoneCloneSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onRequestContactsPermission: ((Boolean) -> Unit) -> Unit = { cb -> cb(bridge.hasContactsPermission()) },
    onBundleCreated: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = soft
    val context = LocalContext.current

    var includeContacts by rememberSaveable { mutableStateOf(false) }
    var includePhotos by rememberSaveable { mutableStateOf(true) }
    var includeVideos by rememberSaveable { mutableStateOf(true) }
    var includeAudio by rememberSaveable { mutableStateOf(true) }
    var includeDocs by rememberSaveable { mutableStateOf(true) }
    var includeApps by rememberSaveable { mutableStateOf(true) }
    var includeVault by rememberSaveable { mutableStateOf(false) }
    var showAppPickerList by rememberSaveable { mutableStateOf(false) }
    var selectedAppPackages by remember(state.installedApps) {
        mutableStateOf(state.installedApps.map { it.packageName }.toSet())
    }
    var selectedTargetPeerId by rememberSaveable {
        mutableStateOf(
            state.pendingTargetPeer?.deviceId
                ?: state.nearbyPeers.firstOrNull { it.trustLevel.equals("MyDevice", ignoreCase = true) }?.deviceId
                ?: state.nearbyPeers.firstOrNull()?.deviceId
                ?: ""
        )
    }

    var hasContactsPerm by remember { mutableStateOf(bridge.hasContactsPermission()) }
    var hasMediaPerm by remember {
        mutableStateOf(
            if (StorageAccess.isGranted(context)) {
                true
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
        )
    }
    var counts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasMediaPerm = result.values.any { it }
        if (!hasMediaPerm) bridge.showToast("No access given. You can allow it in the phone's settings")
    }
    val askForMedia = {
        mediaPermLauncher.launch(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_AUDIO,
                )
            } else {
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        )
    }
    // The switches say nothing true before the phone may look at its files, so access comes first.
    var goesOnWithoutMedia by rememberSaveable { mutableStateOf(false) }
    val showsChoices = hasMediaPerm || goesOnWithoutMedia

    LaunchedEffect(hasMediaPerm, hasContactsPerm, state.installedApps.size, state.vaultItems.size) {
        counts = bridge.queryLocalMediaCategoryCounts()
    }

    val targetPeerObj = remember(state.nearbyPeers, selectedTargetPeerId) {
        state.nearbyPeers.firstOrNull { it.deviceId == selectedTargetPeerId }
    }
    // A switch counts only when there is something behind it that the phone may read.
    fun taken(wanted: Boolean, key: String) = wanted && counts[key] != 0
    val takesPhotos = hasMediaPerm && taken(includePhotos, MigrationCountKeys.PHOTOS)
    val takesVideos = hasMediaPerm && taken(includeVideos, MigrationCountKeys.VIDEOS)
    val takesAudio = hasMediaPerm && taken(includeAudio, MigrationCountKeys.AUDIO)
    val takesDocs = taken(includeDocs, MigrationCountKeys.DOCUMENTS)
    val takesApps = includeApps && selectedAppPackages.isNotEmpty()
    val hasAnySelection = includeContacts || takesPhotos || takesVideos || takesAudio ||
        takesDocs || takesApps || includeVault

    SoftSheetContainer(
        onDismiss = { if (!state.isBuildingCloneBundle) onDismiss() },
        dismissOnScrim = !state.isBuildingCloneBundle,
        title = "Move to a new phone",
        subtitle = "Choose what to take along. It goes straight to the other phone.",
    ) {
        if (!showsChoices) {
            SoftCard(
                backgroundColor = soft.butter,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "First, let NexSend see your photos, videos and music",
                        style = SoftType.itemTitle,
                        color = soft.ink,
                    )
                    Text(
                        "Then you choose what to take along. Nothing is sent before you say so.",
                        style = SoftType.meta,
                        color = soft.ink2,
                    )
                    SoftButton(
                        label = "Allow access",
                        onClick = askForMedia,
                        variant = SoftButtonVariant.OnPastelInk,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("phone_clone_access_btn"),
                    )
                    SoftButton(
                        label = "Go on without them",
                        onClick = { goesOnWithoutMedia = true },
                        variant = SoftButtonVariant.OnPastelWhite,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("phone_clone_skip_btn"),
                    )
                }
            }
            return@SoftSheetContainer
        }

        if (state.nearbyPeers.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SoftLabel("Send to", caps = false)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.nearbyPeers.take(4).forEach { peer ->
                        SoftChip(
                            label = peer.displayName,
                            selected = peer.deviceId == selectedTargetPeerId,
                            onClick = { selectedTargetPeerId = peer.deviceId },
                        )
                    }
                }
            }
        }

        SoftSettingGroup {
            CloneToggleRow(
                icon = LucideIcons.UserRound,
                iconBg = soft.peach,
                iconTint = soft.peachInk,
                title = "Contacts",
                count = counts[MigrationCountKeys.CONTACTS].takeIf { hasContactsPerm },
                checked = includeContacts,
                onToggle = { want ->
                    if (want && !hasContactsPerm) {
                        onRequestContactsPermission { granted ->
                            hasContactsPerm = granted
                            includeContacts = granted
                            if (!granted) {
                                bridge.showToast("No access to contacts, so they stay here")
                            }
                        }
                    } else {
                        includeContacts = want
                    }
                },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.Image,
                iconBg = soft.lavender,
                iconTint = soft.lavenderInk,
                title = "Photos",
                count = counts[MigrationCountKeys.PHOTOS].takeIf { hasMediaPerm },
                checked = takesPhotos,
                needsAccess = !hasMediaPerm,
                onToggle = { if (hasMediaPerm) includePhotos = it else askForMedia() },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.Film,
                iconBg = soft.butter,
                iconTint = soft.butterInk,
                title = "Videos",
                count = counts[MigrationCountKeys.VIDEOS].takeIf { hasMediaPerm },
                checked = takesVideos,
                needsAccess = !hasMediaPerm,
                onToggle = { if (hasMediaPerm) includeVideos = it else askForMedia() },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.Headphones,
                iconBg = soft.mint,
                iconTint = soft.ok,
                title = "Music and audio",
                count = counts[MigrationCountKeys.AUDIO].takeIf { hasMediaPerm },
                checked = takesAudio,
                needsAccess = !hasMediaPerm,
                onToggle = { if (hasMediaPerm) includeAudio = it else askForMedia() },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.FileText,
                iconBg = soft.blush,
                iconTint = soft.blushInk,
                title = "Documents and downloads",
                count = counts[MigrationCountKeys.DOCUMENTS],
                checked = takesDocs,
                onToggle = { includeDocs = it },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.Smartphone,
                iconBg = soft.sky,
                iconTint = soft.skyInk,
                title = "Installed apps (${selectedAppPackages.size}/${state.installedApps.size})",
                count = state.installedApps.size,
                checked = includeApps,
                onToggle = { includeApps = it },
            )
            if (state.vaultItems.isNotEmpty()) {
                SoftSettingDivider()
                CloneToggleRow(
                    icon = LucideIcons.Lock,
                    iconBg = soft.pink,
                    iconTint = soft.pinkInk,
                    title = "Safe Vault (${state.vaultItems.size})",
                    count = state.vaultItems.size,
                    checked = includeVault,
                    onToggle = { includeVault = it },
                )
            }
        }

        if (includeApps && state.installedApps.isNotEmpty()) {
            SoftChip(
                label = if (showAppPickerList) "Hide app checklist" else "Choose specific apps (${selectedAppPackages.size})",
                selected = showAppPickerList,
                onClick = { showAppPickerList = !showAppPickerList },
            )
            if (showAppPickerList) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.installedApps.take(40).forEach { app ->
                        val picked = app.packageName in selectedAppPackages
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .toggleable(
                                    value = picked,
                                    role = Role.Checkbox,
                                    onValueChange = { c ->
                                        selectedAppPackages = if (c) {
                                            selectedAppPackages + app.packageName
                                        } else {
                                            selectedAppPackages - app.packageName
                                        }
                                    },
                                )
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SoftCheckMark(checked = picked)
                            Text(
                                text = app.appName,
                                style = SoftType.itemTitle,
                                color = s.ink,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = NexSendAndroidBridge.formatShortSize(app.sizeBytes),
                                style = SoftType.meta,
                                color = s.ink2,
                            )
                        }
                    }
                }
            }
        }

        if (state.isBuildingCloneBundle) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = s.accentText,
                )
                Text(
                    text = state.cloneStatusText.ifBlank { "Sending…" },
                    style = SoftType.meta,
                    color = s.ink2,
                )
            }
        }

        SoftButton(
            label = when {
                state.isBuildingCloneBundle -> "Preparing…"
                targetPeerObj != null -> "Send to ${targetPeerObj.displayName}"
                else -> "Add to send"
            },
            onClick = {
                bridge.startPhoneCloneMigration(
                    includeContacts = includeContacts,
                    includePhotos = takesPhotos,
                    includeVideos = takesVideos,
                    includeAudio = takesAudio,
                    includeDocs = takesDocs,
                    includeApps = takesApps,
                    selectedAppPackages = selectedAppPackages,
                    includeVault = includeVault,
                    targetPeer = targetPeerObj,
                    onFinished = { succeeded ->
                        if (succeeded) {
                            onBundleCreated()
                            onDismiss()
                        }
                    },
                )
            },
            enabled = !state.isBuildingCloneBundle && hasAnySelection,
            variant = SoftButtonVariant.Primary,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("phone_clone_start_btn"),
        )
    }
}

@Composable
private fun CloneToggleRow(
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
    count: Int?,
    checked: Boolean,
    needsAccess: Boolean = false,
    onToggle: (Boolean) -> Unit,
) {
    SoftSettingRow(
        icon = icon,
        iconBg = iconBg,
        iconTint = iconTint,
        title = title,
        subtitle = when {
            needsAccess -> "Needs access first"
            count == null -> "Tap to include"
            count == 0 -> "Nothing found"
            else -> "${countOf(count, "item")} found"
        },
        trailing = {
            SoftSwitch(
                checked = checked,
                onCheckedChange = onToggle,
                enabled = count != 0,
                contentDesc = "Include $title",
            )
        },
    )
}
