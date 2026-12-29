package app.nexsend.ui.sheets

import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.BrowserUploadApprovalUiModel
import app.nexsend.bridge.BrowserVisitorApprovalUiModel
import app.nexsend.bridge.IncomingOfferItemUiModel
import app.nexsend.bridge.IncomingTextUiModel
import app.nexsend.bridge.IncomingTransferPromptUiModel
import app.nexsend.bridge.LocalSendPinPromptUiModel
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.SasPairingPromptUiModel
import app.nexsend.bridge.TrustedDeviceUiModel
import app.nexsend.ui.art.ArrivalScene
import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.art.landing
import app.nexsend.ui.components.FilePicture
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.SoftOptionList
import app.nexsend.ui.components.TrustOptions
import app.nexsend.ui.components.countOf
import app.nexsend.ui.components.trustValue
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftCheckMark
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCodeBoxes
import app.nexsend.ui.soft.SoftFloatingDialog
import app.nexsend.ui.soft.SoftLabel
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.theme.LocalSoftWindowLayout
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

@Composable
fun IncomingTransferConsentDialog(
    prompt: IncomingTransferPromptUiModel,
    defaultDownloadDir: String,
    storageFreeGb: Int,
    senderPlatform: String? = null,
    inlineSasPrompt: SasPairingPromptUiModel? = null,
    onDecision: (
        decision: String,
        overrideTreeUri: Uri?,
        overrideSaveDirLabel: String?,
        acceptedFileIds: List<String>?,
    ) -> Unit,
) {
    val s = soft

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
                    isExecutableWarning = NexSendAndroidBridge.isExecutableOrRiskyFileName(name),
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
        onDecision(decision, overrideTreeUri, overrideLabel, acceptedIds)
    }

    val compact = LocalSoftWindowLayout.current.isCompactHeight
    SoftSheetContainer(
        onDismiss = { /* Explicit Accept or Decline required */ },
        dismissOnScrim = false,
        title = null,
        banner = {
            // The device that is asking, with the sun of the landscape behind it.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (compact) 124.dp else 172.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                ArrivalScene(Modifier.fillMaxSize())
                DevicePicture(
                    platform = senderPlatform,
                    name = prompt.senderName,
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .landing(3),
                    size = if (compact) 84.dp else 106.dp,
                )
            }
        },
        footer = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftButtonRow(
                    modifier = Modifier.fillMaxWidth(),
                    spacing = 8.dp,
                ) {
                    SoftButton(
                        label = "Decline",
                        onClick = { submitDecision("Decline") },
                        variant = SoftButtonVariant.Danger,
                        large = true,
                        modifier = Modifier
                            .testTag("incoming_decline_btn"),
                    )
                    SoftButton(
                        label = "Accept",
                        onClick = { submitDecision("Accept") },
                        enabled = canAccept,
                        variant = SoftButtonVariant.Primary,
                        large = true,
                        modifier = Modifier
                            .testTag("incoming_accept_btn"),
                    )
                }
                SoftButton(
                    label = "Always accept from ${prompt.senderName}",
                    onClick = { submitDecision("AlwaysAcceptFromDevice") },
                    enabled = canAccept,
                    variant = SoftButtonVariant.Soft,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("incoming_always_accept_btn"),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("incoming_consent_dialog"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${prompt.senderName} wants to send",
                style = SoftType.tileTitle,
                color = s.ink,
                textAlign = TextAlign.Center,
            )
            SoftPill(
                text = "${selectedFileIds.size.coerceAtLeast(if (offerItems.isEmpty()) prompt.itemCount else 0)} of ${countOf(prompt.itemCount, "file")} • ${NexSendAndroidBridge.formatShortSize(selectedSizeBytes)}",
                tone = SoftPillTone.SoftOrange,
            )
            // The first files themselves, fanned out as if laid on the table.
            if (offerItems.isNotEmpty()) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val fan = offerItems.take(4)
                    val side = minOf(maxWidth / (fan.size.coerceAtLeast(3) + 0.3f), 84.dp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        fan.forEachIndexed { i, item ->
                            FilePicture(
                                name = item.relativePath,
                                preview = rememberOfferPreview(item.thumbnailBase64),
                                size = side,
                                modifier = Modifier
                                    .graphicsLayer {
                                        translationY = FanLift[i] * density
                                        alpha = if (item.fileId in selectedFileIds) 1f else 0.35f
                                    }
                                    .landing(4 + i, FanTilt[i]),
                            )
                        }
                    }
                }
            }
        }

        if (hasRiskyFile) {
            SoftCard(
                backgroundColor = s.badSoft,
                shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(12.dp),
            ) {
                Text(
                    text = "Security Warning: Includes an executable or Android package (.apk / script). Only accept if you trust ${prompt.senderName}.",
                    style = SoftType.meta,
                    color = s.bad,
                )
            }
        }

        if (!prompt.textPreview.isNullOrBlank()) {
            SoftCard(
                backgroundColor = s.card,
                shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(12.dp),
            ) {
                Text(
                    text = prompt.textPreview,
                    style = SoftType.body,
                    color = s.ink,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Above the files: the answer is always in reach, and the code must be seen before it.
        if (!effectiveSasDigits.isNullOrBlank() || effectiveSasEmojis.isNotEmpty()) {
            SoftCard(
                backgroundColor = soft.butter,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoftLabel("Security code")
                    if (!effectiveSasDigits.isNullOrBlank()) {
                        SoftCodeBoxes(code = effectiveSasDigits)
                    }
                    if (effectiveSasEmojis.isNotEmpty()) {
                        Text(
                            text = effectiveSasEmojis.joinToString("  "),
                            style = SoftType.tileTitle,
                            color = soft.ink,
                        )
                    }
                }
            }
        }

        if (offerItems.isNotEmpty()) {
            SoftCard(
                backgroundColor = s.card,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    visibleItems.forEach { item ->
                        val isChecked = item.fileId in selectedFileIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .toggleable(
                                    value = isChecked,
                                    role = Role.Checkbox,
                                    onValueChange = { checked ->
                                        selectedFileIds = if (checked) {
                                            selectedFileIds + item.fileId
                                        } else {
                                            selectedFileIds - item.fileId
                                        }
                                    },
                                )
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SoftCheckMark(checked = isChecked)
                            if (offerItems.size > 4 || item.thumbnailBase64 != null) {
                                FilePicture(
                                    name = item.relativePath,
                                    preview = rememberOfferPreview(item.thumbnailBase64),
                                    size = 38.dp,
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.relativePath,
                                    style = SoftType.itemTitle.copy(fontSize = 13.5.sp),
                                    color = s.ink,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.sizeBytes > 0L) {
                                    Text(
                                        text = NexSendAndroidBridge.formatShortSize(item.sizeBytes),
                                        style = SoftType.meta,
                                        color = s.ink2,
                                    )
                                }
                            }
                        }
                    }
                    if (offerItems.size > 4) {
                        SoftChip(
                            label = if (showAllFiles) "Collapse file list" else "Show all ${offerItems.size} files",
                            selected = showAllFiles,
                            onClick = { showAllFiles = !showAllFiles },
                        )
                    }
                }
            }
        }

        SoftCard(
            backgroundColor = s.card,
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Save to: ${overrideLabel ?: defaultDownloadDir}",
                        style = SoftType.itemTitle.copy(fontSize = 13.sp),
                        color = s.ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$storageFreeGb GB available on device",
                        style = SoftType.meta,
                        color = if (storageFreeGb <= 1) s.accentText else s.ink2,
                    )
                }
                SoftChip(
                    label = "Save to…",
                    selected = overrideTreeUri != null,
                    onClick = { customDestLauncher.launch(overrideTreeUri) },
                )
            }
        }
    }
}

