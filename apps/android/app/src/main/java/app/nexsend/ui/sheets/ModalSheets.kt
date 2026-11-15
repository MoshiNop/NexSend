@file:OptIn(ExperimentalMaterial3Api::class)

package app.nexsend.ui.sheets

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.BrowserUploadApprovalUiModel
import app.nexsend.bridge.BrowserVisitorApprovalUiModel
import app.nexsend.bridge.IncomingTextUiModel
import app.nexsend.bridge.IncomingTransferPromptUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.SasPairingPromptUiModel
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.theme.LocalNexSendColors
import org.json.JSONObject

@Composable
private fun NexSendSheetContainer(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = androidx.compose.ui.graphics.Color(0xFF080E1E).copy(alpha = 0.52f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close $title")
                }
            }
            content()
        }
    }
}

@Composable
fun SendPickerSheet(
    targetPeerName: String? = null,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPasteClipboard: () -> Unit,
    onSendTextNote: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var quickNote by remember { mutableStateOf("") }

    NexSendSheetContainer(
        title = if (!targetPeerName.isNullOrBlank()) "Send to $targetPeerName" else "Send files or notes",
        subtitle = if (!targetPeerName.isNullOrBlank()) {
            "Pick files to stage and send straight to $targetPeerName."
        } else {
            "Stage items into your transfer queue without leaving this screen."
        },
        onDismiss = onDismiss
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = { onDismiss(); onPickFiles() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Any Files")
            }
            FilledTonalButton(
                onClick = { onDismiss(); onPickFolder() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Folder")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = { onDismiss(); onPickPhotos() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Photo, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Photos")
            }
            FilledTonalButton(
                onClick = { onDismiss(); onPickVideos() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Video, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Videos")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { onPasteClipboard(); onDismiss() },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Paste, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Paste Clipboard")
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Text("Quick Text Note", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = quickNote,
            onValueChange = { quickNote = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Message or link to stage") },
            minLines = 2,
            maxLines = 5
        )
        Button(
            onClick = {
                val trimmed = quickNote.trim()
                if (trimmed.isNotEmpty()) {
                    onSendTextNote(trimmed)
                    onDismiss()
                }
            },
            enabled = quickNote.isNotBlank(),
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Stage Text Note")
        }
    }
}

@Composable
fun ReceiveRadarSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    val primaryIp = state.localIps.firstOrNull() ?: "127.0.0.1"
    val pkParam = if (state.publicKeyHex.isNotBlank()) "&pk=${state.publicKeyHex}" else ""
    val fallbackQr = "nexsend://pair?ip=$primaryIp&port=${state.transferPort}&id=${state.deviceId}$pkParam&name=${Uri.encode(state.alias)}&code=${state.browserShareCode}"
    val qrPayload = state.localPairingUri.ifBlank { fallbackQr }

    NexSendSheetContainer(
        title = "Receive files",
        subtitle = "Keep this device visible on your LAN or let senders scan your QR.",
        onDismiss = onDismiss
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(androidx.compose.ui.graphics.Color(0xFF0B1224))
                        .border(1.dp, androidx.compose.ui.graphics.Color(0xFF38BDF8).copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                        .padding(10.dp)
                ) {
                    RealQrCodeView(
                        payload = qrPayload,
                        modifier = Modifier.size(120.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(state.alias, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "Endpoint: $primaryIp:${state.transferPort}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Pairing Code: ${state.browserShareCode} • FP: ${state.fingerprintHex.take(16)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Verify the 6-digit SAS code or 4 emojis match the sender on incoming transfers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Text("Discovery Visibility", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                "Everyone" to "Everyone",
                "ContactsOnly" to "Trusted Only",
                "Hidden" to "Hidden"
            ).forEach { (modeValue, modeLabel) ->
                FilterChip(
                    selected = state.visibilityMode.equals(modeValue, ignoreCase = true),
                    onClick = {
                        bridge.dispatchCommand(
                            JSONObject()
                                .put("command", "set_visibility_mode")
                                .put("mode", modeValue)
                                .toString(),
                            "Visibility: $modeLabel"
                        )
                    },
                    label = { Text(modeLabel) },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                )
            }
        }

        Button(
            onClick = {
                bridge.dispatchCommand(
                    JSONObject().put("command", "enable_everyone_for_ten_minutes").toString(),
                    "Visible to nearby devices for 10 minutes"
                )
            },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) {
            val suffix = state.timerRemainingSecs?.let { " (${it}s left)" } ?: ""
            Text("Enable 10-Min Visible Mode$suffix")
        }
    }
}

@Composable
fun HotspotAndBluetoothSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val hotspotPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            bridge.dispatchCommand(
                JSONObject().put("command", "start_guided_hotspot").toString(),
                "Starting local hotspot..."
            )
        } else {
            bridge.showToast("Location / Nearby Wi-Fi permission is required for Local-Only Hotspot.")
        }
    }

    NexSendSheetContainer(
        title = "Wi-Fi Hotspot & Nearby Wake",
        subtitle = "Offline peer-to-peer Wi-Fi AP and Bluetooth LE wake beacon.",
        onDismiss = onDismiss
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (state.hotspotActive) "Local-Only Hotspot Active" else "Local-Only Hotspot Inactive",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (state.hotspotActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "SSID: ${state.hotspotSsid}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                )
                Text(
                    text = "Passphrase: ${state.hotspotPass}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                )
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Text(
                        text = "Android 12 and earlier require Location permission to start a Local-Only Hotspot.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (state.hotspotActive) {
                                bridge.dispatchCommand(
                                    JSONObject().put("command", "stop_guided_hotspot").toString(),
                                    "Stopping hotspot..."
                                )
                            } else {
                                val requiredPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    Manifest.permission.NEARBY_WIFI_DEVICES
                                } else {
                                    Manifest.permission.ACCESS_FINE_LOCATION
                                }
                                if (ContextCompat.checkSelfPermission(context, requiredPerm) == PackageManager.PERMISSION_GRANTED) {
                                    bridge.dispatchCommand(
                                        JSONObject().put("command", "start_guided_hotspot").toString(),
                                        "Starting local hotspot..."
                                    )
                                } else {
                                    hotspotPermLauncher.launch(requiredPerm)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (state.hotspotActive) "Stop Hotspot" else "Start Hotspot")
                    }
                    OutlinedButton(
                        onClick = { bridge.copyTextToClipboard("Hotspot Password", state.hotspotPass) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Copy Key")
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = { bridge.openAndroidWifiSettings() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Wi-Fi Settings")
            }
            FilledTonalButton(
                onClick = { bridge.openAndroidBluetoothSettings() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Bluetooth Settings")
            }
        }
    }
}

@Composable
fun SafeVaultSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onPickFilesForVault: () -> Unit,
    onDismiss: () -> Unit
) {
    var pinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var pinFeedback by remember { mutableStateOf<String?>(null) }

    NexSendSheetContainer(
        title = "Safe Vault",
        subtitle = "PBKDF2 + AES-256-GCM encrypted local file locker.",
        onDismiss = onDismiss
    ) {
        if (!state.vaultPinInitialized) {
            Text(
                text = "Create a numeric PIN (4+ digits) to initialize your Safe Vault.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = pinInput,
                onValueChange = { pinInput = it.filter(Char::isDigit).take(12) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("New Vault PIN") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true
            )
            OutlinedTextField(
                value = confirmPinInput,
                onValueChange = { confirmPinInput = it.filter(Char::isDigit).take(12) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Confirm Vault PIN") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true
            )
            if (!pinFeedback.isNullOrBlank()) {
                Text(pinFeedback!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = {
                    when {
                        pinInput.length < 4 -> pinFeedback = "PIN must be at least 4 digits."
                        pinInput != confirmPinInput -> pinFeedback = "PINs do not match."
                        else -> {
                            pinFeedback = null
                            bridge.setupOrUnlockSafeVaultAsync(pinInput) { ok ->
                                if (ok) {
                                    pinFeedback = null
                                    pinInput = ""
                                    confirmPinInput = ""
                                } else {
                                    pinFeedback = "Could not initialize Safe Vault. Check PIN and try again."
                                }
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Create & Unlock Vault")
            }
        } else if (!state.vaultUnlocked) {
            Text(
                text = "Enter your Vault PIN to decrypt and manage locked files.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = pinInput,
                onValueChange = { pinInput = it.filter(Char::isDigit).take(12) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Vault PIN") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true
            )
            if (!pinFeedback.isNullOrBlank()) {
                Text(pinFeedback!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = {
                    bridge.setupOrUnlockSafeVaultAsync(pinInput) { ok ->
                        pinFeedback = if (ok) null else "Incorrect PIN or rate-limited — check status notice."
                        if (ok) pinInput = ""
                    }
                },
                enabled = pinInput.length >= 4,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Unlock Safe Vault")
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onPickFilesForVault,
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Pick File to Encrypt")
                }
                OutlinedButton(
                    onClick = { bridge.lockSafeVaultSession() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Lock Vault")
                }
            }

            if (state.vaultItems.isEmpty()) {
                Text(
                    "Your Safe Vault is unlocked and empty.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                var confirmDeleteVaultItem by remember {
                    mutableStateOf<app.nexsend.bridge.VaultFileUiModel?>(null)
                }
                state.vaultItems.forEach { item ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${NexSendAndroidBridge.formatShortSize(item.sizeBytes)} • ${item.lockedAtFormatted}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(
                                onClick = { bridge.unlockFromSafeVault(item, null) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Export")
                            }
                            TextButton(
                                onClick = { confirmDeleteVaultItem = item },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Delete", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                confirmDeleteVaultItem?.let { itemToDelete ->
                    AlertDialog(
                        onDismissRequest = { confirmDeleteVaultItem = null },
                        title = { Text("Delete from Safe Vault?", fontWeight = FontWeight.Bold) },
                        text = {
                            Text("Permanently remove encrypted file \"${itemToDelete.name}\"? This cannot be undone.")
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    bridge.deleteFromSafeVault(itemToDelete)
                                    confirmDeleteVaultItem = null
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                )
                            ) {
                                Text("Delete Permanently")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmDeleteVaultItem = null }) {
                                Text("Cancel")
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun TrashRestoreSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    var confirmEmpty by remember { mutableStateOf(false) }

    NexSendSheetContainer(
        title = "Trash Bin (${state.trashItems.size})",
        subtitle = "Deleted Received Files stay recoverable here until permanently cleared.",
        onDismiss = onDismiss
    ) {
        if (state.trashItems.isEmpty()) {
            Text(
                "Trash Bin is empty.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            state.trashItems.forEach { item ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${NexSendAndroidBridge.formatShortSize(item.sizeBytes)} • ${item.deletedAtFormatted}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalButton(
                            onClick = { bridge.restoreFromTrash(item) },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                        ) {
                            Text("Restore")
                        }
                    }
                }
            }

            if (!confirmEmpty) {
                OutlinedButton(
                    onClick = { confirmEmpty = true },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Empty Trash", color = MaterialTheme.colorScheme.error)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { confirmEmpty = false },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            confirmEmpty = false
                            bridge.emptyTrash()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Confirm Empty", color = MaterialTheme.colorScheme.onError)
                    }
                }
            }
        }
    }
}

@Composable
fun AppsPickerSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onStagedApp: () -> Unit,
    onDismiss: () -> Unit
) {
    var filter by remember { mutableStateOf("") }
    val filtered = remember(state.installedApps, filter) {
        val q = filter.trim().lowercase()
        if (q.isEmpty()) state.installedApps
        else state.installedApps.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    NexSendSheetContainer(
        title = "Installed Apps (${state.installedApps.size})",
        subtitle = "Tap any user-installed app to stage its APK for transfer.",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            modifier = Modifier.fillMaxWidth(),
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text("Filter installed apps...") },
            singleLine = true
        )

        if (filtered.isEmpty()) {
            Text(
                "No matching user apps found.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            filtered.take(60).forEach { app ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            bridge.stageInstalledApp(app)
                            onStagedApp()
                            onDismiss()
                        },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        InstalledAppIconBadge(packageName = app.packageName)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(app.appName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${app.packageName} • ${NexSendAndroidBridge.formatShortSize(app.sizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text("Stage", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
fun PhoneCloneSheet(
    bridge: NexSendAndroidBridge,
    onBundleCreated: () -> Unit,
    onDismiss: () -> Unit
) {
    var includePhotos by remember { mutableStateOf(true) }
    var includeVideos by remember { mutableStateOf(true) }
    var includeAudio by remember { mutableStateOf(true) }
    var includeDocs by remember { mutableStateOf(true) }
    var includeApps by remember { mutableStateOf(true) }
    var includeVault by remember { mutableStateOf(false) }

    NexSendSheetContainer(
        title = "Phone Clone Migration Bundle",
        subtitle = "Package selected device libraries into a staged transfer bundle.",
        onDismiss = onDismiss
    ) {
        CloneToggleRow("Photos", includePhotos) { includePhotos = it }
        CloneToggleRow("Videos", includeVideos) { includeVideos = it }
        CloneToggleRow("Audio", includeAudio) { includeAudio = it }
        CloneToggleRow("Documents", includeDocs) { includeDocs = it }
        CloneToggleRow("App List Manifest", includeApps) { includeApps = it }
        CloneToggleRow("Include Encrypted Safe Vault", includeVault) { includeVault = it }

        if (includeVault) {
            val ext = LocalNexSendColors.current
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ext.warningBg
            ) {
                Text(
                    "Vault blobs remain AES-256-GCM encrypted in the bundle; you will still need your Vault PIN on the target device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.warningFg,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        Button(
            onClick = {
                bridge.startPhoneCloneBundle(
                    includePhotos = includePhotos,
                    includeVideos = includeVideos,
                    includeAudio = includeAudio,
                    includeDocs = includeDocs,
                    includeApps = includeApps,
                    includeVault = includeVault
                )
                onBundleCreated()
                onDismiss()
            },
            enabled = includePhotos || includeVideos || includeAudio || includeDocs || includeApps || includeVault,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Build Migration Bundle")
        }
    }
}

@Composable
private fun CloneToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun LanConfigSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    var alias by remember(state.alias) { mutableStateOf(state.alias) }
    var discoveryPort by remember(state.discoveryPort) { mutableStateOf(state.discoveryPort.toString()) }
    var transferPort by remember(state.transferPort) { mutableStateOf(state.transferPort.toString()) }
    var webPort by remember(state.browserSharePort) { mutableStateOf(state.browserSharePort.toString()) }
    var multicast by remember(state.multicastAddress) { mutableStateOf(state.multicastAddress) }
    var manualEndpoint by remember { mutableStateOf("") }

    NexSendSheetContainer(
        title = "Network, Ports & Manual Peer",
        subtitle = "Configure device identity, multicast discovery, or dial an IP directly.",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = alias,
            onValueChange = { alias = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Device Alias") },
            singleLine = true
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = discoveryPort,
                onValueChange = { discoveryPort = it.filter(Char::isDigit).take(5) },
                modifier = Modifier.weight(1f),
                label = { Text("Discovery") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true
            )
            OutlinedTextField(
                value = transferPort,
                onValueChange = { transferPort = it.filter(Char::isDigit).take(5) },
                modifier = Modifier.weight(1f),
                label = { Text("Transfer") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true
            )
            OutlinedTextField(
                value = webPort,
                onValueChange = { webPort = it.filter(Char::isDigit).take(5) },
                modifier = Modifier.weight(1f),
                label = { Text("Web") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true
            )
        }
        OutlinedTextField(
            value = multicast,
            onValueChange = { multicast = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Multicast Group Address") },
            singleLine = true
        )
        Button(
            onClick = {
                val trimmedAlias = alias.trim()
                if (trimmedAlias.isNotEmpty() && trimmedAlias != state.alias) {
                    bridge.dispatchCommand(
                        JSONObject()
                            .put("command", "set_device_alias")
                            .put("alias", trimmedAlias)
                            .toString()
                    )
                }
                val netPayload = JSONObject()
                    .put("command", "update_network_config")
                    .put("discovery_port", discoveryPort.toIntOrNull() ?: state.discoveryPort)
                    .put("transfer_port", transferPort.toIntOrNull() ?: state.transferPort)
                    .put("browser_share_port", webPort.toIntOrNull() ?: state.browserSharePort)
                    .put("multicast_address", multicast.ifBlank { state.multicastAddress })
                    .put("ignore_vpn", state.ignoreVpn)
                    .put("encryption_enabled", state.encryptionEnabled)
                bridge.dispatchCommand(netPayload.toString(), "LAN settings applied")
                onDismiss()
            },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Apply & Rebind Sockets")
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        var manualError by remember { mutableStateOf<String?>(null) }
        Text("Add Manual Peer (Direct LAN / VPN)", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = manualEndpoint,
            onValueChange = {
                manualEndpoint = it
                manualError = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Peer IPv4 / IPv6 or nexsend:// link") },
            placeholder = { Text("192.168.1.42:53319") },
            isError = manualError != null,
            supportingText = manualError?.let { err -> { Text(err) } },
            singleLine = true
        )
        FilledTonalButton(
            onClick = {
                val err = bridge.addManualPeerChecked(manualEndpoint, null, favorite = true)
                if (err == null) {
                    manualEndpoint = ""
                    manualError = null
                } else {
                    manualError = err
                }
            },
            enabled = manualEndpoint.isNotBlank(),
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Add Manual Peer")
        }
    }
}

@Composable
fun GroupRoomSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    var joinCode by remember { mutableStateOf("") }
    var dropTitle by remember { mutableStateOf("") }

    NexSendSheetContainer(
        title = "Group Share Room",
        subtitle = "Collaborate in a temporary multi-device room on this LAN.",
        onDismiss = onDismiss
    ) {
        if (!state.activeRoomCode.isNullOrBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Active Room: ${state.activeRoomCode}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        "Connected members: ${state.roomMemberCount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    if (state.roomMembers.isNotEmpty()) {
                        state.roomMembers.forEach { member ->
                            Text(
                                "• ${member.displayName} (${member.platform})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { bridge.copyTextToClipboard("Room Code", state.activeRoomCode) },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Copy Code")
                        }
                        OutlinedButton(
                            onClick = {
                                bridge.dispatchCommand(
                                    JSONObject().put("command", "leave_room").toString(),
                                    "Left group room"
                                )
                            },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Leave Room")
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("Broadcast Item / Note to Room", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = dropTitle,
                    onValueChange = { dropTitle = it },
                    label = { Text("Message or item label") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        bridge.dropRoomItem(dropTitle, dropTitle.toByteArray().size.toLong())
                        dropTitle = ""
                    },
                    enabled = dropTitle.isNotBlank(),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Drop")
                }
            }
            if (state.stagedItems.isNotEmpty()) {
                FilledTonalButton(
                    onClick = {
                        state.stagedItems.forEach { item ->
                            bridge.dropRoomItem(item.name, item.sizeBytes)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Share Queued (${state.stagedItems.size}) into Room")
                }
            }
            if (state.roomDroppedItems.isNotEmpty()) {
                Text("Room Shared Feed (${state.roomDroppedItems.size})", style = MaterialTheme.typography.titleSmall)
                state.roomDroppedItems.forEach { dropped ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(dropped.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "From ${dropped.senderName} • ${NexSendAndroidBridge.formatShortSize(dropped.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        } else {
            Button(
                onClick = {
                    val generatedCode = "NX" + ((1000..9999).random())
                    bridge.dispatchCommand(
                        JSONObject()
                            .put("command", "create_or_join_room")
                            .put("room_code", generatedCode)
                            .toString(),
                        "Created room $generatedCode"
                    )
                },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Create New Group Room")
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            OutlinedTextField(
                value = joinCode,
                onValueChange = { joinCode = it.uppercase().take(12) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Enter Room Code to Join") },
                singleLine = true
            )
            FilledTonalButton(
                onClick = {
                    val code = joinCode.trim().uppercase()
                    if (code.length >= 4) {
                        bridge.dispatchCommand(
                            JSONObject()
                                .put("command", "create_or_join_room")
                                .put("room_code", code)
                                .toString(),
                            "Joining room $code..."
                        )
                        joinCode = ""
                    } else {
                        bridge.showToast("Room code must be at least 4 characters")
                    }
                },
                enabled = joinCode.isNotBlank(),
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Join Room")
            }
        }
    }
}

@Composable
fun ProfileSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    @Suppress("UNUSED_PARAMETER") onPickCustomDownloadFolder: () -> Unit = {},
    onDismiss: () -> Unit
) {
    NexSendSheetContainer(
        title = "Device Identity",
        subtitle = state.deviceModel,
        onDismiss = onDismiss
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Alias: ${state.alias}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Device ID: ${state.deviceId}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                Text(
                    "Ed25519 Fingerprint: ${state.fingerprintHex}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                Text(
                    "LAN IPs: ${state.localIps.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
                Text(
                    "Web Share: ${state.browserShareUrl}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "Receive Folder: ${state.downloadDir} (manage in Settings)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        OutlinedButton(
            onClick = { bridge.copyTextToClipboard("Device Fingerprint", state.fingerprintHex) },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Copy Fingerprint")
        }
    }
}

@Composable
private fun InstalledAppIconBadge(packageName: String) {
    val context = LocalContext.current
    var iconBitmap by remember(packageName) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(packageName) {
        iconBitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                val w = drawable.intrinsicWidth.coerceIn(48, 128)
                val h = drawable.intrinsicHeight.coerceIn(48, 128)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                drawable.setBounds(0, 0, w, h)
                drawable.draw(canvas)
                bmp.asImageBitmap()
            }.getOrNull()
        }
    }

    val bmp = iconBitmap
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = null,
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(8.dp))
        )
    } else {
        Icon(
            NexSendIcons.Apps,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(28.dp)
        )
    }
}

@Composable
fun GlobalSearchSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onStagedFromSearch: () -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()

    val recents = remember(state.recentFiles, q) {
        if (q.isEmpty()) state.recentFiles.take(5)
        else state.recentFiles.filter { it.name.lowercase().contains(q) || it.category.lowercase().contains(q) }.take(8)
    }
    val received = remember(state.receivedFiles, q) {
        if (q.isEmpty()) emptyList()
        else state.receivedFiles.filter { it.name.lowercase().contains(q) }.take(8)
    }
    val apps = remember(state.installedApps, q) {
        if (q.isEmpty()) emptyList()
        else state.installedApps.filter { it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q) }.take(8)
    }
    val vault = remember(state.vaultItems, q) {
        if (q.isEmpty() || !state.vaultUnlocked) emptyList()
        else state.vaultItems.filter { it.name.lowercase().contains(q) }.take(5)
    }
    val history = remember(state.historyItems, q) {
        if (q.isEmpty()) emptyList()
        else state.historyItems.filter { it.fileName.lowercase().contains(q) || it.peerName.lowercase().contains(q) }.take(5)
    }

    NexSendSheetContainer(
        title = "Global Search",
        subtitle = "Search recent files, received downloads, apps, history, and vault.",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text("Type filename, app, or peer...") },
            singleLine = true
        )

        if (recents.isEmpty() && received.isEmpty() && apps.isEmpty() && vault.isEmpty() && history.isEmpty()) {
            Text(
                if (q.isEmpty()) "No recent items yet." else "No results matching \"$query\".",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            recents.forEach { rec ->
                SearchResultRow(
                    title = rec.name,
                    subtitle = "Recent ${rec.category} • ${NexSendAndroidBridge.formatShortSize(rec.sizeBytes)}",
                    actionLabel = "Stage",
                    onClick = {
                        bridge.stageRecentItem(rec)
                        onStagedFromSearch()
                        onDismiss()
                    }
                )
            }
            received.forEach { item ->
                SearchResultRow(
                    title = item.name,
                    subtitle = "Received • ${NexSendAndroidBridge.formatShortSize(item.sizeBytes)}",
                    actionLabel = "Open",
                    onClick = {
                        bridge.openFileWithSystemViewer(item.contentUriString.ifBlank { item.localPath })
                        onDismiss()
                    }
                )
            }
            apps.forEach { app ->
                SearchResultRow(
                    title = app.appName,
                    subtitle = "App • ${NexSendAndroidBridge.formatShortSize(app.sizeBytes)}",
                    actionLabel = "Stage APK",
                    onClick = {
                        bridge.stageInstalledApp(app)
                        onStagedFromSearch()
                        onDismiss()
                    }
                )
            }
            vault.forEach { v ->
                SearchResultRow(
                    title = v.name,
                    subtitle = "Safe Vault (Encrypted) • ${NexSendAndroidBridge.formatShortSize(v.sizeBytes)}",
                    actionLabel = "Export",
                    onClick = {
                        bridge.unlockFromSafeVault(v, null)
                        onDismiss()
                    }
                )
            }
            history.forEach { h ->
                SearchResultRow(
                    title = h.fileName,
                    subtitle = "${h.direction} • ${h.peerName} • ${h.status}",
                    actionLabel = if (h.savedPaths.isNotEmpty()) "Open" else "Copy",
                    onClick = {
                        if (h.savedPaths.isNotEmpty()) {
                            bridge.openFileWithSystemViewer(h.savedPaths.first())
                        } else {
                            bridge.copyTextToClipboard("Transfer Record", h.fileName)
                        }
                        onDismiss()
                    }
                )
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    title: String,
    subtitle: String,
    actionLabel: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(actionLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun IncomingTransferConsentDialog(
    prompt: IncomingTransferPromptUiModel,
    onDecision: (String) -> Unit
) {
    val ext = LocalNexSendColors.current
    AlertDialog(
        onDismissRequest = { onDecision("Decline") },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
        title = {
            Text("Incoming transfer from ${prompt.senderName}")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${prompt.itemCount} item(s) • ${NexSendAndroidBridge.formatShortSize(prompt.totalBytes)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (prompt.itemNames.isNotEmpty()) {
                    Text(
                        prompt.itemNames.take(4).joinToString(", ") +
                            if (prompt.itemNames.size > 4) " (+${prompt.itemNames.size - 4} more)" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!prompt.textPreview.isNullOrBlank()) {
                    Text(
                        "Message: ${prompt.textPreview}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!prompt.sasDigits.isNullOrBlank() || prompt.sasEmojis.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Verify Security Code (SAS)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            if (!prompt.sasDigits.isNullOrBlank()) {
                                SegmentedCodeStrip(code = prompt.sasDigits)
                            }
                            if (prompt.sasEmojis.isNotEmpty()) {
                                Text(prompt.sasEmojis.joinToString("  "), style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
                if (prompt.hasExecutableWarning) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ext.warningBg
                    ) {
                        Text(
                            "Warning: Contains an executable or package file (.apk / script). Only accept from trusted devices.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.warningFg,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { onDecision("AlwaysAcceptFromDevice") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Always", maxLines = 1, softWrap = false)
                }
                Button(
                    onClick = { onDecision("Accept") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Accept", maxLines = 1, softWrap = false)
                }
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = { onDecision("Decline") },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Decline", maxLines = 1, softWrap = false)
            }
        }
    )
}

@Composable
fun SasPairingVerificationDialog(
    prompt: SasPairingPromptUiModel,
    onDecision: (confirmed: Boolean, trustDevice: Boolean) -> Unit
) {
    AlertDialog(
        onDismissRequest = { onDecision(false, false) },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
        title = { Text("Verify Security Code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Confirm the 6-digit code and emojis below match ${prompt.peerName} before starting transfer.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "One-time SAS Code",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (prompt.sasDigits.isNotBlank()) {
                            SegmentedCodeStrip(code = prompt.sasDigits)
                        }
                        if (prompt.sasEmojis.isNotEmpty()) {
                            Text(
                                prompt.sasEmojis.joinToString("  "),
                                style = MaterialTheme.typography.titleLarge
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { onDecision(true, false) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Once", maxLines = 1, softWrap = false)
                }
                Button(
                    onClick = { onDecision(true, true) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Trust", maxLines = 1, softWrap = false)
                }
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = { onDecision(false, false) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Mismatch", maxLines = 1, softWrap = false)
            }
        }
    )
}

@Composable
fun BrowserVisitorApprovalDialog(
    approval: BrowserVisitorApprovalUiModel,
    onDecision: (allow: Boolean, trustSession: Boolean) -> Unit
) {
    Dialog(
        onDismissRequest = { onDecision(false, false) },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 400.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Allow Browser Access?",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = approval.visitorLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Wants to open your Web Share portal for the first time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = "Once approved, Web Share stays active and keeps the device awake until you explicitly stop the server.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onDecision(true, true) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Allow & Keep Active", maxLines = 1, softWrap = false, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { onDecision(false, false) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Decline Visit", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
fun PeerTrustDialog(
    deviceId: String,
    displayName: String,
    platform: String,
    trustLevel: String,
    onSetTrust: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalNexSendColors.current
    val isTrusted = trustLevel.equals("Trusted", ignoreCase = true) ||
        trustLevel.equals("Paired", ignoreCase = true)
    val isBlocked = trustLevel.equals("Blocked", ignoreCase = true)
    val isMyDevice = trustLevel.equals("MyDevice", ignoreCase = true)

    val statusLabel = when {
        isMyDevice -> "My Device"
        isTrusted -> "Paired & Trusted"
        isBlocked -> "Blocked"
        else -> "Unpaired"
    }
    val statusBg = when {
        isMyDevice || isTrusted -> ext.successBg
        isBlocked -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val statusFg = when {
        isMyDevice || isTrusted -> ext.successFg
        isBlocked -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 400.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = statusBg
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = statusFg,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Platform: $platform",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Device ID: ${deviceId.take(16)}${if (deviceId.length > 16) "…" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Text(
                    text = when {
                        isBlocked -> "This device is blocked from discovering or sending files to you."
                        isTrusted -> "Trusted peers appear as Paired and can auto-save when Quick Save is set to Favorites."
                        else -> "Mark this device as Trusted after pairing, or Block it to ignore discovery and transfers."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isBlocked) {
                        Button(
                            onClick = {
                                onSetTrust("Unknown")
                                onDismiss()
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Unblock Device", maxLines = 1, softWrap = false, fontWeight = FontWeight.Bold)
                        }
                    } else if (!isMyDevice) {
                        Button(
                            onClick = {
                                onSetTrust(if (isTrusted) "Unknown" else "Trusted")
                                onDismiss()
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = if (isTrusted) "Remove Trust" else "Trust Device",
                                maxLines = 1,
                                softWrap = false,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                onSetTrust("Blocked")
                                onDismiss()
                            },
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Block Device", maxLines = 1, softWrap = false)
                        }
                    }
                    TextButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Close", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
fun BrowserUploadApprovalDialog(
    approval: BrowserUploadApprovalUiModel,
    onDecision: (Boolean) -> Unit
) {
    AlertDialog(
        onDismissRequest = { onDecision(false) },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
        title = { Text("Browser Upload Request") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Client: ${approval.clientLabel}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "${approval.fileNames.size} file(s) • ${NexSendAndroidBridge.formatShortSize(approval.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (approval.fileNames.isNotEmpty()) {
                    Text(
                        approval.fileNames.take(5).joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onDecision(true) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Allow Upload", maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = { onDecision(false) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Reject", maxLines = 1, softWrap = false)
            }
        }
    )
}

@Composable
fun IncomingTextDialog(
    alert: IncomingTextUiModel,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message from ${alert.senderName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(alert.textContent, style = MaterialTheme.typography.bodyMedium)
                if (!alert.savedPath.isNullOrBlank()) {
                    Text(
                        "Saved copy: ${alert.savedPath}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onCopy()
                    onDismiss()
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Copy Text", maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Close", maxLines = 1, softWrap = false)
            }
        }
    )
}

@Composable
fun AddManualPeerSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    var endpoint by remember { mutableStateOf("") }
    var aliasInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    NexSendSheetContainer(
        title = "Add Manual Peer",
        subtitle = "Connect directly by LAN/VPN IP address or pairing link.",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = endpoint,
            onValueChange = {
                endpoint = it
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Peer IP, nexsend:// link, or 6-digit code") },
            placeholder = { Text("192.168.1.42:${state.transferPort} or 482-910") },
            isError = errorMessage != null,
            supportingText = errorMessage?.let { msg -> { Text(msg) } },
            singleLine = true
        )
        OutlinedTextField(
            value = aliasInput,
            onValueChange = { aliasInput = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Optional device nickname") },
            singleLine = true
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Cancel")
            }
            Button(
                onClick = {
                    val err = bridge.addManualPeerChecked(endpoint, aliasInput, favorite = true)
                    if (err == null) {
                        onDismiss()
                    } else {
                        errorMessage = err
                    }
                },
                enabled = endpoint.isNotBlank(),
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Add Peer")
            }
        }
    }
}
