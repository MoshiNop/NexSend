package app.nexsend.ui.sheets

import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.soft.FaceMood
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCodeBoxes
import app.nexsend.ui.soft.SoftFaceAvatar
import app.nexsend.ui.soft.SoftFloatingDialog
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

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
        acceptedRelPaths: List<String>?,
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
        val acceptedPaths = if (isSelective) {
            offerItems.filter { it.fileId in selectedFileIds }.map { it.relativePath }
        } else {
            null
        }
        onDecision(decision, overrideTreeUri, overrideLabel, acceptedIds, acceptedPaths)
    }

    SoftSheetContainer(
        onDismiss = { /* Explicit Accept or Decline required */ },
        dismissOnScrim = false,
        title = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("incoming_consent_dialog"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SoftFaceAvatar(
                backgroundColor = SoftPalette.Lavender,
                mood = FaceMood.Smile,
                size = 84.dp,
            )
            Text(
                text = "${prompt.senderName} wants to send",
                style = SoftType.tileTitle,
                color = s.ink,
                textAlign = TextAlign.Center,
            )
            SoftPill(
                text = "${selectedFileIds.size.coerceAtLeast(if (offerItems.isEmpty()) prompt.itemCount else 0)} of ${prompt.itemCount} item(s) • ${NexSendAndroidBridge.formatShortSize(selectedSizeBytes)}",
                tone = SoftPillTone.SoftOrange,
            )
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
                backgroundColor = s.canvas,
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

        if (offerItems.isNotEmpty()) {
            SoftCard(
                backgroundColor = s.canvas,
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
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = s.orange),
                            )
                            IncomingOfferThumbnail(base64Thumb = item.thumbnailBase64)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.relativePath,
                                    style = SoftType.itemTitle.copy(fontSize = 13.5.sp),
                                    color = s.ink,
                                    maxLines = 2,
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

        if (!effectiveSasDigits.isNullOrBlank() || effectiveSasEmojis.isNotEmpty()) {
            SoftCard(
                backgroundColor = SoftPalette.Butter,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Verify security code (SAS)",
                        style = SoftType.groupLabel,
                        color = SoftPalette.OnPastelSub,
                    )
                    if (!effectiveSasDigits.isNullOrBlank()) {
                        SoftCodeBoxes(code = effectiveSasDigits)
                    }
                    if (effectiveSasEmojis.isNotEmpty()) {
                        Text(
                            text = effectiveSasEmojis.joinToString("  "),
                            style = SoftType.tileTitle,
                            color = SoftPalette.OnPastelInk,
                        )
                    }
                }
            }
        }

        SoftCard(
            backgroundColor = s.canvas,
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$storageFreeGb GB available on device",
                        style = SoftType.meta,
                        color = if (storageFreeGb <= 1) s.orange else s.ink2,
                    )
                }
                SoftChip(
                    label = "Save to…",
                    selected = overrideTreeUri != null,
                    onClick = { customDestLauncher.launch(overrideTreeUri) },
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SoftButton(
                    label = "Decline",
                    onClick = { submitDecision("Decline") },
                    variant = SoftButtonVariant.Danger,
                    large = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("incoming_decline_btn"),
                )
                SoftButton(
                    label = "Accept",
                    onClick = { submitDecision("Accept") },
                    enabled = canAccept,
                    variant = SoftButtonVariant.Primary,
                    large = true,
                    modifier = Modifier
                        .weight(1.25f)
                        .testTag("incoming_accept_btn"),
                )
            }
            SoftButton(
                label = "Always Accept from ${prompt.senderName}",
                onClick = { submitDecision("AlwaysAcceptFromDevice") },
                enabled = canAccept,
                variant = SoftButtonVariant.Soft,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("incoming_always_accept_btn"),
            )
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
                .clip(RoundedCornerShape(10.dp)),
        )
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
        title = "Verify Security Code",
        subtitle = "Confirm the 6-digit code and emojis match ${prompt.peerName} before trusting this connection.",
    ) {
        SoftCard(
            backgroundColor = SoftPalette.Butter,
            shape = RoundedCornerShape(22.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("One-time SAS code", style = SoftType.groupLabel, color = SoftPalette.OnPastelSub)
                if (prompt.sasDigits.isNotBlank()) {
                    SoftCodeBoxes(code = prompt.sasDigits, modifier = Modifier.fillMaxWidth())
                }
                if (prompt.sasEmojis.isNotEmpty()) {
                    Text(
                        text = prompt.sasEmojis.joinToString("  "),
                        style = SoftType.tileTitle.copy(fontSize = 22.sp),
                        color = SoftPalette.OnPastelInk,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SoftButton(
                label = "Mismatch",
                onClick = { onDecision(false, false) },
                variant = SoftButtonVariant.Danger,
                modifier = Modifier.weight(1f),
            )
            SoftButton(
                label = "Once",
                onClick = { onDecision(true, false) },
                variant = SoftButtonVariant.Soft,
                modifier = Modifier.weight(1f),
            )
            SoftButton(
                label = "Trust",
                onClick = { onDecision(true, true) },
                variant = SoftButtonVariant.Primary,
                modifier = Modifier.weight(1f),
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
        title = "Allow Browser Access?",
        subtitle = "A nearby browser wants to open your Web Share portal on this Wi-Fi.",
    ) {
        SoftCard(
            backgroundColor = SoftPalette.Lavender,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = approval.visitorLabel,
                    style = SoftType.sectionTitle,
                    color = SoftPalette.OnPastelInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Allow & Keep Active remembers this browser session until you stop Web Share.",
                    style = SoftType.meta,
                    color = SoftPalette.OnPastelSub,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftButton(
                label = "Allow & Keep Active",
                onClick = { onDecision(true, true) },
                variant = SoftButtonVariant.Primary,
                modifier = Modifier.fillMaxWidth(),
            )
            SoftButton(
                label = "Allow Once",
                onClick = { onDecision(true, false) },
                variant = SoftButtonVariant.Soft,
                modifier = Modifier.fillMaxWidth(),
            )
            SoftButton(
                label = "Decline Visit",
                onClick = { onDecision(false, false) },
                variant = SoftButtonVariant.Danger,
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
    onDismiss: () -> Unit,
) {
    val s = soft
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
    val statusTone = when {
        isMyDevice || isTrusted -> SoftPillTone.Ok
        isBlocked -> SoftPillTone.Bad
        else -> SoftPillTone.Canvas
    }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = displayName,
        subtitle = "$platform • ${deviceId.take(16)}${if (deviceId.length > 16) "…" else ""}",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Trust Status", style = SoftType.itemTitle, color = s.ink)
            SoftPill(text = statusLabel, tone = statusTone)
        }

        Text(
            text = when {
                isBlocked -> "This device is blocked from discovering or sending files to you."
                isMyDevice -> "Marked as one of your own personal devices for seamless transfers and clipboard sync."
                isTrusted -> "Trusted peers appear as Paired and can auto-save when Quick Save is set to Trusted."
                else -> "Mark this device as Trusted, My Device, or Block it."
            },
            style = SoftType.meta,
            color = s.ink2,
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isBlocked) {
                SoftButton(
                    label = "Unblock Device",
                    onClick = { onSetTrust("Unknown"); onDismiss() },
                    variant = SoftButtonVariant.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                SoftButton(
                    label = if (isTrusted || isMyDevice) "Remove Trust" else "Trust Device",
                    onClick = { onSetTrust(if (isTrusted || isMyDevice) "Unknown" else "Trusted"); onDismiss() },
                    variant = SoftButtonVariant.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isMyDevice) {
                    SoftButton(
                        label = "Mark as My Device",
                        onClick = { onSetTrust("MyDevice"); onDismiss() },
                        variant = SoftButtonVariant.Soft,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                SoftButton(
                    label = "Block Device",
                    onClick = { onSetTrust("Blocked"); onDismiss() },
                    variant = SoftButtonVariant.Danger,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (onForget != null) {
                SoftButton(
                    label = "Forget Saved Device",
                    onClick = { onForget(); onDismiss() },
                    variant = SoftButtonVariant.Danger,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SoftButton(
                label = "Close",
                onClick = onDismiss,
                variant = SoftButtonVariant.Soft,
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
        title = "Browser Upload Request",
        subtitle = "${approval.clientLabel} • ${approval.fileNames.size} file(s) • ${NexSendAndroidBridge.formatShortSize(approval.totalBytes)}",
    ) {
        if (approval.fileNames.isNotEmpty()) {
            val displayed = if (showAll || approval.fileNames.size <= 5) approval.fileNames else approval.fileNames.take(5)
            SoftCard(
                backgroundColor = s.canvas,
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SoftButton(
                label = "Reject",
                onClick = { onDecision(false) },
                variant = SoftButtonVariant.Danger,
                modifier = Modifier.weight(1f),
            )
            SoftButton(
                label = "Allow Upload",
                onClick = { onDecision(true) },
                variant = SoftButtonVariant.Primary,
                modifier = Modifier.weight(1f),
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
            backgroundColor = SoftPalette.Peach,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = alert.textContent,
                    style = SoftType.body,
                    color = SoftPalette.OnPastelInk,
                )
                if (!alert.savedPath.isNullOrBlank()) {
                    Text(
                        text = "Saved copy: ${alert.savedPath}",
                        style = SoftType.meta,
                        color = SoftPalette.OnPastelSub,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SoftButton(
                label = "Close",
                onClick = onDismiss,
                variant = SoftButtonVariant.Soft,
                modifier = Modifier.weight(1f),
            )
            SoftButton(
                label = "Copy Text",
                onClick = { onCopy(); onDismiss() },
                variant = SoftButtonVariant.Primary,
                modifier = Modifier.weight(1f),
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
        title = "LocalSend PIN Required",
        subtitle = "${prompt.peerDisplayName} requires a PIN to accept this transfer.",
        icon = LucideIcons.Lock,
        iconTint = SoftPalette.Indigo,
        iconBackground = SoftPalette.Lavender,
        dismissible = false,
        onDismiss = { onRespond(null) },
        maxWidth = 380.dp,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SoftButton(
                    label = "Cancel",
                    onClick = { onRespond(null) },
                    variant = SoftButtonVariant.Soft,
                    modifier = Modifier.weight(1f),
                )
                SoftButton(
                    label = "Submit PIN",
                    onClick = { onRespond(pinDraft.trim()) },
                    enabled = canSubmit,
                    variant = SoftButtonVariant.Primary,
                    modifier = Modifier.weight(1f),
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