private val FanTilt = floatArrayOf(-7f, 4f, -3f, 6f)
private val FanLift = floatArrayOf(3f, -3f, 3f, 0f)

/** The small preview that a sender puts in its request, when there is one. */
@Composable
private fun rememberOfferPreview(base64Thumb: String?): ImageBitmap? = remember(base64Thumb) {
    if (base64Thumb.isNullOrBlank()) {
        null
    } else {
        runCatching {
            val clean = base64Thumb.substringAfter("base64,", base64Thumb).trim()
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }
}

@Composable
fun SasPairingVerificationDialog(
    prompt: SasPairingPromptUiModel,
    onDecision: (confirmed: Boolean, trustDevice: Boolean) -> Unit,
) {
    SoftSheetContainer(
        onDismiss = { /* Explicit verification required */ },
        dismissOnScrim = false,
        title = "Do the codes match?",
        subtitle = "Check that ${prompt.peerName} shows the same code and pictures.",
    ) {
        SoftCard(
            backgroundColor = soft.butter,
            shape = RoundedCornerShape(22.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SoftLabel("Security code")
                if (prompt.sasDigits.isNotBlank()) {
                    SoftCodeBoxes(code = prompt.sasDigits, modifier = Modifier.fillMaxWidth())
                }
                if (prompt.sasEmojis.isNotEmpty()) {
                    Text(
                        text = prompt.sasEmojis.joinToString("  "),
                        style = SoftType.tileTitle.copy(fontSize = 22.sp),
                        color = soft.ink,
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftButton(
                label = "Yes, and trust this device",
                onClick = { onDecision(true, true) },
                variant = SoftButtonVariant.Primary,
                large = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sas_trust"),
            )
            SoftButton(
                label = "Yes, only this time",
                onClick = { onDecision(true, false) },
                variant = SoftButtonVariant.Soft,
                large = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sas_once"),
            )
            SoftButton(
                label = "No, they are different",
                onClick = { onDecision(false, false) },
                variant = SoftButtonVariant.Danger,
                large = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sas_different"),
            )
        }
    }
}

@Composable
fun BrowserVisitorApprovalDialog(
    approval: BrowserVisitorApprovalUiModel,
    onDecision: (allow: Boolean, trustSession: Boolean) -> Unit,
) {
    SoftSheetContainer(
        onDismiss = { /* Explicit decision required */ },
        dismissOnScrim = false,
        title = "Let this browser in?",
        subtitle = "Someone opened your web link on this network.",
    ) {
        SoftCard(
            backgroundColor = soft.lavender,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = approval.visitorLabel,
                    style = SoftType.sectionTitle,
                    color = soft.ink,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Always means until you turn the web link off.",
                    style = SoftType.meta,
                    color = soft.ink2,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftButton(
                label = "Allow always",
                onClick = { onDecision(true, true) },
                variant = SoftButtonVariant.Primary,
                modifier = Modifier.fillMaxWidth(),
            )
            SoftButton(
                label = "Allow once",
                onClick = { onDecision(true, false) },
                variant = SoftButtonVariant.Soft,
                modifier = Modifier.fillMaxWidth(),
            )
            SoftButton(
                label = "Decline",
                onClick = { onDecision(false, false) },
                variant = SoftButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Which remembered devices to forget. `devices` holds neither the user's own nor blocked ones. */
@Composable
fun ClearDevicesSheet(
    devices: List<TrustedDeviceUiModel>,
    onClear: (includePaired: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val unpaired = devices.count { trustValue(it.trustLevel) == "Unknown" && !it.isFavorite }
    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Clear devices?",
        subtitle = "Your own and blocked devices stay.",
    ) {
        Text(
            text = "NexSend remembers the last 100 devices it met, not counting your own. " +
                "A device that is nearby is listed again when it is seen.",
            style = SoftType.body,
            color = soft.ink2,
        )
        if (unpaired > 0) {
            SoftButton(
                label = "Clear ${countOf(unpaired, "unpaired device")}",
                onClick = { onClear(false) },
                variant = SoftButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (unpaired < devices.size) {
            SoftButton(
                label = "Clear paired and favorites too",
                onClick = { onClear(true) },
                variant = SoftButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SoftButton(
            label = "Cancel",
            onClick = onDismiss,
            variant = SoftButtonVariant.Soft,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** How far a device is trusted: one choice out of four, and a way to forget the device. */
@Composable
fun PeerTrustDialog(
    deviceId: String,
    displayName: String,
    platform: String,
    trustLevel: String,
    onSetTrust: (String) -> Unit,
    address: String? = null,
    onForget: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val s = soft
    SoftSheetContainer(
        onDismiss = onDismiss,
        title = displayName,
        subtitle = listOfNotNull(platform.takeIf { it.isNotBlank() }, address).joinToString(" · "),
    ) {
        SoftOptionList(
            options = TrustOptions,
            selected = trustValue(trustLevel),
            onPick = { choice ->
                onSetTrust(choice)
                onDismiss()
            },
        )
        Text(
            text = "Device ID ${deviceId.take(16)}",
            style = SoftType.meta,
            color = s.ink2,
        )
        if (onForget != null) {
            SoftButton(
                label = "Forget this device",
                onClick = { onForget(); onDismiss() },
                variant = SoftButtonVariant.Danger,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun BrowserUploadApprovalDialog(
    approval: BrowserUploadApprovalUiModel,
    onDecision: (Boolean) -> Unit,
) {
    val s = soft
    var showAll by rememberSaveable(approval.requestId) { mutableStateOf(false) }

    SoftSheetContainer(
        onDismiss = { /* Explicit decision required */ },
        dismissOnScrim = false,
        title = "A browser wants to send you files",
        subtitle = "${approval.clientLabel} • ${countOf(approval.fileNames.size, "file")} • ${NexSendAndroidBridge.formatShortSize(approval.totalBytes)}",
    ) {
        if (approval.fileNames.isNotEmpty()) {
            val displayed = if (showAll || approval.fileNames.size <= 5) approval.fileNames else approval.fileNames.take(5)
            SoftCard(
                backgroundColor = s.card,
                shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = displayed.joinToString("\n") { "• $it" },
                        style = SoftType.meta,
                        color = s.ink,
                    )
                    if (approval.fileNames.size > 5) {
                        SoftChip(
                            label = if (showAll) "Collapse list" else "Show all ${approval.fileNames.size} files",
                            selected = showAll,
                            onClick = { showAll = !showAll },
                        )
                    }
                }
            }
        }

        SoftButtonRow(
            modifier = Modifier.fillMaxWidth(),
            spacing = 8.dp,
        ) {
            SoftButton(
                label = "Decline",
                onClick = { onDecision(false) },
                variant = SoftButtonVariant.Danger,
            )
            SoftButton(
                label = "Accept",
                onClick = { onDecision(true) },
                variant = SoftButtonVariant.Primary,
            )
        }
    }
}

@Composable
fun IncomingTextDialog(
    alert: IncomingTextUiModel,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Message from ${alert.senderName}",
    ) {
        SoftCard(
            backgroundColor = soft.peach,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = alert.textContent,
                    style = SoftType.body,
                    color = soft.ink,
                )
                if (!alert.savedPath.isNullOrBlank()) {
                    Text(
                        text = "Saved copy: ${alert.savedPath}",
                        style = SoftType.meta,
                        color = soft.ink2,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        SoftButtonRow(
            modifier = Modifier.fillMaxWidth(),
            spacing = 8.dp,
        ) {
            SoftButton(
                label = "Close",
                onClick = onDismiss,
                variant = SoftButtonVariant.Soft,
            )
            SoftButton(
                label = "Copy text",
                onClick = { onCopy(); onDismiss() },
                variant = SoftButtonVariant.Primary,
            )
        }
    }
}

@Composable
fun LocalSendPinDialog(
    prompt: LocalSendPinPromptUiModel,
    onRespond: (String?) -> Unit,
) {
    val s = soft
    var pinDraft by remember(prompt.transferId, prompt.invalidAttempt) { mutableStateOf("") }
    var pinVisible by remember { mutableStateOf(false) }
    val canSubmit = pinDraft.trim().isNotEmpty()

    SoftFloatingDialog(
        title = "LocalSend asks for a PIN",
        subtitle = "${prompt.peerDisplayName} requires a PIN to accept this transfer.",
        icon = LucideIcons.Lock,
        iconTint = soft.lavenderInk,
        iconBackground = soft.lavender,
        dismissible = false,
        onDismiss = { onRespond(null) },
        maxWidth = 380.dp,
        footer = {
            SoftButtonRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 8.dp,
            ) {
                SoftButton(
                    label = "Cancel",
                    onClick = { onRespond(null) },
                    variant = SoftButtonVariant.Soft,
                )
                SoftButton(
                    label = "Send PIN",
                    onClick = { onRespond(pinDraft.trim()) },
                    enabled = canSubmit,
                    variant = SoftButtonVariant.Primary,
                )
            }
        },
    ) {
        if (prompt.invalidAttempt) {
            SoftCard(
                backgroundColor = s.badSoft,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = LucideIcons.TriangleAlert,
                        contentDescription = null,
                        tint = s.bad,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Incorrect PIN. Check the PIN shown on ${prompt.peerDisplayName} and try again.",
                        style = SoftType.meta,
                        color = s.bad,
                    )
                }
            }
        }

        SoftTextField(
            value = pinDraft,
            onValueChange = { pinDraft = it.take(32) },
            placeholder = "Enter receiver's PIN",
            visualTransformation = if (pinVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { if (canSubmit) onRespond(pinDraft.trim()) },
            ),
            trailing = {
                IconButton(onClick = { pinVisible = !pinVisible }) {
                    Icon(
                        imageVector = if (pinVisible) LucideIcons.EyeOff else LucideIcons.Eye,
                        contentDescription = if (pinVisible) "Hide PIN" else "Show PIN",
                        tint = s.ink2,
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
            backgroundColor = s.card,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("localsend_pin_prompt_input"),
        )

        Spacer(Modifier.height(2.dp))
        Text(
            text = "Entered PINs are used only for this transfer and never saved to Settings.",
            style = SoftType.meta,
            color = s.ink2,
        )
    }
}
