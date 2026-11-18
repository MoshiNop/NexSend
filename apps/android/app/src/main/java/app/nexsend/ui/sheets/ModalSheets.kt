@file:OptIn(ExperimentalMaterial3Api::class)

package app.nexsend.ui.sheets

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Base64
import android.util.LruCache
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.BrowserUploadApprovalUiModel
import app.nexsend.bridge.BrowserVisitorApprovalUiModel
import app.nexsend.bridge.IncomingOfferItemUiModel
import app.nexsend.bridge.IncomingTextUiModel
import app.nexsend.bridge.IncomingTransferPromptUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.SasPairingPromptUiModel
import app.nexsend.ui.components.AccessibleSwitchRow
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.design.LocalNexSendSnackbarHostState
import app.nexsend.ui.design.NexSendSnackbarHost
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.theme.LocalNexSendColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val appIconCache = LruCache<String, ImageBitmap>(128)

@Composable
private fun NexSendSheetContainer(
    title: String,
    subtitle: String? = null,
    scrollable: Boolean = true,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
        scrimColor = scheme.scrim.copy(alpha = 0.52f)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            val baseModifier = Modifier
                .fillMaxWidth()
                .let { mod -> if (scrollable) mod.verticalScroll(rememberScrollState()) else mod }
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)

            Column(
                modifier = baseModifier,
                verticalArrangement = Arrangement.spacedBy(12.dp)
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
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            color = scheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant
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

            // Render snackbars inside sheet dialog window so toasts never hide behind sheet scrim.
            LocalNexSendSnackbarHostState.current?.let { hostState ->
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                ) {
                    NexSendSnackbarHost(hostState = hostState)
                }
            }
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
    onDismissForPicker: () -> Unit = {},
    onDismiss: () -> Unit
) {
    var quickNote by remember { mutableStateOf("") }

    NexSendSheetContainer(
        title = if (!targetPeerName.isNullOrBlank()) "Send to $targetPeerName" else "Send files or notes",
        subtitle = if (!targetPeerName.isNullOrBlank()) {
            "Pick files, media, or a text note to transfer directly to $targetPeerName."
        } else {
            "Pick items now — you can select a nearby peer, scan a QR, or share via Web Link on the next step."
        },
        onDismiss = onDismiss
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = { onDismissForPicker(); onPickFiles() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Any Files", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(
                onClick = { onDismissForPicker(); onPickFolder() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = { onDismissForPicker(); onPickPhotos() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Photo, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Photos", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(
                onClick = { onDismissForPicker(); onPickVideos() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Video, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Videos", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        OutlinedButton(
            onClick = { onDismissForPicker(); onPasteClipboard() },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
        ) {
            Icon(NexSendIcons.Paste, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Paste Clipboard", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Text("Quick Text Note", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = quickNote,
            onValueChange = { quickNote = it },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text(
                    if (!targetPeerName.isNullOrBlank()) "Message or link for $targetPeerName"
                    else "Message or link to stage"
                )
            },
            minLines = 2,
            maxLines = 5
        )
        Button(
            onClick = {
                val trimmed = quickNote.trim()
                if (trimmed.isNotEmpty()) {
                    onSendTextNote(trimmed)
                    onDismissForPicker()
                }
            },
            enabled = quickNote.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
        ) {
            Text(
                if (!targetPeerName.isNullOrBlank()) "Send Text Note" else "Stage Text Note",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ReceiveRadarSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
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
            color = scheme.surfaceContainerHigh
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(scheme.surfaceContainerHighest)
                        .border(1.dp, scheme.outlineVariant, RoundedCornerShape(18.dp))
                        .padding(10.dp)
                ) {
                    RealQrCodeView(
                        payload = qrPayload,
                        modifier = Modifier.size(116.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        state.alias,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "Endpoint: $primaryIp:${state.transferPort}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = scheme.onSurfaceVariant
                    )
                    Text(
                        "Code: ${state.browserShareCode} • FP: ${state.fingerprintHex.take(16)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = scheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = { bridge.copyTextToClipboard("Pairing Code", state.browserShareCode) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Code", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Text("Discovery Visibility", style = MaterialTheme.typography.titleSmall)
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
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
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
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
        ) {
            val suffix = state.timerRemainingSecs?.let { " (${it}s left)" } ?: ""
            Text("Enable 10-Min Visible Mode$suffix", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    val scheme = MaterialTheme.colorScheme
    val hotspotPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            bridge.startGuidedHotspot()
        } else {
            bridge.showToast("Location / Nearby Wi-Fi permission is required for Local-Only Hotspot.")
        }
    }
    val wifiDirectPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            bridge.startWifiDirect5GhzGroup()
        } else {
            bridge.showToast("Nearby Wi-Fi / Location permission is required for 5 GHz Wi-Fi Direct.")
        }
    }
    val blePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.any { it }) {
            bridge.setBluetoothDiscoveryEnabled(true)
        } else {
            bridge.showToast("Bluetooth Nearby permission not granted — BLE Fast Beacon disabled.")
        }
    }

    NexSendSheetContainer(
        title = "Wi-Fi Hotspot, 5 GHz Direct & BLE Wake",
        subtitle = "High-speed offline peer-to-peer Wi-Fi links and 20-byte BLE Fast Beacon wake discovery.",
        onDismiss = onDismiss
    ) {
        // 1. Local-Only Hotspot
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = scheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = when {
                        state.hotspotActive -> "Local-Only Hotspot Active"
                        state.isStartingHotspot -> "Starting Local-Only Hotspot..."
                        else -> "Local-Only Hotspot Inactive"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (state.hotspotActive) scheme.primary else scheme.onSurface
                )

                if (state.hotspotActive && state.hotspotSsid.isNotBlank()) {
                    val wifiQr = state.hotspotWifiQr.ifBlank {
                        "WIFI:T:WPA;S:${state.hotspotSsid};P:${state.hotspotPass};;"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(scheme.surfaceContainerHighest)
                                .border(1.dp, scheme.outlineVariant, RoundedCornerShape(16.dp))
                                .padding(8.dp)
                        ) {
                            RealQrCodeView(payload = wifiQr, modifier = Modifier.size(108.dp))
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "SSID: ${state.hotspotSsid}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.Bold
                            )
                            if (state.hotspotPass.isNotBlank()) {
                                Text(
                                    text = "Key: ${state.hotspotPass}",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                                )
                            }
                            Text(
                                text = "Scan Wi-Fi QR on the other device to join directly.",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { bridge.copyTextToClipboard("Hotspot SSID", state.hotspotSsid) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy SSID", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (state.hotspotPass.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    bridge.copyTextToClipboard("Hotspot Password", state.hotspotPass, isSensitive = true)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Copy Key", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                } else {
                    Text(
                        text = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            "Creates a temporary offline Wi-Fi network with Android-assigned credentials. Android 12 and earlier require Location permission."
                        } else {
                            "Creates a temporary offline Wi-Fi network with Android-assigned credentials so nearby devices can transfer at full Wi-Fi speed."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }

                Button(
                    onClick = {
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
                            } else {
                                hotspotPermLauncher.launch(requiredPerm)
                            }
                        }
                    },
                    enabled = !state.isStartingHotspot,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    if (state.isStartingHotspot) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = scheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Starting Hotspot...", maxLines = 1)
                    } else {
                        Text(if (state.hotspotActive) "Stop Hotspot" else "Start Hotspot", maxLines = 1)
                    }
                }
            }
        }

        // 2. 5 GHz Wi-Fi Direct Group Owner (`WifiP2pManager`,)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = scheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = when {
                        state.wifiDirectActive -> "Wi-Fi Direct Active (${state.wifiDirectBandLabel})"
                        state.isStartingWifiDirect -> "Starting 5 GHz Wi-Fi Direct..."
                        else -> "5 GHz Wi-Fi Direct (P2P Group)"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (state.wifiDirectActive) scheme.primary else scheme.onSurface
                )

                if (state.wifiDirectActive && state.wifiDirectSsid.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (state.wifiDirectQr.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(scheme.surfaceContainerHighest)
                                    .border(1.dp, scheme.outlineVariant, RoundedCornerShape(16.dp))
                                    .padding(8.dp)
                            ) {
                                RealQrCodeView(payload = state.wifiDirectQr, modifier = Modifier.size(100.dp))
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "SSID: ${state.wifiDirectSsid}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Key: ${state.wifiDirectPass}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                            )
                            Text(
                                text = "Gateway: ${state.wifiDirectGatewayIp}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { bridge.copyTextToClipboard("Wi-Fi Direct SSID", state.wifiDirectSsid) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Copy SSID", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = {
                                bridge.copyTextToClipboard("Wi-Fi Direct Key", state.wifiDirectPass, isSensitive = true)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Copy Key", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                } else {
                    Text(
                        text = "Creates a DIRECT-NX-* Group Owner link preferring 5 GHz (API 29+) while keeping existing Wi-Fi connected on dual-band chipsets.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }

                FilledTonalButton(
                    onClick = {
                        if (state.wifiDirectActive) {
                            bridge.stopWifiDirectGroup()
                        } else {
                            val requiredPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                Manifest.permission.NEARBY_WIFI_DEVICES
                            } else {
                                Manifest.permission.ACCESS_FINE_LOCATION
                            }
                            if (ContextCompat.checkSelfPermission(context, requiredPerm) == PackageManager.PERMISSION_GRANTED) {
                                bridge.startWifiDirect5GhzGroup()
                            } else {
                                wifiDirectPermLauncher.launch(requiredPerm)
                            }
                        }
                    },
                    enabled = !state.isStartingWifiDirect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    if (state.isStartingWifiDirect) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Starting Wi-Fi Direct...", maxLines = 1)
                    } else {
                        Text(
                            if (state.wifiDirectActive) "Stop Wi-Fi Direct" else "Start 5 GHz Wi-Fi Direct",
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // 3. BLE Fast Beacon Wake Discovery
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = scheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AccessibleSwitchRow(
                    label = "BLE Fast Beacon Wake Discovery",
                    subtitle = if (state.bleDiscoveryActive) {
                        "Active • Low-power 20-byte NX beacon advertising & scanning"
                    } else {
                        "Wakes LAN discovery when a nearby NexSend device comes in range (no Location required on Android 12+)"
                    },
                    checked = state.enableBluetoothDiscovery,
                    onCheckedChange = { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val hasAdv = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.BLUETOOTH_ADVERTISE
                            ) == PackageManager.PERMISSION_GRANTED
                            val hasScan = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.BLUETOOTH_SCAN
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!hasAdv || !hasScan) {
                                blePermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.BLUETOOTH_ADVERTISE,
                                        Manifest.permission.BLUETOOTH_SCAN,
                                        Manifest.permission.BLUETOOTH_CONNECT
                                    )
                                )
                                return@AccessibleSwitchRow
                            }
                        }
                        bridge.setBluetoothDiscoveryEnabled(enabled)
                    }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = { bridge.openAndroidWifiSettings() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.WifiDirect, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Wi-Fi Settings", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(
                onClick = { bridge.openAndroidBluetoothSettings() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Bluetooth", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme
    var pinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var showPasscode by rememberSaveable { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var pinFeedback by remember { mutableStateOf<String?>(null) }

    NexSendSheetContainer(
        title = "Safe Vault",
        subtitle = "PBKDF2 + ChaCha20-Poly1305 encrypted local file locker.",
        onDismiss = onDismiss
    ) {
        if (!state.vaultPinInitialized) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ext.warningBg,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Important: Vault keys are derived strictly on-device and never backed up. If you forget your passcode, locked files cannot be recovered.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.warningFg,
                    modifier = Modifier.padding(12.dp)
                )
            }
            Text(
                text = "Create a passcode (6+ characters or digits) to initialize your Safe Vault.",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = pinInput,
                onValueChange = {
                    pinInput = it.take(32)
                    pinFeedback = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("New Vault Passcode (6+ chars)") },
                visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(
                        onClick = { showPasscode = !showPasscode },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (showPasscode) "Hide" else "Show")
                    }
                },
                singleLine = true
            )
            OutlinedTextField(
                value = confirmPinInput,
                onValueChange = {
                    confirmPinInput = it.take(32)
                    pinFeedback = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Confirm Vault Passcode") },
                visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true
            )
            if (!pinFeedback.isNullOrBlank()) {
                Text(pinFeedback!!, style = MaterialTheme.typography.bodySmall, color = scheme.error)
            }
            Button(
                onClick = {
                    when {
                        pinInput.length < 6 -> pinFeedback = "Passcode must be at least 6 characters."
                        pinInput != confirmPinInput -> pinFeedback = "Passcodes do not match."
                        else -> {
                            pinFeedback = null
                            isBusy = true
                            bridge.setupOrUnlockSafeVaultAsync(pinInput) { ok ->
                                isBusy = false
                                if (ok) {
                                    pinFeedback = null
                                    pinInput = ""
                                    confirmPinInput = ""
                                } else {
                                    pinFeedback = "Could not initialize Safe Vault. Please try again."
                                }
                            }
                        }
                    }
                },
                enabled = !isBusy && pinInput.length >= 6 && confirmPinInput.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = scheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Deriving Vault Key...")
                } else {
                    Text("Create & Unlock Vault")
                }
            }
        } else if (!state.vaultUnlocked) {
            Text(
                text = "Enter your Safe Vault passcode to decrypt and manage locked files.",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = pinInput,
                onValueChange = {
                    pinInput = it.take(32)
                    pinFeedback = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Vault Passcode") },
                visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(
                        onClick = { showPasscode = !showPasscode },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (showPasscode) "Hide" else "Show")
                    }
                },
                singleLine = true
            )
            if (!pinFeedback.isNullOrBlank()) {
                Text(pinFeedback!!, style = MaterialTheme.typography.bodySmall, color = scheme.error)
            }
            Button(
                onClick = {
                    isBusy = true
                    bridge.setupOrUnlockSafeVaultAsync(pinInput) { ok ->
                        isBusy = false
                        pinFeedback = if (ok) null else "Incorrect passcode or rate-limited — check status notice."
                        if (ok) pinInput = ""
                    }
                },
                enabled = !isBusy && pinInput.length >= 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = scheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Unlocking Vault...")
                } else {
                    Text("Unlock Safe Vault")
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onPickFilesForVault,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Pick File to Encrypt", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { bridge.lockSafeVaultSession() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Lock Vault", maxLines = 1)
                }
            }

            if (state.vaultItems.isEmpty()) {
                Text(
                    "Your Safe Vault is unlocked and empty.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant
                )
            } else {
                var confirmDeleteVaultItem by remember {
                    mutableStateOf<app.nexsend.bridge.VaultFileUiModel?>(null)
                }
                state.vaultItems.forEach { item ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerHigh),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${NexSendAndroidBridge.formatShortSize(item.sizeBytes)} • ${item.lockedAtFormatted}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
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
                                Text("Delete", color = scheme.error)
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
                                    containerColor = scheme.error,
                                    contentColor = scheme.onError
                                ),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Delete Permanently")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = { confirmDeleteVaultItem = null },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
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
    val scheme = MaterialTheme.colorScheme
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
                color = scheme.onSurfaceVariant
            )
        } else {
            state.trashItems.forEach { item ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerHigh),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${NexSendAndroidBridge.formatShortSize(item.sizeBytes)} • ${item.deletedAtFormatted}",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalButton(
                            onClick = { bridge.restoreFromTrash(item) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Restore")
                        }
                    }
                }
            }

            if (!confirmEmpty) {
                OutlinedButton(
                    onClick = { confirmEmpty = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Empty Trash", color = scheme.error)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { confirmEmpty = false },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            confirmEmpty = false
                            bridge.emptyTrash()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = scheme.error),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Confirm Empty", color = scheme.onError)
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
    val scheme = MaterialTheme.colorScheme
    var filter by remember { mutableStateOf("") }
    var selectedPackages by remember { mutableStateOf(setOf<String>()) }

    val filtered = remember(state.installedApps, filter) {
        val q = filter.trim().lowercase()
        if (q.isEmpty()) state.installedApps
        else state.installedApps.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    NexSendSheetContainer(
        title = "Installed Apps (${state.installedApps.size})",
        subtitle = "Select one or multiple user-installed apps to stage APK / Split-APK bundles.",
        scrollable = false,
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            modifier = Modifier.fillMaxWidth(),
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (filter.isNotEmpty()) {
                    IconButton(
                        onClick = { filter = "" },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear filter")
                    }
                }
            },
            placeholder = { Text("Filter ${state.installedApps.size} installed apps...") },
            singleLine = true
        )

        if (filtered.isEmpty()) {
            Text(
                "No matching user apps found.",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.packageName }) { app ->
                    val checked = app.packageName in selectedPackages
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .toggleable(
                                value = checked,
                                enabled = !state.isStagingFiles,
                                role = Role.Checkbox,
                                onValueChange = { isChecked ->
                                    selectedPackages = if (isChecked) {
                                        selectedPackages + app.packageName
                                    } else {
                                        selectedPackages - app.packageName
                                    }
                                }
                            ),
                        colors = CardDefaults.cardColors(
                            containerColor = if (checked) scheme.secondaryContainer else scheme.surfaceContainerHigh
                        ),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            InstalledAppIconBadge(packageName = app.packageName)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    app.appName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val splitSuffix = if (app.splitApkPaths.isNotEmpty()) " • Split bundle" else ""
                                Text(
                                    "${NexSendAndroidBridge.formatShortSize(app.sizeBytes)}$splitSuffix • ${app.packageName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selectedPackages.isNotEmpty()) {
                    TextButton(
                        onClick = { selectedPackages = emptySet() },
                        enabled = !state.isStagingFiles,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Clear")
                    }
                }
                Button(
                    onClick = {
                        val chosen = state.installedApps.filter { it.packageName in selectedPackages }
                        bridge.stageInstalledAppsBatch(chosen) {
                            onStagedApp()
                            onDismiss()
                        }
                    },
                    enabled = selectedPackages.isNotEmpty() && !state.isStagingFiles,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    if (state.isStagingFiles) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = scheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Packaging APK(s)...", maxLines = 1)
                    } else {
                        val label = if (selectedPackages.isEmpty()) {
                            "Select App(s) Above"
                        } else {
                            "Stage Selected (${selectedPackages.size})"
                        }
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
fun PhoneCloneSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onRequestContactsPermission: ((Boolean) -> Unit) -> Unit = { cb -> cb(bridge.hasContactsPermission()) },
    onBundleCreated: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme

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

    var hasContactsPerm by remember {
        mutableStateOf(bridge.hasContactsPermission())
    }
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

    NexSendSheetContainer(
        title = "Streaming Device Migration",
        subtitle = "Streams Contacts (.vcf), full MediaStore libraries, and selected user APKs directly to your target peer without double-zipping gigabytes onto internal storage.",
        onDismiss = {
            if (!state.isBuildingCloneBundle) onDismiss()
        }
    ) {
        if (!hasMediaPerm) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = scheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Grant media access so NexSend can stream your full Photos, Videos, and Audio libraries.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSecondaryContainer
                    )
                    FilledTonalButton(
                        onClick = {
                            val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                arrayOf(
                                    Manifest.permission.READ_MEDIA_IMAGES,
                                    Manifest.permission.READ_MEDIA_VIDEO,
                                    Manifest.permission.READ_MEDIA_AUDIO
                                )
                            } else {
                                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                            }
                            mediaPermLauncher.launch(perms)
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Grant Media Access", maxLines = 1)
                    }
                }
            }
        }

        // Target Peer Stream Selector
        Text(
            text = "Target Destination",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            state.nearbyPeers.forEach { peer ->
                FilterChip(
                    selected = selectedTargetPeerId == peer.deviceId,
                    onClick = { selectedTargetPeerId = peer.deviceId },
                    label = { Text("Stream to ${peer.displayName}") },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
            FilterChip(
                selected = selectedTargetPeerId.isBlank() || targetPeerObj == null,
                onClick = { selectedTargetPeerId = "" },
                label = { Text("Stage in Transfer Queue") },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        // Optional Contacts (.vcf) Export
        AccessibleSwitchRow(
            label = if (hasContactsPerm) {
                "Contacts (.vcf) (${counts["Contacts"] ?: 0} contacts)"
            } else {
                "Contacts (.vcf) (optional permission)"
            },
            subtitle = "Exports address book to a standard vCard (.vcf) file only when checked",
            checked = includeContacts,
            enabled = !state.isBuildingCloneBundle,
            onCheckedChange = { checked ->
                if (checked && !hasContactsPerm) {
                    onRequestContactsPermission { granted ->
                        hasContactsPerm = granted
                        includeContacts = granted
                        if (!granted) {
                            bridge.showToast("Contacts permission denied — Contacts (.vcf) skipped")
                        }
                    }
                } else {
                    includeContacts = checked
                }
            }
        )

        AccessibleSwitchRow(
            label = "Photos (${counts["Photos"] ?: 0} accessible)",
            checked = includePhotos,
            enabled = !state.isBuildingCloneBundle,
            onCheckedChange = { includePhotos = it }
        )
        AccessibleSwitchRow(
            label = "Videos (${counts["Videos"] ?: 0} accessible)",
            checked = includeVideos,
            enabled = !state.isBuildingCloneBundle,
            onCheckedChange = { includeVideos = it }
        )
        AccessibleSwitchRow(
            label = "Audio (${counts["Audio"] ?: 0} accessible)",
            checked = includeAudio,
            enabled = !state.isBuildingCloneBundle,
            onCheckedChange = { includeAudio = it }
        )
        AccessibleSwitchRow(
            label = "Documents (${counts["Documents"] ?: 0} accessible)",
            checked = includeDocs,
            enabled = !state.isBuildingCloneBundle,
            onCheckedChange = { includeDocs = it }
        )
        AccessibleSwitchRow(
            label = "Selected User Apps (${selectedAppPackages.size}/${state.installedApps.size})",
            subtitle = "Stages .apk and split .apks packages directly without any 25-app limit",
            checked = includeApps,
            enabled = !state.isBuildingCloneBundle,
            onCheckedChange = { includeApps = it }
        )

        if (includeApps && state.installedApps.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { showAppPickerList = !showAppPickerList },
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                ) {
                    Text(if (showAppPickerList) "Hide App Checklist" else "Choose Specific Apps (${selectedAppPackages.size})")
                }
                if (showAppPickerList) {
                    Row {
                        TextButton(
                            onClick = {
                                selectedAppPackages = state.installedApps.map { it.packageName }.toSet()
                            }
                        ) {
                            Text("All")
                        }
                        TextButton(onClick = { selectedAppPackages = emptySet() }) {
                            Text("None")
                        }
                    }
                }
            }
            if (showAppPickerList) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = scheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        state.installedApps.forEach { app ->
                            val isSelected = app.packageName in selectedAppPackages
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .toggleable(
                                        value = isSelected,
                                        role = Role.Checkbox,
                                        onValueChange = { checked ->
                                            selectedAppPackages = if (checked) {
                                                selectedAppPackages + app.packageName
                                            } else {
                                                selectedAppPackages - app.packageName
                                            }
                                        }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Checkbox(checked = isSelected, onCheckedChange = null)
                                Text(
                                    text = app.appName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = NexSendAndroidBridge.formatShortSize(app.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        AccessibleSwitchRow(
            label = "Include Encrypted Safe Vault (${counts["Vault"] ?: state.vaultItems.size})",
            checked = includeVault,
            enabled = !state.isBuildingCloneBundle,
            onCheckedChange = { includeVault = it }
        )

        if (includeVault) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ext.warningBg
            ) {
                Text(
                    "Vault files remain ChaCha20-Poly1305 encrypted (.nxvault) over the stream; you will still need your Safe Vault passcode on the target device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.warningFg,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (state.isBuildingCloneBundle && state.cloneStatusText.isNotBlank()) {
            Text(
                text = state.cloneStatusText,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.primary,
                fontWeight = FontWeight.SemiBold
            )
        }

        val hasAnySelection = includeContacts || includePhotos || includeVideos ||
            includeAudio || includeDocs || (includeApps && selectedAppPackages.isNotEmpty()) || includeVault

        Button(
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
                    }
                )
            },
            enabled = !state.isBuildingCloneBundle && hasAnySelection,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
        ) {
            if (state.isBuildingCloneBundle) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = scheme.onPrimary
                )
                Spacer(Modifier.width(8.dp))
                Text("Preparing Direct Stream...", maxLines = 1)
            } else {
                Text(
                    text = if (targetPeerObj != null) {
                        "Stream Migration to ${targetPeerObj.displayName}"
                    } else {
                        "Stage Selected Items for Migration"
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun LanConfigSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    var alias by remember(state.alias) { mutableStateOf(state.alias) }
    var discoveryPort by remember(state.discoveryPort) { mutableStateOf(state.discoveryPort.toString()) }
    var transferPort by remember(state.transferPort) { mutableStateOf(state.transferPort.toString()) }
    var webPort by remember(state.browserSharePort) { mutableStateOf(state.browserSharePort.toString()) }
    var multicast by remember(state.multicastAddress) { mutableStateOf(state.multicastAddress) }
    var configError by remember { mutableStateOf<String?>(null) }
    var manualEndpoint by remember { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }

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
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = discoveryPort,
                onValueChange = {
                    discoveryPort = it.filter(Char::isDigit).take(5)
                    configError = null
                },
                modifier = Modifier.weight(1f),
                label = { Text("Discovery UDP") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true
            )
            OutlinedTextField(
                value = transferPort,
                onValueChange = {
                    transferPort = it.filter(Char::isDigit).take(5)
                    configError = null
                },
                modifier = Modifier.weight(1f),
                label = { Text("Transfer TCP") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = webPort,
                onValueChange = {
                    webPort = it.filter(Char::isDigit).take(5)
                    configError = null
                },
                modifier = Modifier.weight(1f),
                label = { Text("Web Share Port") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true
            )
            OutlinedTextField(
                value = multicast,
                onValueChange = {
                    multicast = it
                    configError = null
                },
                modifier = Modifier.weight(1.35f),
                label = { Text("Multicast IPv4") },
                singleLine = true
            )
        }

        configError?.let { err ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = scheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        Button(
            onClick = {
                val validationErr = NexSendAndroidBridge.validateLanConfig(
                    discoveryPortStr = discoveryPort,
                    transferPortStr = transferPort,
                    webPortStr = webPort,
                    multicastAddr = multicast
                )
                if (validationErr != null) {
                    configError = validationErr
                    return@Button
                }
                configError = null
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
                    .put("discovery_port", discoveryPort.trim().toInt())
                    .put("transfer_port", transferPort.trim().toInt())
                    .put("browser_share_port", webPort.trim().toInt())
                    .put("multicast_address", multicast.trim())
                    .put("ignore_vpn", state.ignoreVpn)
                    .put("encryption_enabled", state.encryptionEnabled)
                bridge.dispatchCommand(netPayload.toString(), "LAN settings applied")
                onDismiss()
            },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Apply & Rebind Sockets", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        HorizontalDivider(color = scheme.outlineVariant)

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
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
        ) {
            Text("Add Manual Peer", maxLines = 1)
        }
    }
}

@Composable
fun GroupRoomSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    var joinCode by remember { mutableStateOf("") }
    var dropTitle by remember { mutableStateOf("") }

    val otherRoomMemberIds = remember(state.roomMembers, state.deviceId) {
        state.roomMembers
            .map { it.deviceId }
            .filter { it.isNotBlank() && it != state.deviceId }
            .toSet()
    }
    val roomTargetPeers = remember(state.nearbyPeers, otherRoomMemberIds) {
        if (otherRoomMemberIds.isNotEmpty()) {
            state.nearbyPeers.filter { it.deviceId in otherRoomMemberIds }
        } else {
            emptyList()
        }
    }

    NexSendSheetContainer(
        title = "Group Share Room",
        subtitle = "Collaborate and send queued files to room members on this LAN.",
        onDismiss = onDismiss
    ) {
        if (!state.activeRoomCode.isNullOrBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = scheme.primaryContainer),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Active Room: ${state.activeRoomCode}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onPrimaryContainer
                    )
                    Text(
                        "Connected members: ${state.roomMemberCount} (${roomTargetPeers.size} reachable peer(s))",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onPrimaryContainer
                    )
                    if (state.roomMembers.isNotEmpty()) {
                        state.roomMembers.forEach { member ->
                            val isSelf = member.deviceId == state.deviceId
                            Text(
                                "• ${member.displayName} (${member.platform})${if (isSelf) " — You" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onPrimaryContainer
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { bridge.copyTextToClipboard("Room Code", state.activeRoomCode) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Code", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = {
                                bridge.dispatchCommand(
                                    JSONObject().put("command", "leave_room").toString(),
                                    "Left group room"
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Leave Room", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            // Real Multi-Peer Room File Transfer
            if (state.stagedItems.isNotEmpty()) {
                Button(
                    onClick = {
                        bridge.sendStagedToPeers(roomTargetPeers)
                        val summary = "${state.stagedItems.size} file(s) sent to room"
                        bridge.dropRoomItem(summary, state.stagedItems.sumOf { it.sizeBytes })
                        onDismiss()
                    },
                    enabled = roomTargetPeers.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(NexSendIcons.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (roomTargetPeers.isNotEmpty()) {
                            "Send Queued (${state.stagedItems.size}) to ${roomTargetPeers.size} Room Peer(s)"
                        } else {
                            "Waiting for Room Peers to Join..."
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (roomTargetPeers.isEmpty()) {
                    Text(
                        text = "Share room code ${state.activeRoomCode} with another NexSend device on this Wi-Fi to enable group file transfers.",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(color = scheme.outlineVariant)
            Text("Post Room Note", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = dropTitle,
                    onValueChange = { dropTitle = it },
                    label = { Text("Note for room feed") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        val clean = dropTitle.trim()
                        if (clean.isNotEmpty()) {
                            bridge.dropRoomItem(clean, clean.toByteArray().size.toLong())
                            roomTargetPeers.forEach { peer ->
                                bridge.sendTextToPeer(peer, clean)
                            }
                            dropTitle = ""
                        }
                    },
                    enabled = dropTitle.isNotBlank(),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Send Note")
                }
            }
            if (state.roomDroppedItems.isNotEmpty()) {
                Text("Room Activity (${state.roomDroppedItems.size})", style = MaterialTheme.typography.titleSmall)
                state.roomDroppedItems.forEach { dropped ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerHigh),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(dropped.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "From ${dropped.senderName} • ${NexSendAndroidBridge.formatShortSize(dropped.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant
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
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Create New Group Room")
            }

            HorizontalDivider(color = scheme.outlineVariant)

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
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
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
    onPickCustomDownloadFolder: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    var aliasDraft by remember(state.alias) { mutableStateOf(state.alias) }

    NexSendSheetContainer(
        title = "Device Identity",
        subtitle = state.deviceModel,
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = aliasDraft,
            onValueChange = { aliasDraft = it.take(40) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Device Display Name") },
            singleLine = true
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val clean = aliasDraft.trim()
                    if (clean.isNotEmpty()) {
                        bridge.dispatchCommand(
                            JSONObject()
                                .put("command", "set_device_alias")
                                .put("alias", clean)
                                .toString(),
                            "Device name updated to $clean"
                        )
                    }
                },
                enabled = aliasDraft.trim().isNotEmpty() && aliasDraft.trim() != state.alias,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Save Name", maxLines = 1)
            }
            OutlinedButton(
                onClick = {
                    bridge.dispatchCommand(
                        JSONObject().put("command", "generate_random_alias").toString(),
                        "Generated new device alias"
                    )
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Randomize", maxLines = 1)
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = scheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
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
                    "Receive Folder: ${state.downloadDir}",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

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
                Spacer(Modifier.width(6.dp))
                Text("Receive Folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = { bridge.copyTextToClipboard("Device Fingerprint", state.fingerprintHex) },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Fingerprint", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun InstalledAppIconBadge(packageName: String) {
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
            if (loaded != null) {
                appIconCache.put(packageName, loaded)
            }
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
    onSelectPeer: (PeerUiModel) -> Unit = {},
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    val peers = remember(state.nearbyPeers, q) {
        if (q.isEmpty()) state.nearbyPeers.take(4)
        else state.nearbyPeers.filter {
            it.displayName.lowercase().contains(q) ||
                it.platform.lowercase().contains(q) ||
                it.ipPort.lowercase().contains(q)
        }.take(6)
    }
    val savedPeers = remember(state.trustedDevices, state.nearbyPeers, q) {
        if (q.isEmpty()) emptyList()
        else {
            val onlineIds = state.nearbyPeers.mapTo(HashSet()) { it.deviceId }
            state.trustedDevices.filter {
                it.deviceId !in onlineIds &&
                    (it.displayName.lowercase().contains(q) || it.platform.lowercase().contains(q))
            }.take(4)
        }
    }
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

    val allEmpty = peers.isEmpty() && savedPeers.isEmpty() && recents.isEmpty() &&
        received.isEmpty() && apps.isEmpty() && vault.isEmpty() && history.isEmpty()

    NexSendSheetContainer(
        title = "Global Search",
        subtitle = "Search nearby peers, received downloads, gallery, apps, history, and vault.",
        scrollable = false,
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { query = "" },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                    }
                }
            },
            placeholder = { Text("Type peer name, filename, or app...") },
            singleLine = true
        )

        if (allEmpty) {
            Text(
                if (q.isEmpty()) "No nearby peers or recent items yet." else "No results matching \"$query\".",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(peers, key = { "peer-${it.deviceId}" }) { peer ->
                    SearchResultRow(
                        title = peer.displayName,
                        subtitle = "Online Peer • ${peer.platform} • ${peer.ipPort}",
                        actionLabel = if (state.stagedItems.isNotEmpty()) "Send" else "Select",
                        onClick = {
                            onSelectPeer(peer)
                            onDismiss()
                        }
                    )
                }
                items(savedPeers, key = { "saved-${it.deviceId}" }) { saved ->
                    SearchResultRow(
                        title = saved.displayName,
                        subtitle = "Saved Peer (Offline) • ${saved.platform}",
                        actionLabel = "Copy ID",
                        onClick = {
                            bridge.copyTextToClipboard("Peer Device ID", saved.deviceId)
                            onDismiss()
                        }
                    )
                }
                items(recents, key = { "rec-${it.id}" }) { rec ->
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
                items(received, key = { "rx-${it.id}" }) { item ->
                    SearchResultRow(
                        title = item.name,
                        subtitle = "Received • ${NexSendAndroidBridge.formatShortSize(item.sizeBytes)}",
                        actionLabel = "Open",
                        onClick = {
                            bridge.openFilePath(
                                item.contentUriString.ifBlank { item.localPath },
                                displayNameHint = item.name
                            )
                            onDismiss()
                        }
                    )
                }
                items(apps, key = { "app-${it.packageName}" }) { app ->
                    SearchResultRow(
                        title = app.appName,
                        subtitle = "App • ${NexSendAndroidBridge.formatShortSize(app.sizeBytes)}",
                        actionLabel = "Stage APK",
                        onClick = {
                            bridge.stageInstalledApp(app) {
                                onStagedFromSearch()
                                onDismiss()
                            }
                        }
                    )
                }
                items(vault, key = { "vault-${it.id}" }) { v ->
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
                items(history, key = { "hist-${it.transferId}" }) { h ->
                    SearchResultRow(
                        title = h.fileName,
                        subtitle = "${h.direction} • ${h.peerName} • ${h.status}",
                        actionLabel = if (h.savedPaths.isNotEmpty()) "Open" else "Copy",
                        onClick = {
                            if (h.savedPaths.isNotEmpty()) {
                                bridge.openFilePath(
                                    h.savedPaths.first(),
                                    displayNameHint = h.fileName,
                                    transferIdHint = h.transferId
                                )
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
            .defaultMinSize(minHeight = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                actionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IncomingTransferConsentDialog(
    prompt: IncomingTransferPromptUiModel,
    defaultDownloadDir: String,
    storageFreeGb: Int,
    inlineSasPrompt: SasPairingPromptUiModel? = null,
    onDecision: (
        decision: String,
        overrideTreeUri: Uri?,
        overrideSaveDirLabel: String?,
        acceptedFileIds: List<String>?,
        acceptedRelPaths: List<String>?
    ) -> Unit
) {
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme

    val offerItems = remember(prompt) {
        if (prompt.items.isNotEmpty()) {
            prompt.items
        } else {
            prompt.itemNames.mapIndexed { idx, name ->
                IncomingOfferItemUiModel(
                    fileId = "item-$idx",
                    relativePath = name,
                    sizeBytes = if (prompt.itemNames.size == 1) prompt.totalBytes else 0L,
                    mimeType = "application/octet-stream",
                    thumbnailBase64 = null,
                    isExecutableWarning = NexSendAndroidBridge.isExecutableOrRiskyFileName(name)
                )
            }
        }
    }

    var selectedFileIds by remember(prompt.transferId) {
        mutableStateOf(offerItems.map { it.fileId }.toSet())
    }
    var showAllFiles by rememberSaveable(prompt.transferId) { mutableStateOf(false) }
    var overrideTreeUri by remember(prompt.transferId) { mutableStateOf<Uri?>(null) }
    var overrideLabel by remember(prompt.transferId) { mutableStateOf<String?>(null) }

    val customDestLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            overrideTreeUri = uri
            val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            overrideLabel = docId?.substringAfter(':', docId)?.ifBlank { "Selected Folder" } ?: "Selected Folder"
        }
    }

    val effectiveSasDigits = prompt.sasDigits?.takeIf { it.isNotBlank() } ?: inlineSasPrompt?.sasDigits
    val effectiveSasEmojis = prompt.sasEmojis.ifEmpty { inlineSasPrompt?.sasEmojis.orEmpty() }
    val hasRiskyFile = prompt.hasExecutableWarning || offerItems.any { it.isExecutableWarning }

    val visibleItems = if (showAllFiles || offerItems.size <= 4) offerItems else offerItems.take(4)
    val selectedSizeBytes = remember(selectedFileIds, offerItems, prompt.totalBytes) {
        if (offerItems.isEmpty() || selectedFileIds.size == offerItems.size) {
            prompt.totalBytes
        } else {
            offerItems.filter { it.fileId in selectedFileIds }.sumOf { it.sizeBytes }
        }
    }
    val canAccept = offerItems.isEmpty() || selectedFileIds.isNotEmpty()

    fun submitDecision(decision: String) {
        val isSelective = offerItems.isNotEmpty() && selectedFileIds.size < offerItems.size
        val acceptedIds = if (isSelective) selectedFileIds.toList() else null
        val acceptedPaths = if (isSelective) {
            offerItems.filter { it.fileId in selectedFileIds }.map { it.relativePath }
        } else {
            null
        }
        onDecision(decision, overrideTreeUri, overrideLabel, acceptedIds, acceptedPaths)
    }

    Dialog(
        onDismissRequest = { /* Require explicit Accept / Decline */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(28.dp),
            color = scheme.surfaceContainerHigh,
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Incoming from ${prompt.senderName}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${selectedFileIds.size.coerceAtLeast(if (offerItems.isEmpty()) prompt.itemCount else 0)} of ${prompt.itemCount} item(s) • ${NexSendAndroidBridge.formatShortSize(selectedSizeBytes)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary
                )

                if (hasRiskyFile) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.errorContainer,
                        border = BorderStroke(1.dp, scheme.error)
                    ) {
                        Text(
                            text = "Security Warning: Includes an executable or Android package (.apk / script). Only accept if you trust ${prompt.senderName}.",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (!prompt.textPreview.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = scheme.surfaceContainer
                    ) {
                        Text(
                            text = prompt.textPreview,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                // File Selection & Sender Thumbnail Previews
                if (offerItems.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.surfaceContainerLow
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            visibleItems.forEach { item ->
                                val isChecked = item.fileId in selectedFileIds
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .toggleable(
                                            value = isChecked,
                                            role = Role.Checkbox,
                                            onValueChange = { checked ->
                                                selectedFileIds = if (checked) {
                                                    selectedFileIds + item.fileId
                                                } else {
                                                    selectedFileIds - item.fileId
                                                }
                                            }
                                        )
                                        .padding(horizontal = 4.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Checkbox(checked = isChecked, onCheckedChange = null)
                                    IncomingOfferThumbnail(base64Thumb = item.thumbnailBase64)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.relativePath,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (item.sizeBytes > 0L) {
                                            Text(
                                                text = NexSendAndroidBridge.formatShortSize(item.sizeBytes),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                            if (offerItems.size > 4) {
                                TextButton(
                                    onClick = { showAllFiles = !showAllFiles },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(
                                        if (showAllFiles) "Collapse file list"
                                        else "Show all ${offerItems.size} files"
                                    )
                                }
                            }
                        }
                    }
                }

                // Inline SAS Verification
                if (!effectiveSasDigits.isNullOrBlank() || effectiveSasEmojis.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.surfaceContainer
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Verify Security Code (SAS)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            if (!effectiveSasDigits.isNullOrBlank()) {
                                SegmentedCodeStrip(code = effectiveSasDigits)
                            }
                            if (effectiveSasEmojis.isNotEmpty()) {
                                Text(
                                    effectiveSasEmojis.joinToString("  "),
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                        }
                    }
                }

                // Save Destination + Per-Transfer Override
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = scheme.surfaceContainerLow
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        ) {
                            Text(
                                text = "Save to: ${overrideLabel ?: defaultDownloadDir}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "$storageFreeGb GB available on device",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (storageFreeGb <= 1) ext.warningFg else scheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = { customDestLauncher.launch(overrideTreeUri) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Save to...", maxLines = 1)
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { submitDecision("Decline") },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Decline", maxLines = 1, softWrap = false)
                    }
                    FilledTonalButton(
                        onClick = { submitDecision("AlwaysAcceptFromDevice") },
                        enabled = canAccept,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Always", maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = { submitDecision("Accept") },
                        enabled = canAccept,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Accept", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun IncomingOfferThumbnail(base64Thumb: String?) {
    if (base64Thumb.isNullOrBlank()) return
    val decodedBitmap = remember(base64Thumb) {
        runCatching {
            val clean = base64Thumb.substringAfter("base64,", base64Thumb).trim()
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }
    if (decodedBitmap != null) {
        Image(
            bitmap = decodedBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
        )
    }
}

@Composable
fun SasPairingVerificationDialog(
    prompt: SasPairingPromptUiModel,
    onDecision: (confirmed: Boolean, trustDevice: Boolean) -> Unit
) {
    AlertDialog(
        onDismissRequest = { /* Require explicit verification */ },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("Verify Security Code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Confirm the 6-digit code and emojis below match ${prompt.peerName} before trusting this connection.",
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
        onDismissRequest = { /* Require explicit decision */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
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
                            text = "Wants to open your Web Share portal on this Wi-Fi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = "Choose Allow Once for a single visit, or Allow & Keep Active to remember this browser session until you stop Web Share.",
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
                        Text("Allow & Keep Active", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                    }
                    FilledTonalButton(
                        onClick = { onDecision(true, false) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Allow Once", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { onDecision(false, false) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("Decline Visit", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    onForget: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme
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
        isBlocked -> scheme.errorContainer
        else -> scheme.surfaceContainerHighest
    }
    val statusFg = when {
        isMyDevice || isTrusted -> ext.successFg
        isBlocked -> scheme.onErrorContainer
        else -> scheme.onSurfaceVariant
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
            color = scheme.surfaceContainerHigh,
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
                    color = scheme.surfaceContainerLow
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
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Text(
                    text = when {
                        isBlocked -> "This device is blocked from discovering or sending files to you."
                        isMyDevice -> "Marked as one of your own personal devices for seamless transfers."
                        isTrusted -> "Trusted peers appear as Paired and can auto-save when Quick Save is set to Trusted."
                        else -> "Mark this device as Trusted, My Device, or Block it."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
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
                    } else {
                        Button(
                            onClick = {
                                onSetTrust(if (isTrusted || isMyDevice) "Unknown" else "Trusted")
                                onDismiss()
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                text = if (isTrusted || isMyDevice) "Remove Trust" else "Trust Device",
                                maxLines = 1,
                                softWrap = false,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (!isMyDevice) {
                            FilledTonalButton(
                                onClick = {
                                    onSetTrust("MyDevice")
                                    onDismiss()
                                },
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Mark as My Device", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                onSetTrust("Blocked")
                                onDismiss()
                            },
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.6f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Block Device", maxLines = 1, softWrap = false)
                        }
                    }

                    if (onForget != null) {
                        TextButton(
                            onClick = {
                                onForget()
                                onDismiss()
                            },
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = scheme.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Forget Saved Device", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    var showAll by rememberSaveable(approval.requestId) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { /* Require explicit decision */ },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("Browser Upload Request") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Client: ${approval.clientLabel}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "${approval.fileNames.size} file(s) • ${NexSendAndroidBridge.formatShortSize(approval.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (approval.fileNames.isNotEmpty()) {
                    val displayed = if (showAll || approval.fileNames.size <= 5) {
                        approval.fileNames
                    } else {
                        approval.fileNames.take(5)
                    }
                    Text(
                        displayed.joinToString("\n") { "• $it" },
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (approval.fileNames.size > 5) {
                        TextButton(
                            onClick = { showAll = !showAll },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                if (showAll) "Collapse list"
                                else "Show all ${approval.fileNames.size} files"
                            )
                        }
                    }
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
        title = "Enter Peer Code or IP",
        subtitle = "Connect directly via 6-digit pairing code, LAN/VPN IP, or nexsend:// link.",
        onDismiss = onDismiss
    ) {
        OutlinedTextField(
            value = endpoint,
            onValueChange = {
                endpoint = it
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("6-digit code, IP[:port], or nexsend:// link") },
            placeholder = { Text("482-910 or 192.168.1.42:${state.transferPort}") },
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
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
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
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Connect")
            }
        }
    }
}
