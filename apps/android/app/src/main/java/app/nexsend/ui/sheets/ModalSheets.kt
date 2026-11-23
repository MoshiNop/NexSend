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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.VaultFileUiModel
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCodeBoxes
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftSegmentedControl
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.SoftSettingRow
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftSwitch
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
    onDismissForPicker: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val s = soft
    var noteText by rememberSaveable { mutableStateOf("") }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = if (targetPeerName != null) "Send to $targetPeerName" else "Send Something",
        subtitle = "Pick files, folders, media, clipboard, or type a quick note.",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SoftSendOptionTile(
                icon = LucideIcons.FileText,
                title = "Files",
                subtitle = "Any document",
                bg = SoftPalette.Lavender,
                onClick = {
                    onDismissForPicker()
                    onPickFiles()
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("send_pick_files"),
            )
            SoftSendOptionTile(
                icon = LucideIcons.Folder,
                title = "Folder",
                subtitle = "Delta sync tree",
                bg = SoftPalette.Butter,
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
                icon = LucideIcons.Image,
                title = "Photos",
                subtitle = "Photo Picker",
                bg = SoftPalette.Peach,
                onClick = {
                    onDismissForPicker()
                    onPickPhotos()
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("send_pick_photos"),
            )
            SoftSendOptionTile(
                icon = LucideIcons.Film,
                title = "Videos",
                subtitle = "Original quality",
                bg = SoftPalette.Mint,
                onClick = {
                    onDismissForPicker()
                    onPickVideos()
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("send_pick_videos"),
            )
        }

        SoftButton(
            label = "Paste from Clipboard",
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
            Text("Quick text note", style = SoftType.groupLabel, color = s.ink2)
            SoftTextField(
                value = noteText,
                onValueChange = { noteText = it },
                placeholder = "Type a link or note to send…",
                singleLine = false,
                minLines = 2,
                backgroundColor = s.canvas,
                modifier = Modifier.testTag("send_text_note_input"),
            )
            SoftButton(
                label = if (targetPeerName != null) "Send Note to $targetPeerName" else "Stage Text Note",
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
    icon: ImageVector,
    title: String,
    subtitle: String,
    bg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 96.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(bg)
            .softPressable(onClick = onClick)
            .semantics { contentDescription = "$title, $subtitle" }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.72f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = SoftPalette.OnPastelInk,
                modifier = Modifier.size(19.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = SoftType.itemTitle, color = SoftPalette.OnPastelInk)
            Text(subtitle, style = SoftType.meta, color = SoftPalette.OnPastelSub)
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
    val visModes = listOf("Hidden", "Favorites", "Everyone")
    val visIndex = visModes.indexOfFirst { it.equals(state.visibilityMode, ignoreCase = true) }.coerceAtLeast(0)

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Ready to Receive",
        subtitle = "${state.alias} • ${state.localIps.firstOrNull() ?: "Local Wi-Fi"}:${state.transferPort}",
    ) {
        SoftCard(
            backgroundColor = SoftPalette.Butter,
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
                    label = "Copy Pairing Code",
                    onClick = { bridge.copyTextToClipboard("Pairing Code", state.browserShareCode) },
                    variant = SoftButtonVariant.OnPastelInk,
                    leadingIcon = LucideIcons.Copy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Who can find this device", style = SoftType.groupLabel, color = s.ink2)
            SoftSegmentedControl(
                options = listOf("Off", "Favorites", "Everyone"),
                selectedIndex = visIndex,
                onSelect = { idx ->
                    val target = visModes[idx]
                    bridge.dispatchCommand(
                        JSONObject()
                            .put("command", "set_visibility_mode")
                            .put("mode", target)
                            .toString(),
                        "Visibility set to $target"
                    )
                },
                onCanvas = true,
                modifier = Modifier.fillMaxWidth(),
            )
            SoftButton(
                label = "Visible to Everyone for 10 min",
                onClick = {
                    bridge.dispatchCommand(
                        JSONObject().put("command", "enable_everyone_for_ten_minutes").toString(),
                        "Visible to everyone for 10 minutes"
                    )
                },
                variant = SoftButtonVariant.Primary,
                leadingIcon = LucideIcons.Radio,
                modifier = Modifier.fillMaxWidth(),
            )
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
        title = "Offline Direct & Hotspot",
        subtitle = "Transfer without a Wi-Fi router using Local-Only Hotspot, 5 GHz Wi-Fi Direct, or BLE Fast Beacon.",
    ) {
        SoftCard(
            backgroundColor = if (state.hotspotActive) SoftPalette.Butter else s.canvas,
            shape = RoundedCornerShape(22.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            val ink = if (state.hotspotActive) SoftPalette.OnPastelInk else s.ink
            val subInk = if (state.hotspotActive) SoftPalette.OnPastelSub else s.ink2
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Local-Only Hotspot", style = SoftType.sectionTitle, color = ink)
                        Text(
                            if (state.hotspotActive) "Other devices can scan the Wi-Fi QR to join" else "Creates a temporary ad-hoc Wi-Fi network",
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
                        text = "SSID: ${state.hotspotSsid}\nPass: ${state.hotspotPass}",
                        style = SoftType.mono,
                        color = ink,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftButton(
                            label = "Copy SSID",
                            onClick = { bridge.copyTextToClipboard("Hotspot SSID", state.hotspotSsid) },
                            variant = SoftButtonVariant.OnPastelWhite,
                            modifier = Modifier.weight(1f),
                        )
                        SoftButton(
                            label = "Copy Pass",
                            onClick = {
                                bridge.copyTextToClipboard("Hotspot Password", state.hotspotPass, isSensitive = true)
                            },
                            variant = SoftButtonVariant.OnPastelWhite,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                SoftButton(
                    label = if (state.hotspotActive) "Stop Hotspot" else "Start Local-Only Hotspot",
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
            backgroundColor = if (state.wifiDirectActive) SoftPalette.Mint else s.canvas,
            shape = RoundedCornerShape(22.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            val ink = if (state.wifiDirectActive) SoftPalette.OnPastelInk else s.ink
            val subInk = if (state.wifiDirectActive) SoftPalette.OnPastelSub else s.ink2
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
                                    "Direct P2P group owner running"
                                state.isStartingWifiDirect ->
                                    "Negotiating direct P2P group…"
                                else ->
                                    "High-speed Android-to-Android direct channel"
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftButton(
                            label = "Copy Group",
                            onClick = { bridge.copyTextToClipboard("Wi-Fi Direct SSID", state.wifiDirectSsid) },
                            variant = SoftButtonVariant.OnPastelWhite,
                            modifier = Modifier.weight(1f),
                        )
                        SoftButton(
                            label = "Copy Key",
                            onClick = {
                                bridge.copyTextToClipboard("Wi-Fi Direct Key", state.wifiDirectPass, isSensitive = true)
                            },
                            variant = SoftButtonVariant.OnPastelWhite,
                            modifier = Modifier.weight(1f),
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
                iconBg = SoftPalette.Sky,
                iconTint = SoftPalette.Cobalt,
                title = "BLE Fast Beacon",
                subtitle = when {
                    state.enableBluetoothDiscovery && state.bleDiscoveryActive ->
                        "BLE Fast Beacon advertising active"
                    state.enableBluetoothDiscovery ->
                        "BLE discovery enabled — initializing radio…"
                    else ->
                        "Advertise device presence over Bluetooth Low Energy"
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
                        contentDesc = "Toggle BLE Fast Beacon",
                    )
                },
            )
            SoftSettingDivider()
            SoftSettingRow(
                icon = LucideIcons.Wifi,
                iconBg = SoftPalette.Lavender,
                iconTint = SoftPalette.Indigo,
                title = "Android Wi-Fi Settings",
                subtitle = "Switch networks or connect to a peer hotspot",
                onClick = { bridge.openAndroidWifiSettings() },
            )
            SoftSettingDivider()
            SoftSettingRow(
                icon = LucideIcons.Bluetooth,
                iconBg = SoftPalette.Blush,
                iconTint = SoftPalette.Cocoa,
                title = "Android Bluetooth Settings",
                subtitle = "Manage system Bluetooth radios",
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

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Safe Vault",
        subtitle = if (state.vaultUnlocked) {
            "${state.vaultItems.size} encrypted file(s) • AES-256-GCM"
        } else if (state.vaultPinInitialized) {
            "Enter your PIN to decrypt and manage vault files."
        } else {
            "Create a 4–12 digit PIN to protect sensitive files."
        },
    ) {
        if (!state.vaultUnlocked) {
            SoftCard(
                backgroundColor = SoftPalette.Lavender,
                shape = RoundedCornerShape(22.dp),
                contentPadding = PaddingValues(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (state.vaultPinInitialized) "Unlock Vault" else "Set Up Vault PIN",
                        style = SoftType.sectionTitle,
                        color = SoftPalette.OnPastelInk,
                    )
                    SoftTextField(
                        value = pinInput,
                        onValueChange = {
                            pinInput = it.filter(Char::isDigit).take(12)
                            pinError = null
                        },
                        placeholder = "4–12 digit PIN",
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        backgroundColor = Color.White,
                        modifier = Modifier.testTag("vault_pin_input"),
                    )
                    pinError?.let { err ->
                        Text(err, style = SoftType.meta, color = s.bad)
                    }
                    SoftButton(
                        label = when {
                            unlocking -> "Verifying…"
                            state.vaultPinInitialized -> "Unlock Safe Vault"
                            else -> "Create PIN & Unlock"
                        },
                        onClick = {
                            if (pinInput.length < 4) {
                                pinError = "PIN must be at least 4 digits"
                                return@SoftButton
                            }
                            unlocking = true
                            bridge.setupOrUnlockSafeVaultAsync(pinInput) { ok ->
                                unlocking = false
                                if (ok) {
                                    pinInput = ""
                                    pinError = null
                                } else {
                                    pinError = "Incorrect PIN. Try again."
                                }
                            }
                        },
                        enabled = !unlocking && pinInput.length >= 4,
                        variant = SoftButtonVariant.OnPastelInk,
                        leadingIcon = LucideIcons.Lock,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vault_unlock_btn"),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SoftButton(
                    label = "Lock Files",
                    onClick = onPickFilesForVault,
                    variant = SoftButtonVariant.Primary,
                    leadingIcon = LucideIcons.Plus,
                    modifier = Modifier.weight(1f),
                )
                SoftButton(
                    label = "Lock Vault",
                    onClick = { bridge.lockSafeVaultSession() },
                    variant = SoftButtonVariant.Soft,
                    leadingIcon = LucideIcons.Lock,
                    modifier = Modifier.weight(1f),
                )
            }

            if (state.vaultItems.isEmpty()) {
                SoftEmptyState(
                    icon = LucideIcons.Lock,
                    title = "Safe Vault is empty",
                    subtitle = "Tap Lock Files above or move any received item here from the Files tab.",
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.vaultItems.forEach { item ->
                        SoftCard(
                            backgroundColor = s.canvas,
                            shape = RoundedCornerShape(18.dp),
                            contentPadding = PaddingValues(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(SoftPalette.Lavender),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = LucideIcons.Lock,
                                        contentDescription = null,
                                        tint = SoftPalette.OnPastelInk,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        style = SoftType.itemTitle,
                                        color = s.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${NexSendAndroidBridge.formatShortSize(item.sizeBytes)} • ${item.lockedAtFormatted}",
                                        style = SoftType.meta,
                                        color = s.ink2,
                                    )
                                }
                                SoftChip(
                                    label = "Export",
                                    selected = false,
                                    onClick = { bridge.unlockFromSafeVault(item, null) },
                                )
                                SoftChip(
                                    label = "Delete",
                                    selected = false,
                                    onClick = { pendingDelete = item },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { itemToDelete ->
        SoftSheetContainer(
            onDismiss = { pendingDelete = null },
            title = "Delete Encrypted File?",
            subtitle = "Permanently remove ${itemToDelete.name} from Safe Vault. This cannot be undone.",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SoftButton(
                    label = "Cancel",
                    onClick = { pendingDelete = null },
                    variant = SoftButtonVariant.Soft,
                    modifier = Modifier.weight(1f),
                )
                SoftButton(
                    label = "Delete Permanently",
                    onClick = {
                        bridge.deleteFromSafeVault(itemToDelete)
                        pendingDelete = null
                    },
                    variant = SoftButtonVariant.Danger,
                    modifier = Modifier.weight(1f),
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
        title = "Trash Bin",
        subtitle = "${state.trashItems.size} deleted item(s) • Restore or empty to free space.",
    ) {
        if (state.trashItems.isEmpty()) {
            SoftEmptyState(
                icon = LucideIcons.Trash2,
                title = "Trash is empty",
                subtitle = "Items deleted from NexSend appear here until you empty the bin.",
                iconBg = SoftPalette.Blush,
                iconTint = SoftPalette.Cocoa,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.trashItems.forEach { item ->
                    SoftCard(
                        backgroundColor = s.canvas,
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = SoftType.itemTitle,
                                    color = s.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${NexSendAndroidBridge.formatShortSize(item.sizeBytes)} • ${item.deletedAtFormatted}",
                                    style = SoftType.meta,
                                    color = s.ink2,
                                )
                            }
                            SoftChip(
                                label = "Restore",
                                selected = true,
                                onClick = { bridge.restoreFromTrash(item) },
                            )
                        }
                    }
                }
                SoftButton(
                    label = if (confirmEmpty) "Confirm Empty Trash" else "Empty Trash",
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
        title = "Send Installed Apps",
        subtitle = "${state.installedApps.size} user app(s) • Supports split APK bundles (.apks).",
    ) {
        SoftTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Filter installed apps…",
            leadingIcon = LucideIcons.Search,
            backgroundColor = s.canvas,
        )

        if (filteredApps.isEmpty()) {
            SoftEmptyState(
                icon = LucideIcons.Smartphone,
                title = "No matching apps",
                subtitle = "Try clearing the filter or installing user apps.",
                iconBg = SoftPalette.Sky,
                iconTint = SoftPalette.Cobalt,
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
                    val rowShape = RoundedCornerShape(18.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .clip(rowShape)
                            .background(if (checked) s.orangeSoft else s.canvas, rowShape)
                            .then(if (checked) Modifier.border(1.dp, s.orange, rowShape) else Modifier)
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
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(checkedColor = s.orange),
                        )
                        InstalledAppIconBadge(packageName = app.packageName)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.appName,
                                style = SoftType.itemTitle,
                                color = s.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${NexSendAndroidBridge.formatShortSize(app.sizeBytes)}$splitSuffix • ${app.packageName}",
                                style = SoftType.meta,
                                color = s.ink2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        SoftButton(
            label = when {
                staging -> "Packaging APKs…"
                selectedPackages.isEmpty() -> "Select Apps to Stage"
                else -> "Stage ${selectedPackages.size} App(s)"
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
                .background(SoftPalette.Sky),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LucideIcons.Smartphone,
                contentDescription = null,
                tint = SoftPalette.OnPastelInk,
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
    }

    LaunchedEffect(hasMediaPerm, hasContactsPerm, state.installedApps.size, state.vaultItems.size) {
        counts = bridge.queryLocalMediaCategoryCounts()
    }

    val targetPeerObj = remember(state.nearbyPeers, selectedTargetPeerId) {
        state.nearbyPeers.firstOrNull { it.deviceId == selectedTargetPeerId }
    }
    val hasAnySelection = includeContacts || includePhotos || includeVideos ||
        includeAudio || includeDocs || (includeApps && selectedAppPackages.isNotEmpty()) || includeVault

    SoftSheetContainer(
        onDismiss = { if (!state.isBuildingCloneBundle) onDismiss() },
        dismissOnScrim = !state.isBuildingCloneBundle,
        title = "Phone Clone",
        subtitle = "Stream contacts (.vcf), full media libraries, and user APKs directly to your target device without extra disk usage.",
    ) {
        if (!hasMediaPerm) {
            SoftCard(
                backgroundColor = SoftPalette.Butter,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Grant Media Access for Full Library Clone",
                        style = SoftType.itemTitle,
                        color = SoftPalette.OnPastelInk,
                    )
                    Text(
                        "Optional: allow library scan to include existing photos, videos, and audio in one tap.",
                        style = SoftType.meta,
                        color = SoftPalette.OnPastelSub,
                    )
                    SoftButton(
                        label = "Allow Media Library Scan",
                        onClick = {
                            val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                arrayOf(
                                    Manifest.permission.READ_MEDIA_IMAGES,
                                    Manifest.permission.READ_MEDIA_VIDEO,
                                    Manifest.permission.READ_MEDIA_AUDIO,
                                )
                            } else {
                                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                            }
                            mediaPermLauncher.launch(perms)
                        },
                        variant = SoftButtonVariant.OnPastelInk,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        if (state.nearbyPeers.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Target device", style = SoftType.groupLabel, color = s.ink2)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                iconBg = SoftPalette.Peach,
                iconTint = SoftPalette.Brown,
                title = "Contacts (.vcf)",
                count = counts["contacts"],
                checked = includeContacts,
                onToggle = { want ->
                    if (want && !hasContactsPerm) {
                        onRequestContactsPermission { granted ->
                            hasContactsPerm = granted
                            includeContacts = granted
                            if (!granted) {
                                bridge.showToast("Contacts permission denied — Contacts (.vcf) skipped")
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
                iconBg = SoftPalette.Lavender,
                iconTint = SoftPalette.Indigo,
                title = "Photos",
                count = counts["photos"],
                checked = includePhotos,
                onToggle = { includePhotos = it },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.Film,
                iconBg = SoftPalette.Butter,
                iconTint = SoftPalette.Ochre,
                title = "Videos",
                count = counts["videos"],
                checked = includeVideos,
                onToggle = { includeVideos = it },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.Headphones,
                iconBg = SoftPalette.Mint,
                iconTint = SoftPalette.Ok,
                title = "Audio & Music",
                count = counts["audio"],
                checked = includeAudio,
                onToggle = { includeAudio = it },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.FileText,
                iconBg = SoftPalette.Blush,
                iconTint = SoftPalette.Cocoa,
                title = "Documents & Downloads",
                count = counts["docs"],
                checked = includeDocs,
                onToggle = { includeDocs = it },
            )
            SoftSettingDivider()
            CloneToggleRow(
                icon = LucideIcons.Smartphone,
                iconBg = SoftPalette.Sky,
                iconTint = SoftPalette.Cobalt,
                title = "Installed Apps (${selectedAppPackages.size}/${state.installedApps.size})",
                count = state.installedApps.size,
                checked = includeApps,
                onToggle = { includeApps = it },
            )
            if (state.vaultItems.isNotEmpty()) {
                SoftSettingDivider()
                CloneToggleRow(
                    icon = LucideIcons.Lock,
                    iconBg = SoftPalette.Pink,
                    iconTint = SoftPalette.Plum,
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
                            Checkbox(
                                checked = picked,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = s.orange),
                            )
                            Text(
                                text = app.appName,
                                style = SoftType.itemTitle,
                                color = s.ink,
                                maxLines = 1,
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
                    color = s.orange,
                )
                Text(
                    text = state.cloneStatusText.ifBlank { "Streaming selected items…" },
                    style = SoftType.meta,
                    color = s.ink2,
                )
            }
        }

        SoftButton(
            label = when {
                state.isBuildingCloneBundle -> "Preparing Direct Stream…"
                targetPeerObj != null -> "Stream to ${targetPeerObj.displayName}"
                else -> "Stage Selected for Migration"
            },
            onClick = {
                bridge.startPhoneCloneMigration(
                    includeContacts = includeContacts,
                    includePhotos = includePhotos,
                    includeVideos = includeVideos,
                    includeAudio = includeAudio,
                    includeDocs = includeDocs,
                    includeApps = includeApps && selectedAppPackages.isNotEmpty(),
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
    onToggle: (Boolean) -> Unit,
) {
    SoftSettingRow(
        icon = icon,
        iconBg = iconBg,
        iconTint = iconTint,
        title = title,
        subtitle = count?.let { "$it item(s) detected" } ?: "Tap to include",
        trailing = {
            SoftSwitch(
                checked = checked,
                onCheckedChange = onToggle,
                contentDesc = "Include $title",
            )
        },
    )
}
