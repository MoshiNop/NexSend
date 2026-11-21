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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.BrowserUploadApprovalUiModel
import app.nexsend.bridge.BrowserVisitorApprovalUiModel
import app.nexsend.bridge.IncomingOfferItemUiModel
import app.nexsend.bridge.IncomingTextUiModel
import app.nexsend.bridge.IncomingTransferPromptUiModel
import app.nexsend.bridge.LocalSendPinPromptUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.SasPairingPromptUiModel
import app.nexsend.ui.components.AccessibleSwitchRow
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.design.LocalNexSendSnackbarHostState
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.design.NexSendSnackbarHost
import app.nexsend.ui.design.SegmentedCodeStrip
import app.nexsend.ui.glass.GlassChip
import app.nexsend.ui.glass.GlassDialog
import app.nexsend.ui.glass.GlassLoader
import app.nexsend.ui.glass.GlassPill
import app.nexsend.ui.glass.GlassSheet
import app.nexsend.ui.glass.GlassTextField
import app.nexsend.ui.glass.SheetHeader
import app.nexsend.ui.glass.WashPanel
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.LocalNexSendColors
import app.nexsend.ui.theme.clear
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
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    GlassSheet(
        onDismiss = onDismiss,
        footerOverlay = {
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
    ) {
        SheetHeader(title = title, subtitle = subtitle, onClose = onDismiss)
        val baseModifier = Modifier
            .weight(1f, fill = false)
            .fillMaxWidth()
            .let { mod -> if (scrollable) mod.verticalScroll(rememberScrollState()) else mod }
            .padding(horizontal = 20.dp)
            .padding(top = 6.dp, bottom = if (footer == null) 20.dp else 10.dp)

        Column(
            modifier = baseModifier,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            content()
        }
        if (footer != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 6.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                footer()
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
            GlassPill(
                label = "Any Files",
                onClick = { onDismissForPicker(); onPickFiles() },
                leading = { Icon(NexSendIcons.Folder, contentDescription = null, modifier = Modifier.size(17.dp)) },
                horizontalPadding = 12.dp,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            GlassPill(
                label = "Folder",
                onClick = { onDismissForPicker(); onPickFolder() },
                leading = { Icon(NexSendIcons.Folder, contentDescription = null, modifier = Modifier.size(17.dp)) },
                horizontalPadding = 12.dp,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GlassPill(
                label = "Photos",
                onClick = { onDismissForPicker(); onPickPhotos() },
                leading = { Icon(NexSendIcons.Photo, contentDescription = null, modifier = Modifier.size(17.dp)) },
                horizontalPadding = 12.dp,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            GlassPill(
                label = "Videos",
                onClick = { onDismissForPicker(); onPickVideos() },
                leading = { Icon(NexSendIcons.Video, contentDescription = null, modifier = Modifier.size(17.dp)) },
                horizontalPadding = 12.dp,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
        }
        GlassPill(
            label = "Paste Clipboard",
            onClick = { onDismissForPicker(); onPasteClipboard() },
            leading = { Icon(NexSendIcons.Paste, contentDescription = null, modifier = Modifier.size(17.dp)) },
            maxLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Text("Quick Text Note", style = ClearType.item, color = clear.ink)
        GlassTextField(
            value = quickNote,
            onValueChange = { quickNote = it },
            placeholder = if (!targetPeerName.isNullOrBlank()) "Message or link for $targetPeerName"
            else "Message or link to stage",
            singleLine = false,
            maxLines = 5,
        )
        GlassPill(
            label = if (!targetPeerName.isNullOrBlank()) "Send Text Note" else "Stage Text Note",
            accent = Candy.Sky,
            enabled = quickNote.isNotBlank(),
            onClick = {
                val trimmed = quickNote.trim()
                if (trimmed.isNotEmpty()) {
                    onSendTextNote(trimmed)
                    onDismissForPicker()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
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
                    GlassPill(
                        label = "Copy Code",
                        onClick = { bridge.copyTextToClipboard("Pairing Code", state.browserShareCode) },
                        leading = { Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        horizontalPadding = 12.dp,
                    )
                }
            }
        }

        Text("Discovery Visibility", style = ClearType.item, color = clear.ink)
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
                GlassChip(
                    label = modeLabel,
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
                    accent = Candy.Lime,
                )
            }
        }

        val timerSuffix = state.timerRemainingSecs?.let { " (${it}s left)" } ?: ""
        GlassPill(
            label = "Enable 10-Min Visible Mode$timerSuffix",
            accent = Candy.Grape,
            maxLines = 2,
            onClick = {
                bridge.dispatchCommand(
                    JSONObject().put("command", "enable_everyone_for_ten_minutes").toString(),
                    "Visible to nearby devices for 10 minutes"
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )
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
                        GlassPill(
                            label = "Copy SSID",
                            onClick = { bridge.copyTextToClipboard("Hotspot SSID", state.hotspotSsid) },
                            leading = { Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            horizontalPadding = 12.dp,
                            maxLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.hotspotPass.isNotBlank()) {
                            GlassPill(
                                label = "Copy Key",
                                onClick = {
                                    bridge.copyTextToClipboard("Hotspot Password", state.hotspotPass, isSensitive = true)
                                },
                                leading = { Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                horizontalPadding = 12.dp,
                                maxLines = 2,
                                modifier = Modifier.weight(1f),
                            )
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

                GlassPill(
                    label = when {
                        state.isStartingHotspot -> "Starting Hotspot..."
                        state.hotspotActive -> "Stop Hotspot"
                        else -> "Start Hotspot"
                    },
                    accent = if (state.hotspotActive) Candy.Tomato else Candy.Sky,
                    enabled = !state.isStartingHotspot,
                    leading = if (state.isStartingHotspot) {
                        {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                        }
                    } else null,
                    maxLines = 2,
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
                    modifier = Modifier.fillMaxWidth(),
                )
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
                        GlassPill(
                            label = "Copy SSID",
                            onClick = { bridge.copyTextToClipboard("Wi-Fi Direct SSID", state.wifiDirectSsid) },
                            horizontalPadding = 12.dp,
                            maxLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                        GlassPill(
                            label = "Copy Key",
                            onClick = {
                                bridge.copyTextToClipboard("Wi-Fi Direct Key", state.wifiDirectPass, isSensitive = true)
                            },
                            horizontalPadding = 12.dp,
                            maxLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Text(
                        text = "Creates a DIRECT-NX-* Group Owner link preferring 5 GHz (API 29+) while keeping existing Wi-Fi connected on dual-band chipsets.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }

                GlassPill(
                    label = when {
                        state.isStartingWifiDirect -> "Starting Wi-Fi Direct..."
                        state.wifiDirectActive -> "Stop Wi-Fi Direct"
                        else -> "Start 5 GHz Wi-Fi Direct"
                    },
                    accent = if (state.wifiDirectActive) Candy.Tomato else Candy.Sky,
                    enabled = !state.isStartingWifiDirect,
                    leading = if (state.isStartingWifiDirect) {
                        { CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White) }
                    } else null,
                    maxLines = 2,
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
                    modifier = Modifier.fillMaxWidth(),
                )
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
            GlassPill(
                label = "Wi-Fi Settings",
                onClick = { bridge.openAndroidWifiSettings() },
                leading = { Icon(NexSendIcons.WifiDirect, contentDescription = null, modifier = Modifier.size(17.dp)) },
                horizontalPadding = 10.dp,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            GlassPill(
                label = "Bluetooth",
                onClick = { bridge.openAndroidBluetoothSettings() },
                leading = { Icon(NexSendIcons.Bluetooth, contentDescription = null, modifier = Modifier.size(17.dp)) },
                horizontalPadding = 10.dp,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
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
            GlassTextField(
                value = pinInput,
                onValueChange = {
                    pinInput = it.take(32)
                    pinFeedback = null
                },
                placeholder = "New Vault Passcode (6+ chars)",
                visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailing = {
                    GlassChip(
                        label = if (showPasscode) "Hide" else "Show",
                        selected = showPasscode,
                        onClick = { showPasscode = !showPasscode },
                    )
                },
            )
            GlassTextField(
                value = confirmPinInput,
                onValueChange = {
                    confirmPinInput = it.take(32)
                    pinFeedback = null
                },
                placeholder = "Confirm Vault Passcode",
                visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            if (!pinFeedback.isNullOrBlank()) {
                Text(pinFeedback!!, style = ClearType.sub, color = Candy.Tomato)
            }
            GlassPill(
                label = if (isBusy) "Deriving Vault Key..." else "Create & Unlock Vault",
                accent = Candy.Grape,
                enabled = !isBusy && pinInput.length >= 6 && confirmPinInput.isNotEmpty(),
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
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (!state.vaultUnlocked) {
            Text(
                text = "Enter your Safe Vault passcode to decrypt and manage locked files.",
                style = ClearType.body,
                color = clear.muted
            )
            GlassTextField(
                value = pinInput,
                onValueChange = {
                    pinInput = it.take(32)
                    pinFeedback = null
                },
                placeholder = "Vault Passcode",
                visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailing = {
                    GlassChip(
                        label = if (showPasscode) "Hide" else "Show",
                        selected = showPasscode,
                        onClick = { showPasscode = !showPasscode },
                    )
                },
            )
            if (!pinFeedback.isNullOrBlank()) {
                Text(pinFeedback!!, style = ClearType.sub, color = Candy.Tomato)
            }
            GlassPill(
                label = if (isBusy) "Unlocking Vault..." else "Unlock Safe Vault",
                accent = Candy.Grape,
                enabled = !isBusy && pinInput.length >= 4,
                onClick = {
                    isBusy = true
                    bridge.setupOrUnlockSafeVaultAsync(pinInput) { ok ->
                        isBusy = false
                        pinFeedback = if (ok) null else "Incorrect passcode or rate-limited — check status notice."
                        if (ok) pinInput = ""
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassPill(
                    label = "Pick File to Encrypt",
                    accent = Candy.Grape,
                    horizontalPadding = 12.dp,
                    maxLines = 2,
                    onClick = onPickFilesForVault,
                    modifier = Modifier.weight(1f),
                )
                GlassPill(
                    label = "Lock Vault",
                    horizontalPadding = 12.dp,
                    maxLines = 2,
                    onClick = { bridge.lockSafeVaultSession() },
                )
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
                            GlassChip(
                                label = "Export",
                                selected = false,
                                horizontalPadding = 10.dp,
                                onClick = { bridge.unlockFromSafeVault(item, null) },
                            )
                            GlassChip(
                                label = "Delete",
                                selected = false,
                                accent = Candy.Tomato,
                                horizontalPadding = 10.dp,
                                onClick = { confirmDeleteVaultItem = item },
                            )
                        }
                    }
                }
                confirmDeleteVaultItem?.let { itemToDelete ->
                    GlassDialog(onDismiss = { confirmDeleteVaultItem = null }) {
                        Text("Delete from Safe Vault?", style = ClearType.heading.copy(fontSize = 20.sp), color = clear.ink)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Permanently remove encrypted file \"${itemToDelete.name}\"? This cannot be undone.",
                            style = ClearType.body,
                            color = clear.muted,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            GlassPill(label = "Cancel", onClick = { confirmDeleteVaultItem = null }, modifier = Modifier.weight(1f))
                            GlassPill(
                                label = "Delete Permanently",
                                accent = Candy.Tomato,
                                onClick = {
                                    bridge.deleteFromSafeVault(itemToDelete)
                                    confirmDeleteVaultItem = null
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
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
                        GlassPill(
                            label = "Restore",
                            accent = Candy.Sky,
                            horizontalPadding = 12.dp,
                            onClick = { bridge.restoreFromTrash(item) },
                        )
                    }
                }
            }

            if (!confirmEmpty) {
                GlassPill(
                    label = "Empty Trash",
                    accent = Candy.Tomato,
                    onClick = { confirmEmpty = true },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassPill(
                        label = "Cancel",
                        onClick = { confirmEmpty = false },
                        modifier = Modifier.weight(1f),
                    )
                    GlassPill(
                        label = "Confirm Empty",
                        accent = Candy.Tomato,
                        maxLines = 2,
                        onClick = {
                            confirmEmpty = false
                            bridge.emptyTrash()
                        },
                        modifier = Modifier.weight(1f),
                    )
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
        onDismiss = onDismiss,
        footer = if (filtered.isNotEmpty()) {
            {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectedPackages.isNotEmpty()) {
                        GlassPill(
                            label = "Clear",
                            enabled = !state.isStagingFiles,
                            horizontalPadding = 12.dp,
                            onClick = { selectedPackages = emptySet() },
                        )
                    }
                    GlassPill(
                        label = when {
                            state.isStagingFiles -> "Packaging APK(s)..."
                            selectedPackages.isEmpty() -> "Select App(s) Above"
                            else -> "Stage Selected (${selectedPackages.size})"
                        },
                        accent = Candy.Sky,
                        enabled = selectedPackages.isNotEmpty() && !state.isStagingFiles,
                        leading = if (state.isStagingFiles) {
                            {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                            }
                        } else null,
                        horizontalPadding = 12.dp,
                        maxLines = 2,
                        onClick = {
                            val chosen = state.installedApps.filter { it.packageName in selectedPackages }
                            bridge.stageInstalledAppsBatch(chosen) {
                                onStagedApp()
                                onDismiss()
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else null,
    ) {
        GlassTextField(
            value = filter,
            onValueChange = { filter = it },
            placeholder = "Filter ${state.installedApps.size} installed apps...",
            leading = { Icon(LucideIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailing = if (filter.isNotEmpty()) {
                {
                    app.nexsend.ui.glass.GlassCircle(onClick = { filter = "" }, size = 34.dp) {
                        Icon(LucideIcons.Close, contentDescription = "Clear filter", modifier = Modifier.size(15.dp))
                    }
                }
            } else null,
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
                    .weight(1f, fill = false),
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
    val hasAnySelection = includeContacts || includePhotos || includeVideos ||
        includeAudio || includeDocs || (includeApps && selectedAppPackages.isNotEmpty()) || includeVault

    NexSendSheetContainer(
        title = "Streaming Device Migration",
        subtitle = "Streams Contacts (.vcf), full MediaStore libraries, and selected user APKs directly to your target peer without double-zipping gigabytes onto internal storage.",
        onDismiss = {
            if (!state.isBuildingCloneBundle) onDismiss()
        },
        footer = {
            GlassPill(
                label = when {
                    state.isBuildingCloneBundle -> "Preparing Direct Stream..."
                    targetPeerObj != null -> "Stream Migration to ${targetPeerObj.displayName}"
                    else -> "Stage Selected Items for Migration"
                },
                accent = Candy.Sky,
                enabled = !state.isBuildingCloneBundle && hasAnySelection,
                leading = if (state.isBuildingCloneBundle) {
                    {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                    }
                } else null,
                horizontalPadding = 12.dp,
                maxLines = 2,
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
                modifier = Modifier.fillMaxWidth(),
            )
        },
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
                    GlassPill(
                        label = "Grant Media Access",
                        accent = Candy.Sky,
                        maxLines = 2,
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
                    )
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
                GlassChip(
                    label = "Stream to ${peer.displayName}",
                    selected = selectedTargetPeerId == peer.deviceId,
                    onClick = { selectedTargetPeerId = peer.deviceId },
                    accent = Candy.Sky,
                )
            }
            GlassChip(
                label = "Stage in Transfer Queue",
                selected = selectedTargetPeerId.isBlank() || targetPeerObj == null,
                onClick = { selectedTargetPeerId = "" },
                accent = Candy.Grape,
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
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassChip(
                    label = if (showAppPickerList) "Hide App Checklist" else "Choose Specific Apps (${selectedAppPackages.size})",
                    selected = showAppPickerList,
                    accent = Candy.Sky,
                    horizontalPadding = 12.dp,
                    onClick = { showAppPickerList = !showAppPickerList },
                )
                if (showAppPickerList) {
                    GlassChip(
                        label = "All",
                        selected = false,
                        horizontalPadding = 12.dp,
                        onClick = {
                            selectedAppPackages = state.installedApps.map { it.packageName }.toSet()
                        },
                    )
                    GlassChip(
                        label = "None",
                        selected = false,
                        horizontalPadding = 12.dp,
                        onClick = { selectedAppPackages = emptySet() },
                    )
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
        Text("Device Alias", style = ClearType.label, color = clear.muted)
        GlassTextField(
            value = alias,
            onValueChange = { alias = it },
            placeholder = "Device Alias",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Discovery UDP", style = ClearType.hint, color = clear.muted)
                GlassTextField(
                    value = discoveryPort,
                    onValueChange = {
                        discoveryPort = it.filter(Char::isDigit).take(5)
                        configError = null
                    },
                    placeholder = "53318",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Transfer TCP", style = ClearType.hint, color = clear.muted)
                GlassTextField(
                    value = transferPort,
                    onValueChange = {
                        transferPort = it.filter(Char::isDigit).take(5)
                        configError = null
                    },
                    placeholder = "53319",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Web Share Port", style = ClearType.hint, color = clear.muted)
                GlassTextField(
                    value = webPort,
                    onValueChange = {
                        webPort = it.filter(Char::isDigit).take(5)
                        configError = null
                    },
                    placeholder = "53320",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            Column(Modifier.weight(1.35f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Multicast IPv4", style = ClearType.hint, color = clear.muted)
                GlassTextField(
                    value = multicast,
                    onValueChange = {
                        multicast = it
                        configError = null
                    },
                    placeholder = "239.255.77.88",
                )
            }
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

        GlassPill(
            label = "Apply & Rebind Sockets",
            accent = Candy.Sky,
            maxLines = 2,
            onClick = {
                val validationErr = NexSendAndroidBridge.validateLanConfig(
                    discoveryPortStr = discoveryPort,
                    transferPortStr = transferPort,
                    webPortStr = webPort,
                    multicastAddr = multicast
                )
                if (validationErr != null) {
                    configError = validationErr
                    return@GlassPill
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
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider(color = scheme.outlineVariant)

        Text("Add Manual Peer (Direct LAN / VPN)", style = ClearType.item, color = clear.ink)
        GlassTextField(
            value = manualEndpoint,
            onValueChange = {
                manualEndpoint = it
                manualError = null
            },
            placeholder = "192.168.1.42:53319 or nexsend:// link",
        )
        manualError?.let { err ->
            Text(err, style = ClearType.hint, color = Candy.Tomato)
        }
        GlassPill(
            label = "Add Manual Peer",
            accent = Candy.Sky,
            enabled = manualEndpoint.isNotBlank(),
            onClick = {
                val err = bridge.addManualPeerChecked(manualEndpoint, null, favorite = true)
                if (err == null) {
                    manualEndpoint = ""
                    manualError = null
                } else {
                    manualError = err
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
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
                        GlassPill(
                            label = "Copy Code",
                            accent = Candy.Sky,
                            leading = { Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            horizontalPadding = 12.dp,
                            maxLines = 2,
                            onClick = { bridge.copyTextToClipboard("Room Code", state.activeRoomCode) },
                            modifier = Modifier.weight(1f),
                        )
                        GlassPill(
                            label = "Leave Room",
                            horizontalPadding = 12.dp,
                            maxLines = 2,
                            onClick = {
                                bridge.dispatchCommand(
                                    JSONObject().put("command", "leave_room").toString(),
                                    "Left group room"
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Real Multi-Peer Room File Transfer
            if (state.stagedItems.isNotEmpty()) {
                GlassPill(
                    label = if (roomTargetPeers.isNotEmpty()) {
                        "Send Queued (${state.stagedItems.size}) to ${roomTargetPeers.size} Room Peer(s)"
                    } else {
                        "Waiting for Room Peers to Join..."
                    },
                    accent = Candy.Sky,
                    enabled = roomTargetPeers.isNotEmpty(),
                    leading = { Icon(NexSendIcons.Send, contentDescription = null, modifier = Modifier.size(17.dp)) },
                    maxLines = 2,
                    onClick = {
                        bridge.sendStagedToPeers(roomTargetPeers)
                        val summary = "${state.stagedItems.size} file(s) sent to room"
                        bridge.dropRoomItem(summary, state.stagedItems.sumOf { it.sizeBytes })
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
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
                GlassTextField(
                    value = dropTitle,
                    onValueChange = { dropTitle = it },
                    placeholder = "Note for room feed",
                    modifier = Modifier.weight(1f),
                )
                GlassPill(
                    label = "Send Note",
                    accent = Candy.Grape,
                    enabled = dropTitle.isNotBlank(),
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
                )
            }
            if (state.roomDroppedItems.isNotEmpty()) {
                Text("Room Activity (${state.roomDroppedItems.size})", style = ClearType.item, color = clear.ink)
                state.roomDroppedItems.forEach { dropped ->
                    WashPanel(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(dropped.title, style = ClearType.item.copy(fontSize = 14.5.sp), color = clear.ink)
                            Text(
                                "From ${dropped.senderName} • ${NexSendAndroidBridge.formatShortSize(dropped.sizeBytes)}",
                                style = ClearType.hint,
                                color = clear.muted
                            )
                        }
                    }
                }
            }
        } else {
            GlassPill(
                label = "Create New Group Room",
                accent = Candy.Grape,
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
                modifier = Modifier.fillMaxWidth(),
            )

            HorizontalDivider(color = clear.hair)

            GlassTextField(
                value = joinCode,
                onValueChange = { joinCode = it.uppercase().take(12) },
                placeholder = "Enter Room Code to Join",
            )
            GlassPill(
                label = "Join Room",
                accent = Candy.Sky,
                enabled = joinCode.isNotBlank(),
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
                modifier = Modifier.fillMaxWidth(),
            )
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
        GlassTextField(
            value = aliasDraft,
            onValueChange = { aliasDraft = it.take(40) },
            placeholder = "Device Display Name",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlassPill(
                label = "Save Name",
                accent = Candy.Sky,
                enabled = aliasDraft.trim().isNotEmpty() && aliasDraft.trim() != state.alias,
                horizontalPadding = 12.dp,
                maxLines = 2,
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
                modifier = Modifier.weight(1f),
            )
            GlassPill(
                label = "Randomize",
                horizontalPadding = 12.dp,
                maxLines = 2,
                onClick = {
                    bridge.dispatchCommand(
                        JSONObject().put("command", "generate_random_alias").toString(),
                        "Generated new device alias"
                    )
                },
            )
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
            GlassPill(
                label = "Receive Folder",
                leading = { Icon(NexSendIcons.Folder, contentDescription = null, modifier = Modifier.size(17.dp)) },
                horizontalPadding = 10.dp,
                maxLines = 2,
                onClick = onPickCustomDownloadFolder,
                modifier = Modifier.weight(1f),
            )
            GlassPill(
                label = "Fingerprint",
                leading = { Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                horizontalPadding = 10.dp,
                maxLines = 2,
                onClick = { bridge.copyTextToClipboard("Device Fingerprint", state.fingerprintHex) },
                modifier = Modifier.weight(1f),
            )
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
        GlassTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Type peer name, filename, or app...",
            leading = { Icon(LucideIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailing = if (query.isNotEmpty()) {
                {
                    app.nexsend.ui.glass.GlassCircle(onClick = { query = "" }, size = 34.dp) {
                        Icon(LucideIcons.Close, contentDescription = "Clear search", modifier = Modifier.size(15.dp))
                    }
                }
            } else null,
            focusRequester = focusRequester,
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
                    .weight(1f, fill = false),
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

    GlassDialog(
        onDismiss = { /* Require explicit Accept / Decline */ },
        width = 460.dp,
        dismissible = false,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GlassPill(
                    label = "Decline",
                    accent = Candy.Tomato,
                    horizontalPadding = 8.dp,
                    maxLines = 2,
                    onClick = { submitDecision("Decline") },
                    modifier = Modifier.weight(1f),
                )
                GlassPill(
                    label = "Always",
                    enabled = canAccept,
                    horizontalPadding = 8.dp,
                    maxLines = 2,
                    onClick = { submitDecision("AlwaysAcceptFromDevice") },
                    modifier = Modifier.weight(1f),
                )
                GlassPill(
                    label = "Accept",
                    enabled = canAccept,
                    accent = Candy.Sky,
                    horizontalPadding = 8.dp,
                    maxLines = 2,
                    onClick = { submitDecision("Accept") },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        val c = clear
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Incoming from ${prompt.senderName}",
                style = ClearType.heading.copy(fontSize = 20.sp),
                color = c.ink,
            )
            Text(
                text = "${selectedFileIds.size.coerceAtLeast(if (offerItems.isEmpty()) prompt.itemCount else 0)} of ${prompt.itemCount} item(s) • ${NexSendAndroidBridge.formatShortSize(selectedSizeBytes)}",
                style = ClearType.item.copy(fontWeight = FontWeight.SemiBold),
                color = Candy.Sky,
            )

            if (hasRiskyFile) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Candy.Tomato.copy(alpha = if (c.isDark) 0.24f else 0.14f))
                        .border(1.dp, Candy.Tomato.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = "Security Warning: Includes an executable or Android package (.apk / script). Only accept if you trust ${prompt.senderName}.",
                        style = ClearType.sub.copy(fontWeight = FontWeight.SemiBold),
                        color = Candy.Tomato,
                    )
                }
            }

            if (!prompt.textPreview.isNullOrBlank()) {
                WashPanel(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = prompt.textPreview,
                        style = ClearType.sub,
                        color = c.ink,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            if (offerItems.isNotEmpty()) {
                WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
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
                                GlassChip(
                                    label = if (showAllFiles) "Collapse file list" else "Show all ${offerItems.size} files",
                                    selected = showAllFiles,
                                    accent = Candy.Sky,
                                    horizontalPadding = 12.dp,
                                    onClick = { showAllFiles = !showAllFiles },
                                )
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
                        GlassPill(
                            label = "Save to...",
                            horizontalPadding = 10.dp,
                            maxLines = 1,
                            onClick = { customDestLauncher.launch(overrideTreeUri) },
                        )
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
    val c = clear
    GlassDialog(
        onDismiss = { /* Require explicit verification */ },
        dismissible = false,
    ) {
        Text("Verify Security Code", style = ClearType.heading.copy(fontSize = 20.sp), color = c.ink)
        Spacer(Modifier.height(8.dp))
        Text(
            "Confirm the 6-digit code and emojis below match ${prompt.peerName} before trusting this connection.",
            style = ClearType.body,
            color = c.muted,
        )
        Spacer(Modifier.height(12.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("One-time SAS Code", style = ClearType.label, color = c.muted)
                if (prompt.sasDigits.isNotBlank()) {
                    SegmentedCodeStrip(code = prompt.sasDigits)
                }
                if (prompt.sasEmojis.isNotEmpty()) {
                    Text(
                        prompt.sasEmojis.joinToString("  "),
                        style = ClearType.heading,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GlassPill(
                label = "Mismatch",
                accent = Candy.Tomato,
                horizontalPadding = 8.dp,
                maxLines = 2,
                onClick = { onDecision(false, false) },
                modifier = Modifier.weight(1f),
            )
            GlassPill(
                label = "Once",
                horizontalPadding = 8.dp,
                maxLines = 2,
                onClick = { onDecision(true, false) },
                modifier = Modifier.weight(1f),
            )
            GlassPill(
                label = "Trust",
                accent = Candy.Lime,
                horizontalPadding = 8.dp,
                maxLines = 2,
                onClick = { onDecision(true, true) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun BrowserVisitorApprovalDialog(
    approval: BrowserVisitorApprovalUiModel,
    onDecision: (allow: Boolean, trustSession: Boolean) -> Unit
) {
    val c = clear
    GlassDialog(
        onDismiss = { /* Require explicit decision */ },
        dismissible = false,
        width = 400.dp,
    ) {
        Text("Allow Browser Access?", style = ClearType.heading.copy(fontSize = 20.sp), color = c.ink)
        Spacer(Modifier.height(10.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = approval.visitorLabel,
                    style = ClearType.item.copy(fontWeight = FontWeight.Bold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Wants to open your Web Share portal on this Wi-Fi.",
                    style = ClearType.sub,
                    color = c.muted,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Choose Allow Once for a single visit, or Allow & Keep Active to remember this browser session until you stop Web Share.",
            style = ClearType.sub,
            color = c.muted,
        )
        Spacer(Modifier.height(16.dp))
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassPill(
                label = "Allow & Keep Active",
                accent = Candy.Sky,
                onClick = { onDecision(true, true) },
                modifier = Modifier.fillMaxWidth(),
            )
            GlassPill(
                label = "Allow Once",
                onClick = { onDecision(true, false) },
                modifier = Modifier.fillMaxWidth(),
            )
            GlassPill(
                label = "Decline Visit",
                accent = Candy.Tomato,
                onClick = { onDecision(false, false) },
                modifier = Modifier.fillMaxWidth(),
            )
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

    val c = clear
    val statusTint = when {
        isMyDevice -> Candy.Lime
        isTrusted -> Candy.Sky
        isBlocked -> Candy.Tomato
        else -> Candy.InkBlue
    }

    GlassDialog(
        onDismiss = onDismiss,
        width = 400.dp,
        dismissible = true,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = displayName,
                style = ClearType.heading.copy(fontSize = 20.sp),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = statusLabel,
                style = ClearType.label,
                color = statusTint,
                maxLines = 1,
                modifier = Modifier
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(statusTint.copy(alpha = if (c.isDark) 0.22f else 0.14f))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
        Spacer(Modifier.height(10.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Platform: $platform", style = ClearType.item.copy(fontSize = 14.sp), color = c.ink)
                Text(
                    text = "Device ID: ${deviceId.take(16)}${if (deviceId.length > 16) "…" else ""}",
                    style = ClearType.hint,
                    color = c.muted,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = when {
                isBlocked -> "This device is blocked from discovering or sending files to you."
                isMyDevice -> "Marked as one of your own personal devices for seamless transfers."
                isTrusted -> "Trusted peers appear as Paired and can auto-save when Quick Save is set to Trusted."
                else -> "Mark this device as Trusted, My Device, or Block it."
            },
            style = ClearType.sub,
            color = c.muted,
        )
        Spacer(Modifier.height(14.dp))
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isBlocked) {
                GlassPill(
                    label = "Unblock Device",
                    accent = Candy.Sky,
                    onClick = { onSetTrust("Unknown"); onDismiss() },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                GlassPill(
                    label = if (isTrusted || isMyDevice) "Remove Trust" else "Trust Device",
                    accent = Candy.Sky,
                    onClick = { onSetTrust(if (isTrusted || isMyDevice) "Unknown" else "Trusted"); onDismiss() },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isMyDevice) {
                    GlassPill(
                        label = "Mark as My Device",
                        accent = Candy.Lime,
                        onClick = { onSetTrust("MyDevice"); onDismiss() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                GlassPill(
                    label = "Block Device",
                    accent = Candy.Tomato,
                    onClick = { onSetTrust("Blocked"); onDismiss() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (onForget != null) {
                GlassPill(
                    label = "Forget Saved Device",
                    accent = Candy.Tomato,
                    onClick = { onForget(); onDismiss() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            GlassPill(label = "Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun BrowserUploadApprovalDialog(
    approval: BrowserUploadApprovalUiModel,
    onDecision: (Boolean) -> Unit
) {
    val c = clear
    var showAll by rememberSaveable(approval.requestId) { mutableStateOf(false) }

    GlassDialog(
        onDismiss = { /* Require explicit decision */ },
        dismissible = false,
    ) {
        Text("Browser Upload Request", style = ClearType.heading.copy(fontSize = 20.sp), color = c.ink)
        Spacer(Modifier.height(8.dp))
        Text("Client: ${approval.clientLabel}", style = ClearType.item, color = c.ink)
        Text(
            "${approval.fileNames.size} file(s) • ${NexSendAndroidBridge.formatShortSize(approval.totalBytes)}",
            style = ClearType.sub,
            color = c.muted,
        )
        if (approval.fileNames.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            val displayed = if (showAll || approval.fileNames.size <= 5) approval.fileNames else approval.fileNames.take(5)
            WashPanel(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(displayed.joinToString("\n") { "• $it" }, style = ClearType.sub, color = c.ink)
                    if (approval.fileNames.size > 5) {
                        GlassChip(
                            label = if (showAll) "Collapse list" else "Show all ${approval.fileNames.size} files",
                            selected = showAll,
                            onClick = { showAll = !showAll },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassPill(
                label = "Reject",
                accent = Candy.Tomato,
                onClick = { onDecision(false) },
                modifier = Modifier.weight(1f),
            )
            GlassPill(
                label = "Allow Upload",
                accent = Candy.Sky,
                onClick = { onDecision(true) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun IncomingTextDialog(
    alert: IncomingTextUiModel,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = clear
    GlassDialog(onDismiss = onDismiss, dismissible = true) {
        Text("Message from ${alert.senderName}", style = ClearType.heading.copy(fontSize = 20.sp), color = c.ink)
        Spacer(Modifier.height(10.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(alert.textContent, style = ClearType.body, color = c.ink)
                if (!alert.savedPath.isNullOrBlank()) {
                    Text(
                        "Saved copy: ${alert.savedPath}",
                        style = ClearType.hint,
                        color = c.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassPill(label = "Close", onClick = onDismiss, modifier = Modifier.weight(1f))
            GlassPill(
                label = "Copy Text",
                accent = Candy.Sky,
                onClick = { onCopy(); onDismiss() },
                modifier = Modifier.weight(1f),
            )
        }
    }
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
        GlassTextField(
            value = endpoint,
            onValueChange = {
                endpoint = it
                errorMessage = null
            },
            placeholder = "482-910 or 192.168.1.42:${state.transferPort}",
        )
        errorMessage?.let { msg ->
            Text(msg, style = ClearType.hint, color = Candy.Tomato)
        }
        GlassTextField(
            value = aliasInput,
            onValueChange = { aliasInput = it },
            placeholder = "Optional device nickname",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GlassPill(label = "Cancel", onClick = onDismiss, modifier = Modifier.weight(1f))
            GlassPill(
                label = "Connect",
                accent = Candy.Sky,
                enabled = endpoint.isNotBlank(),
                onClick = {
                    val err = bridge.addManualPeerChecked(endpoint, aliasInput, favorite = true)
                    if (err == null) onDismiss() else errorMessage = err
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun AppInfoDialog(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onEditDeviceProfile: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = clear
    GlassDialog(
        onDismiss = onDismiss,
        width = 420.dp,
        dismissible = true,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassPill(
                    label = "Device Settings",
                    horizontalPadding = 12.dp,
                    maxLines = 2,
                    onClick = {
                        onDismiss()
                        onEditDeviceProfile()
                    },
                    modifier = Modifier.weight(1f),
                )
                GlassPill(
                    label = "Close",
                    accent = Candy.Sky,
                    horizontalPadding = 12.dp,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            NexSendBrandMark(size = 44.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    text = "NexSend",
                    style = ClearType.heading.copy(fontSize = 21.sp),
                    color = c.ink,
                )
                Text(
                    text = "Version 0.1.0 • Encrypted LAN & Web Share",
                    style = ClearType.sub,
                    color = c.muted,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Security & Protocol", style = ClearType.item, color = c.ink)
                Text(
                    text = "End-to-end encrypted peer transfers using X25519 key agreement, ChaCha20-Poly1305 AEAD, Ed25519 identity verification, and SHA-256 integrity checks.",
                    style = ClearType.sub,
                    color = c.muted,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Local Node", style = ClearType.item, color = c.ink)
                Text("Device Alias: ${state.alias}", style = ClearType.sub, color = c.ink)
                Text(
                    text = "LAN IP: ${state.localIps.joinToString(", ").ifBlank { "Offline / Loopback" }}",
                    style = ClearType.hint.copy(fontFamily = FontFamily.Monospace),
                    color = c.muted,
                )
                Text(
                    text = "Ports: UDP ${state.discoveryPort} • TCP ${state.transferPort} • Web ${state.browserSharePort}",
                    style = ClearType.hint.copy(fontFamily = FontFamily.Monospace),
                    color = c.muted,
                )
                Text(
                    text = "Fingerprint: ${state.fingerprintHex.take(24)}…",
                    style = ClearType.hint.copy(fontFamily = FontFamily.Monospace),
                    color = c.muted,
                )
                Text(
                    text = "Receive Folder: ${state.downloadDir}",
                    style = ClearType.hint,
                    color = c.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                GlassChip(
                    label = "Copy Ed25519 Fingerprint",
                    selected = false,
                    leading = { Icon(NexSendIcons.Copy, contentDescription = null, modifier = Modifier.size(14.dp)) },
                    horizontalPadding = 12.dp,
                    onClick = { bridge.copyTextToClipboard("Device Fingerprint", state.fingerprintHex) },
                )
            }
        }
    }
}

@Composable
fun LocalSendPinDialog(
    prompt: LocalSendPinPromptUiModel,
    onRespond: (String?) -> Unit,
) {
    val c = clear
    var pinDraft by rememberSaveable(prompt.transferId, prompt.invalidAttempt) { mutableStateOf("") }
    var showPin by rememberSaveable(prompt.transferId) { mutableStateOf(false) }

    GlassDialog(
        onDismiss = { /* Explicit Submit or Cancel */ },
        width = 360.dp,
        dismissible = false,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassPill(
                    label = "Cancel",
                    accent = Candy.Tomato,
                    onClick = { onRespond(null) },
                    modifier = Modifier.weight(1f),
                )
                GlassPill(
                    label = "Submit PIN",
                    accent = Candy.Sky,
                    enabled = pinDraft.isNotBlank(),
                    onClick = {
                        val trimmed = pinDraft.trim()
                        if (trimmed.isNotEmpty()) onRespond(trimmed)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(LucideIcons.Lock, contentDescription = null, tint = Candy.Sky, modifier = Modifier.size(22.dp))
            Text(
                text = "LocalSend PIN Required",
                style = ClearType.heading.copy(fontSize = 19.sp),
                color = c.ink,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "${prompt.peerDisplayName} requires a PIN to accept this transfer.",
            style = ClearType.sub,
            color = c.muted,
        )
        if (prompt.invalidAttempt) {
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Candy.Tomato.copy(alpha = if (c.isDark) 0.24f else 0.14f))
                    .border(1.dp, Candy.Tomato.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                    .padding(10.dp)
            ) {
                Text(
                    text = "Incorrect PIN rejected by receiver. Check the receiving device and try again.",
                    style = ClearType.sub.copy(fontWeight = FontWeight.SemiBold),
                    color = Candy.Tomato,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        GlassTextField(
            value = pinDraft,
            onValueChange = { pinDraft = it.take(32) },
            placeholder = "Enter receiver PIN",
            visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = {
                IconButton(
                    onClick = { showPin = !showPin },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = if (showPin) LucideIcons.EyeOff else LucideIcons.Eye,
                        contentDescription = if (showPin) "Hide PIN" else "Show PIN",
                        tint = c.muted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
        )
    }
}

@Composable
fun PairDropSettingsDialog(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit,
) {
    val c = clear
    var pairDropUrlDraft by remember(state.pairDropServerUrl) { mutableStateOf(state.pairDropServerUrl) }
    var pairDropKeyDraft by rememberSaveable { mutableStateOf("") }
    var pairDropRoomDraft by rememberSaveable { mutableStateOf("") }
    val cleanUrlInput = pairDropUrlDraft.trim().ifBlank { "https://pairdrop.net" }

    GlassDialog(
        onDismiss = onDismiss,
        width = 410.dp,
        dismissible = true,
        scrollable = true,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassPill(
                    label = "Refresh Rooms",
                    horizontalPadding = 12.dp,
                    onClick = { bridge.scanCompatPeers() },
                    modifier = Modifier.weight(1f),
                )
                GlassPill(
                    label = "Done",
                    accent = Candy.Sky,
                    horizontalPadding = 12.dp,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Text("PairDrop Settings", style = ClearType.heading.copy(fontSize = 20.sp), color = c.ink)
        Text(
            text = "WebRTC signaling server, 6-digit device pairing & temporary public rooms",
            style = ClearType.sub,
            color = c.muted,
        )
        Spacer(Modifier.height(12.dp))

        // Live connection status panel
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val statusLabel = when {
                    !state.enablePairDropCompat -> "Disabled"
                    state.pairDropConnected -> "Connected • ${state.pairDropDisplayName ?: "Ready"}"
                    else -> "Connecting to ${state.pairDropServerUrl}..."
                }
                val statusColor = when {
                    !state.enablePairDropCompat -> c.muted
                    state.pairDropConnected -> Candy.Lime
                    else -> Candy.Sky
                }
                Text(statusLabel, style = ClearType.item, color = statusColor)
                Text(
                    text = "${state.pairDropPairedRoomCount} paired device room(s) • ${state.pairDropServerUrl}",
                    style = ClearType.hint,
                    color = c.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        state.pairDropLastError?.let { errTxt ->
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Candy.Tomato.copy(alpha = if (c.isDark) 0.24f else 0.14f))
                    .border(1.dp, Candy.Tomato.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                    .padding(10.dp)
            ) {
                Text(errTxt, style = ClearType.sub, color = Candy.Tomato)
            }
        }

        Spacer(Modifier.height(12.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Signaling Server URL", style = ClearType.label, color = c.muted)
                GlassTextField(
                    value = pairDropUrlDraft,
                    onValueChange = { pairDropUrlDraft = it.take(128) },
                    placeholder = "https://pairdrop.net",
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassPill(
                        label = "Connect",
                        accent = Candy.Sky,
                        onClick = { bridge.setPairDropCompat(true, cleanUrlInput) },
                        modifier = Modifier.weight(1f),
                    )
                    if (cleanUrlInput != "https://pairdrop.net") {
                        GlassPill(
                            label = "Default",
                            onClick = {
                                pairDropUrlDraft = "https://pairdrop.net"
                                bridge.setPairDropCompat(true, "https://pairdrop.net")
                            },
                            modifier = Modifier.weight(0.65f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Pair New Device (6-Digit Key)", style = ClearType.label, color = c.muted)
                if (state.pairDropActivePairKey != null) {
                    Text(
                        text = "Active Pair Key: ${state.pairDropActivePairKey}",
                        style = ClearType.item,
                        color = Candy.Lime,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassPill(
                            label = "Copy Key",
                            onClick = { bridge.copyTextToClipboard("PairDrop Key", state.pairDropActivePairKey) },
                            modifier = Modifier.weight(1f),
                        )
                        GlassPill(
                            label = "Cancel Key",
                            accent = Candy.Tomato,
                            onClick = { bridge.pairDropCancelPair() },
                            modifier = Modifier.weight(1f),
                        )
                    }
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
            }
        }

        Spacer(Modifier.height(12.dp))
        WashPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Public Room (5-Letter Code)", style = ClearType.label, color = c.muted)
                if (state.pairDropPublicRoomId != null) {
                    Text(
                        text = "Public Room Code: ${state.pairDropPublicRoomId}",
                        style = ClearType.item,
                        color = Candy.Sky,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassPill(
                            label = "Copy Code",
                            onClick = { bridge.copyTextToClipboard("PairDrop Public Room", state.pairDropPublicRoomId) },
                            modifier = Modifier.weight(1f),
                        )
                        GlassPill(
                            label = "Leave Room",
                            accent = Candy.Tomato,
                            onClick = { bridge.pairDropLeavePublicRoom() },
                            modifier = Modifier.weight(1f),
                        )
                    }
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
        }
    }
}
