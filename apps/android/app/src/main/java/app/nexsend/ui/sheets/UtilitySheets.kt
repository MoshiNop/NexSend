@file:OptIn(ExperimentalLayoutApi::class)

package app.nexsend.ui.sheets

import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.art.FileCover
import app.nexsend.ui.components.FilePicture
import app.nexsend.ui.components.trustLabel
import app.nexsend.ui.components.countOf
import app.nexsend.ui.soft.SoftLabel
import app.nexsend.ui.soft.softMonogram
import app.nexsend.ui.soft.SoftButtonRow
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.RealQrCodeView
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftAvatar
import app.nexsend.ui.soft.SoftFloatingDialog
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import org.json.JSONObject

@Composable
fun LanConfigSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit,
) {
    val s = soft
    var alias by remember(state.alias) { mutableStateOf(state.alias) }
    var discoveryPort by remember(state.discoveryPort) { mutableStateOf(state.discoveryPort.toString()) }
    var transferPort by remember(state.transferPort) { mutableStateOf(state.transferPort.toString()) }
    var webPort by remember(state.browserSharePort) { mutableStateOf(state.browserSharePort.toString()) }
    var multicast by remember(state.multicastAddress) { mutableStateOf(state.multicastAddress) }
    var configError by remember { mutableStateOf<String?>(null) }

    var manualEndpoint by remember { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Ports",
        subtitle = "Both devices must use the same discovery port.",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SoftLabel("Device name")
            SoftTextField(
                value = alias,
                onValueChange = { alias = it.take(40) },
                placeholder = "Device name",
                backgroundColor = s.canvas,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Discovery", style = SoftType.meta, color = s.ink2)
                SoftTextField(
                    value = discoveryPort,
                    onValueChange = {
                        discoveryPort = it.filter(Char::isDigit).take(5)
                        configError = null
                    },
                    placeholder = "53317",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    backgroundColor = s.canvas,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Transfer", style = SoftType.meta, color = s.ink2)
                SoftTextField(
                    value = transferPort,
                    onValueChange = {
                        transferPort = it.filter(Char::isDigit).take(5)
                        configError = null
                    },
                    placeholder = "53319",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    backgroundColor = s.canvas,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Web HTTP", style = SoftType.meta, color = s.ink2)
                SoftTextField(
                    value = webPort,
                    onValueChange = {
                        webPort = it.filter(Char::isDigit).take(5)
                        configError = null
                    },
                    placeholder = "53318",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    backgroundColor = s.canvas,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Multicast group", style = SoftType.meta, color = s.ink2)
            SoftTextField(
                value = multicast,
                onValueChange = {
                    multicast = it
                    configError = null
                },
                placeholder = "224.0.0.167",
                backgroundColor = s.canvas,
            )
        }

        configError?.let { err ->
            SoftCard(
                backgroundColor = s.badSoft,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(12.dp),
            ) {
                Text(text = err, style = SoftType.meta, color = s.bad)
            }
        }

        SoftButton(
            label = "Save",
            onClick = {
                val validationErr = NexSendAndroidBridge.validateLanConfig(
                    discoveryPortStr = discoveryPort,
                    transferPortStr = transferPort,
                    webPortStr = webPort,
                    multicastAddr = multicast,
                )
                if (validationErr != null) {
                    configError = validationErr
                    return@SoftButton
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
            variant = SoftButtonVariant.Primary,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lan_apply_btn"),
        )

        HorizontalDivider(color = s.line)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftLabel("Add a device by address")
            SoftTextField(
                value = manualEndpoint,
                onValueChange = {
                    manualEndpoint = it
                    manualError = null
                },
                placeholder = "Address or pairing link",
                backgroundColor = s.canvas,
            )
            manualError?.let { err ->
                Text(err, style = SoftType.meta, color = s.bad)
            }
            SoftButton(
                label = "Add device",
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
                variant = SoftButtonVariant.Soft,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun GroupRoomSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit,
) {
    val s = soft
    var roomCodeInput by rememberSaveable { mutableStateOf("") }
    var dropNote by rememberSaveable { mutableStateOf("") }

    val activeRoom = state.activeRoomCode.orEmpty()
    val inRoom = activeRoom.isNotBlank()
    val roomTargetPeers = remember(state.nearbyPeers, state.roomMembers, inRoom) {
        if (!inRoom) emptyList()
        else {
            val memberIds = state.roomMembers.mapTo(HashSet()) { it.deviceId }
            state.nearbyPeers.filter { it.deviceId in memberIds }.ifEmpty { state.nearbyPeers }
        }
    }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = if (inRoom) "Room $activeRoom" else "Group room",
        subtitle = if (inRoom) {
            "${countOf(roomTargetPeers.size, "other device")} here. Files and messages go to everyone."
        } else {
            "Create a fresh room or enter a 4+ character code to share with a group."
        },
    ) {
        if (inRoom) {
            SoftCard(
                backgroundColor = soft.mint,
                shape = RoundedCornerShape(22.dp),
                contentPadding = PaddingValues(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Active room code", style = SoftType.meta, color = soft.ink2)
                            Text(
                                text = activeRoom,
                                style = SoftType.mono.copy(fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
                                color = soft.ink,
                            )
                        }
                        SoftPill(text = "${roomTargetPeers.size} online", tone = SoftPillTone.Ink)
                    }
                    SoftButtonRow(
                        modifier = Modifier.fillMaxWidth(),
                        spacing = 8.dp,
                    ) {
                        SoftButton(
                            label = "Copy Code",
                            onClick = { bridge.copyTextToClipboard("Room Code", activeRoom) },
                            variant = SoftButtonVariant.OnPastelWhite,
                            leadingIcon = LucideIcons.Copy,
                        )
                        SoftButton(
                            label = "Leave",
                            onClick = {
                                bridge.dispatchCommand(
                                    JSONObject().put("command", "leave_room").toString(),
                                    "Left transfer room"
                                )
                            },
                            variant = SoftButtonVariant.OnPastelInk,
                        )
                    }
                }
            }

            if (state.stagedItems.isNotEmpty() && roomTargetPeers.isNotEmpty()) {
                SoftButton(
                    label = "Send ${countOf(state.stagedItems.size, "file")} to the room",
                    onClick = {
                        bridge.sendStagedToPeers(roomTargetPeers)
                        val summary = "${state.stagedItems.size} file(s)"
                        bridge.dropRoomItem(summary, state.stagedItems.sumOf { it.sizeBytes })
                    },
                    variant = SoftButtonVariant.Primary,
                    leadingIcon = LucideIcons.Send,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftLabel("Drop message to room")
                SoftTextField(
                    value = dropNote,
                    onValueChange = { dropNote = it },
                    placeholder = "Message everyone in this room…",
                    backgroundColor = s.canvas,
                )
                SoftButton(
                    label = "Send message",
                    onClick = {
                        val clean = dropNote.trim()
                        if (clean.isNotEmpty()) {
                            bridge.dropRoomItem(clean, clean.toByteArray().size.toLong())
                            roomTargetPeers.forEach { peer ->
                                bridge.sendTextToPeer(peer, clean)
                            }
                            dropNote = ""
                        }
                    },
                    enabled = dropNote.isNotBlank(),
                    variant = SoftButtonVariant.Soft,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (state.roomDroppedItems.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoftLabel("Room activity")
                    state.roomDroppedItems.forEach { dropped ->
                        SoftCard(
                            backgroundColor = s.card,
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(12.dp),
                        ) {
                            Text(dropped.title, style = SoftType.itemTitle, color = s.ink)
                            Text(
                                "From ${dropped.senderName} • ${NexSendAndroidBridge.formatShortSize(dropped.sizeBytes)}",
                                style = SoftType.meta,
                                color = s.ink2,
                            )
                        }
                    }
                }
            }
        } else {
            SoftButton(
                label = "Make a room",
                onClick = {
                    val code = (100000..999999).random().toString()
                    bridge.dispatchCommand(
                        JSONObject()
                            .put("command", "create_or_join_room")
                            .put("room_code", code)
                            .toString(),
                        "Created room $code"
                    )
                },
                variant = SoftButtonVariant.Primary,
                leadingIcon = LucideIcons.Users,
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftLabel("Or join existing room")
                SoftTextField(
                    value = roomCodeInput,
                    onValueChange = { roomCodeInput = it.uppercase().take(12) },
                    placeholder = "Room code",
                    backgroundColor = s.canvas,
                )
                SoftButton(
                    label = "Join",
                    onClick = {
                        val clean = roomCodeInput.trim()
                        if (clean.length >= 4) {
                            bridge.dispatchCommand(
                                JSONObject()
                                    .put("command", "create_or_join_room")
                                    .put("room_code", clean)
                                    .toString(),
                                "Joined room $clean"
                            )
                            roomCodeInput = ""
                        } else {
                            bridge.showToast("Room code must be at least 4 characters")
                        }
                    },
                    enabled = roomCodeInput.trim().length >= 4,
                    variant = SoftButtonVariant.Soft,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
fun ProfileSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onPickCustomDownloadFolder: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val s = soft
    var aliasDraft by remember(state.alias) { mutableStateOf(state.alias) }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "This device",
        subtitle = state.deviceModel,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SoftAvatar(
                backgroundColor = s.accent,
                iconTint = s.onAccent,
                monogram = softMonogram(state.alias.ifBlank { "My Device" }),
                size = 60.dp,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(state.alias, style = SoftType.sectionTitle, color = s.ink)
                Text(state.deviceModel, style = SoftType.meta, color = s.ink2)
            }
        }

        SoftTextField(
            value = aliasDraft,
            onValueChange = { aliasDraft = it.take(40) },
            placeholder = "Device name",
            backgroundColor = s.canvas,
            modifier = Modifier.testTag("profile_alias_input"),
        )

        SoftButtonRow(
            modifier = Modifier.fillMaxWidth(),
            spacing = 8.dp,
        ) {
            SoftButton(
                label = "Save name",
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
                variant = SoftButtonVariant.Primary,
                modifier = Modifier
                    .testTag("profile_save_btn"),
            )
            SoftButton(
                label = "Suggest a name",
                onClick = {
                    bridge.dispatchCommand(
                        JSONObject().put("command", "generate_random_alias").toString(),
                        "New device name"
                    )
                },
                variant = SoftButtonVariant.Soft,
            )
        }

        SoftCard(
            backgroundColor = s.card,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Device ID: ${state.deviceId}", style = SoftType.mono, color = s.ink)
                Text("Ed25519: ${state.fingerprintHex}", style = SoftType.mono, color = s.ink)
                Text(
                    "IP address: ${state.localIps.joinToString(", ").ifBlank { "Offline" }}",
                    style = SoftType.mono,
                    color = s.ink2,
                )
                Text(
                    "Saved to: ${state.downloadDir}",
                    style = SoftType.meta,
                    color = s.ink2,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        SoftButtonRow(
            modifier = Modifier.fillMaxWidth(),
            spacing = 8.dp,
        ) {
            SoftButton(
                label = "Save folder",
                onClick = onPickCustomDownloadFolder,
                variant = SoftButtonVariant.Soft,
                leadingIcon = LucideIcons.Folder,
            )
            SoftButton(
                label = "Copy fingerprint",
                onClick = { bridge.copyTextToClipboard("Device Fingerprint", state.fingerprintHex) },
                variant = SoftButtonVariant.Soft,
                leadingIcon = LucideIcons.Copy,
            )
        }
    }
}

@Composable
fun GlobalSearchSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onStagedFromSearch: () -> Unit,
    onSelectPeer: (PeerUiModel) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val s = soft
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

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Search",
        subtitle = "Devices, files, apps and past transfers",
    ) {
        SoftTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Name of a device, file or app",
            leadingIcon = LucideIcons.Search,
            backgroundColor = s.canvas,
            modifier = Modifier
                .focusRequester(focusRequester)
                .testTag("global_search_input"),
        )

        if (allEmpty) {
            SoftEmptyState(
                title = if (q.isEmpty()) "Nothing here yet" else "No matches for \"$query\"",
                subtitle = "Devices, files, apps and past transfers show up here.",
                sceneHeight = 116.dp,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(peers, key = { "peer-${it.deviceId}" }) { peer ->
                    SoftSearchResultRow(
                        title = peer.displayName,
                        subtitle = "Nearby · ${peer.platform} · ${trustLabel(peer.trustLevel)}",
                        actionLabel = if (state.stagedItems.isNotEmpty()) "Send" else "Select",
                        picture = { DevicePicture(peer.platform, peer.displayName, size = 42.dp, form = peer.formFactor) },
                        onClick = {
                            onSelectPeer(peer)
                            onDismiss()
                        },
                    )
                }
                items(savedPeers, key = { "saved-${it.deviceId}" }) { saved ->
                    SoftSearchResultRow(
                        title = saved.displayName,
                        subtitle = "Away · ${saved.platform}",
                        actionLabel = "Copy ID",
                        picture = { DevicePicture(saved.platform, saved.displayName, size = 42.dp, away = true) },
                        onClick = {
                            bridge.copyTextToClipboard("Device ID", saved.deviceId)
                            onDismiss()
                        },
                    )
                }
                items(recents, key = { "rec-${it.id}" }) { rec ->
                    SoftSearchResultRow(
                        title = rec.name,
                        subtitle = "Recent ${rec.category} • ${NexSendAndroidBridge.formatShortSize(rec.sizeBytes)}",
                        actionLabel = "Send",
                        picture = { FilePicture(rec.name, saved = rec.contentUriString.ifBlank { rec.localPath }, category = rec.category, size = 42.dp) },
                        onClick = {
                            bridge.stageRecentItem(rec)
                            onStagedFromSearch()
                            onDismiss()
                        },
                    )
                }
                items(received, key = { "rx-${it.id}" }) { item ->
                    SoftSearchResultRow(
                        title = item.name,
                        subtitle = "Received • ${NexSendAndroidBridge.formatShortSize(item.sizeBytes)}",
                        actionLabel = "Open",
                        picture = { FilePicture(item.name, saved = item.contentUriString.ifBlank { item.localPath }, category = item.category, size = 42.dp) },
                        onClick = {
                            bridge.openFilePath(
                                item.contentUriString.ifBlank { item.localPath },
                                displayNameHint = item.name,
                            )
                            onDismiss()
                        },
                    )
                }
                items(apps, key = { "app-${it.packageName}" }) { app ->
                    SoftSearchResultRow(
                        title = app.appName,
                        subtitle = "App • ${NexSendAndroidBridge.formatShortSize(app.sizeBytes)}",
                        actionLabel = "Send",
                        picture = { InstalledAppIconBadge(packageName = app.packageName) },
                        onClick = {
                            bridge.stageInstalledApp(app) {
                                onStagedFromSearch()
                                onDismiss()
                            }
                        },
                    )
                }
                items(vault, key = { "vault-${it.id}" }) { v ->
                    SoftSearchResultRow(
                        title = v.name,
                        subtitle = "Safe Vault • ${NexSendAndroidBridge.formatShortSize(v.sizeBytes)}",
                        actionLabel = "Export",
                        picture = { FileCover(v.name, size = 42.dp) },
                        onClick = {
                            bridge.unlockFromSafeVault(v, null)
                            onDismiss()
                        },
                    )
                }
                items(history, key = { "hist-${it.transferId}" }) { h ->
                    SoftSearchResultRow(
                        title = h.fileName,
                        subtitle = "${h.direction} • ${h.peerName} • ${h.status}",
                        actionLabel = if (h.savedPaths.isNotEmpty()) "Open" else "Copy",
                        picture = { FilePicture(h.fileName, saved = h.savedPaths.firstOrNull { it.isNotBlank() }, category = h.kind, size = 42.dp) },
                        onClick = {
                            if (h.savedPaths.isNotEmpty()) {
                                bridge.openFilePath(
                                    h.savedPaths.first(),
                                    displayNameHint = h.fileName,
                                    transferIdHint = h.transferId,
                                )
                            } else {
                                bridge.copyTextToClipboard("Transfer Record", h.fileName)
                            }
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SoftSearchResultRow(
    title: String,
    subtitle: String,
    actionLabel: String,
    picture: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    val s = soft
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(s.card, RoundedCornerShape(16.dp))
            .softPressable(onClick = onClick)
            .semantics { contentDescription = "$title, $actionLabel" }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        picture()
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = SoftType.itemTitle,
                color = s.ink,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = SoftType.meta,
                color = s.ink2,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = actionLabel,
            style = SoftType.button,
            color = s.accentText,
        )
    }
}

@Composable
fun AddManualPeerSheet(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit,
) {
    val s = soft
    var endpoint by remember { mutableStateOf("") }
    var aliasInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Add a device",
        subtitle = "Type the code the other device shows, or its IP address.",
    ) {
        SoftTextField(
            value = endpoint,
            onValueChange = {
                endpoint = it
                errorMessage = null
            },
            placeholder = "Code or IP address",
            backgroundColor = s.canvas,
            modifier = Modifier.testTag("manual_peer_endpoint_input"),
        )
        errorMessage?.let { msg ->
            Text(msg, style = SoftType.meta, color = s.bad)
        }
        SoftTextField(
            value = aliasInput,
            onValueChange = { aliasInput = it },
            placeholder = "A name for it, if you like",
            backgroundColor = s.canvas,
        )
        SoftButtonRow(
            modifier = Modifier.fillMaxWidth(),
            spacing = 8.dp,
        ) {
            SoftButton(
                label = "Cancel",
                onClick = onDismiss,
                variant = SoftButtonVariant.Soft,
            )
            SoftButton(
                label = "Connect",
                onClick = {
                    val err = bridge.addManualPeerChecked(endpoint, aliasInput, favorite = true)
                    if (err == null) onDismiss() else errorMessage = err
                },
                enabled = endpoint.isNotBlank(),
                variant = SoftButtonVariant.Primary,
                modifier = Modifier
                    .testTag("manual_peer_connect_btn"),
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
    val s = soft

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "About NexSend",
        subtitle = "Version 0.1.1",
    ) {
        SoftCard(
            backgroundColor = soft.lavender,
            shape = RoundedCornerShape(20.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Security & Protocol", style = SoftType.itemTitle, color = soft.ink)
                Text(
                    text = "End-to-end encrypted peer transfers using X25519 key agreement, ChaCha20-Poly1305 AEAD, Ed25519 identity verification, and SHA-256 integrity checks.",
                    style = SoftType.meta,
                    color = soft.ink2,
                )
            }
        }

        SoftCard(
            backgroundColor = s.card,
            shape = RoundedCornerShape(20.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Local Node", style = SoftType.itemTitle, color = s.ink)
                Text("Device Alias: ${state.alias}", style = SoftType.meta, color = s.ink)
                Text(
                    "LAN IP: ${state.localIps.joinToString(", ").ifBlank { "Offline / Loopback" }}",
                    style = SoftType.mono,
                    color = s.ink2,
                )
                Text(
                    "Ports: UDP ${state.discoveryPort} • TCP ${state.transferPort} • Web ${state.browserSharePort}",
                    style = SoftType.mono,
                    color = s.ink2,
                )
                Text(
                    "Fingerprint: ${state.fingerprintHex.take(24)}…",
                    style = SoftType.mono,
                    color = s.ink2,
                )
                Text(
                    "Saved to: ${state.downloadDir}",
                    style = SoftType.meta,
                    color = s.ink2,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                SoftChip(
                    label = "Copy fingerprint",
                    selected = false,
                    leadingIcon = LucideIcons.Copy,
                    onClick = { bridge.copyTextToClipboard("Device Fingerprint", state.fingerprintHex) },
                )
            }
        }

        SoftButtonRow(
            modifier = Modifier.fillMaxWidth(),
            spacing = 8.dp,
        ) {
            SoftButton(
                label = "This device",
                onClick = {
                    onDismiss()
                    onEditDeviceProfile()
                },
                variant = SoftButtonVariant.Soft,
            )
            SoftButton(
                label = "Close",
                onClick = onDismiss,
                variant = SoftButtonVariant.Primary,
            )
        }
    }
}

/** Shows the QR code that lets an Android phone appear here through Quick Share. */
@Composable
fun QuickShareCodeDialog(
    qrUrl: String?,
    onNewCode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = soft
    SoftFloatingDialog(
        title = "Quick Share",
        subtitle = "Scan this code with the phone you want to send to",
        icon = LucideIcons.Smartphone,
        iconTint = soft.mintInk,
        iconBackground = soft.mint,
        dismissible = true,
        onDismiss = onDismiss,
        maxWidth = 420.dp,
        footer = {
            SoftButtonRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 8.dp,
            ) {
                SoftButton(
                    label = "New code",
                    onClick = onNewCode,
                    variant = SoftButtonVariant.Soft,
                )
                SoftButton(
                    label = "Done",
                    onClick = onDismiss,
                    variant = SoftButtonVariant.Primary,
                )
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (qrUrl != null) {
                RealQrCodeView(
                    payload = qrUrl,
                    modifier = Modifier.size(220.dp),
                    description = "Quick Share QR code",
                )
            } else {
                Text("The code has expired.", style = SoftType.itemTitle, color = s.ink)
            }
            Text(
                text = "The phone then appears among your devices. The code works for 10 minutes. " +
                    "To receive from a phone, set your visibility to Everyone.",
                style = SoftType.meta,
                color = s.ink2,
            )
        }
    }
}

@Composable
fun PairDropSettingsDialog(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    onDismiss: () -> Unit,
) {
    val s = soft
    val defaultServerUrl = "https://pairdrop.net"
    var serverUrlDraft by remember(state.pairDropServerUrl) { mutableStateOf(state.pairDropServerUrl) }
    var joinKeyDraft by remember { mutableStateOf("") }
    var joinRoomDraft by remember { mutableStateOf("") }

    LaunchedEffect(state.pairDropServerUrl) {
        serverUrlDraft = state.pairDropServerUrl
    }

    SoftFloatingDialog(
        title = "PairDrop Settings",
        subtitle = "Signaling server, 6-digit pair keys & temporary public rooms",
        icon = LucideIcons.Globe,
        iconTint = soft.skyInk,
        iconBackground = soft.sky,
        dismissible = true,
        onDismiss = onDismiss,
        maxWidth = 420.dp,
        headerExtra = {
            SoftPill(
                text = if (state.pairDropConnected) "Connected" else "Offline",
                tone = if (state.pairDropConnected) SoftPillTone.Ok else SoftPillTone.Ghost,
            )
        },
        footer = {
            SoftButtonRow(
                modifier = Modifier.fillMaxWidth(),
                spacing = 8.dp,
            ) {
                SoftButton(
                    label = "Refresh Rooms",
                    onClick = { bridge.scanCompatPeers() },
                    enabled = state.pairDropConnected,
                    variant = SoftButtonVariant.Soft,
                )
                SoftButton(
                    label = "Done",
                    onClick = onDismiss,
                    variant = SoftButtonVariant.Primary,
                )
            }
        },
    ) {
        SoftCard(
            backgroundColor = s.card,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = state.pairDropDisplayName?.takeIf { it.isNotBlank() }
                        ?: if (state.pairDropConnected) "PairDrop session active" else "Connecting to PairDrop signaling…",
                    style = SoftType.itemTitle,
                    color = s.ink,
                )
                Text(
                    text = buildString {
                        append("Paired rooms: ${state.pairDropPairedRoomCount}")
                        state.pairDropPublicRoomId?.takeIf { it.isNotBlank() }?.let {
                            append(" · Public room: $it")
                        }
                    },
                    style = SoftType.meta,
                    color = s.ink2,
                )
            }
        }

        state.pairDropLastError?.takeIf { it.isNotBlank() }?.let { errTxt ->
            SoftCard(
                backgroundColor = s.badSoft,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(12.dp),
            ) {
                Text(
                    text = errTxt,
                    style = SoftType.meta,
                    color = s.bad,
                )
            }
        }

        SoftCard(
            backgroundColor = s.card,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftLabel("Signaling Server")
                SoftTextField(
                    value = serverUrlDraft,
                    onValueChange = { serverUrlDraft = it.take(128) },
                    placeholder = defaultServerUrl,
                    backgroundColor = s.canvas,
                    modifier = Modifier.fillMaxWidth(),
                )
                SoftButtonRow(
                    modifier = Modifier.fillMaxWidth(),
                    spacing = 8.dp,
                ) {
                    SoftButton(
                        label = "Connect",
                        onClick = {
                            val clean = serverUrlDraft.trim()
                            if (clean.isNotEmpty()) {
                                bridge.setPairDropCompat(true, clean)
                            }
                        },
                        enabled = serverUrlDraft.trim().isNotEmpty(),
                        variant = SoftButtonVariant.Ink,
                    )
                    SoftButton(
                        label = "Default",
                        onClick = {
                            serverUrlDraft = defaultServerUrl
                            bridge.setPairDropCompat(true, defaultServerUrl)
                        },
                        variant = SoftButtonVariant.Soft,
                    )
                }
            }
        }

        SoftCard(
            backgroundColor = s.card,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftLabel("6-Digit Pair Key")
                Text(
                    text = "PairDrop only finds devices that share your internet address. If one is missing, " +
                        "pair it once: press the link icon on its PairDrop page and enter this key there.",
                    style = SoftType.meta,
                    color = s.ink2,
                )
                val activePairKey = state.pairDropActivePairKey
                if (!activePairKey.isNullOrBlank()) {
                    // The code keeps its full width; its actions drop to the next line when the
                    // two do not fit side by side.
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = activePairKey,
                            style = SoftType.codeDigit,
                            color = s.ok,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        Row(
                            modifier = Modifier.align(Alignment.CenterVertically),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SoftPill(
                                text = "Copy",
                                tone = SoftPillTone.Ghost,
                                onClick = { bridge.copyTextToClipboard("PairDrop Key", activePairKey) },
                            )
                            SoftPill(
                                text = "Cancel",
                                tone = SoftPillTone.Bad,
                                onClick = { bridge.pairDropCancelPair() },
                            )
                        }
                    }
                } else {
                    SoftButton(
                        label = "Generate 6-Digit Key (${state.pairDropPairedRoomCount} paired)",
                        onClick = { bridge.pairDropInitiatePair() },
                        enabled = state.pairDropConnected,
                        variant = SoftButtonVariant.Soft,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                SoftTextField(
                    value = joinKeyDraft,
                    onValueChange = { joinKeyDraft = it.filter(Char::isDigit).take(6) },
                    placeholder = "Enter 6-digit partner key",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    backgroundColor = s.canvas,
                    trailing = if (joinKeyDraft.length == 6 && state.pairDropConnected) {
                        {
                            SoftPill(
                                text = "Join",
                                tone = SoftPillTone.SoftOrange,
                                onClick = {
                                    val key = joinKeyDraft
                                    joinKeyDraft = ""
                                    bridge.pairDropJoinPairKey(key)
                                },
                            )
                        }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        SoftCard(
            backgroundColor = s.card,
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftLabel("Temporary Public Room")
                val activeRoomId = state.pairDropPublicRoomId
                if (!activeRoomId.isNullOrBlank()) {
                    // The code keeps its full width; its actions drop to the next line when the
                    // two do not fit side by side.
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = activeRoomId,
                            style = SoftType.codeDigit,
                            color = s.accentText,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        Row(
                            modifier = Modifier.align(Alignment.CenterVertically),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SoftPill(
                                text = "Copy",
                                tone = SoftPillTone.Ghost,
                                onClick = { bridge.copyTextToClipboard("PairDrop Room", activeRoomId) },
                            )
                            SoftPill(
                                text = "Leave",
                                tone = SoftPillTone.Bad,
                                onClick = { bridge.pairDropLeavePublicRoom() },
                            )
                        }
                    }
                } else {
                    SoftButton(
                        label = "Create 5-Char Public Room",
                        onClick = { bridge.pairDropJoinPublicRoom(null) },
                        enabled = state.pairDropConnected,
                        variant = SoftButtonVariant.Soft,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SoftTextField(
                        value = joinRoomDraft,
                        onValueChange = {
                            joinRoomDraft = it.lowercase().filter { ch -> ch in 'a'..'z' }.take(5)
                        },
                        placeholder = "Join 5-letter public room",
                        backgroundColor = s.canvas,
                        trailing = if (joinRoomDraft.length == 5 && state.pairDropConnected) {
                            {
                                SoftPill(
                                    text = "Join",
                                    tone = SoftPillTone.SoftOrange,
                                    onClick = {
                                        val room = joinRoomDraft
                                        joinRoomDraft = ""
                                        bridge.pairDropJoinPublicRoom(room)
                                    },
                                )
                            }
                        } else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
