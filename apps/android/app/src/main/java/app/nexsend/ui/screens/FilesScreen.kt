package app.nexsend.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.FileCategory
import app.nexsend.bridge.FileMultiSelectState
import app.nexsend.bridge.FileSortOption
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.ReceivedIndex
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.bridge.RecentFiles
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.service.StorageAccess
import app.nexsend.ui.art.PaperObject
import app.nexsend.ui.art.rememberSceneryListState
import app.nexsend.ui.components.FilePicture
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.countOf
import app.nexsend.ui.soft.SoftAnimatedItem
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftScreenTitle
import app.nexsend.ui.soft.SoftSectionHeader
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.SoftSettingRow
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.SoftStorageBarItem
import app.nexsend.ui.soft.SoftStorageBars
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.soft.SoftTextWithPill
import app.nexsend.ui.theme.LocalSoftWindowLayout
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import java.io.File
import kotlinx.coroutines.launch

private val FILE_FILTER_CATEGORIES = listOf(FileCategory.ALL) + FileCategory.entries.map { it.label }

/** How many received files are listed before "Show all". */
private const val RECEIVED_PREVIEW = 5

private val SYSTEM_TRASH_ITEM = Regex("^content://media/[^/]+/(images|video|audio)/")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    contentPadding: PaddingValues,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onOpenSafeVault: () -> Unit,
    onOpenTrash: () -> Unit,
    onStageRecentFile: (RecentFileUiModel) -> Unit,
    onBatchStaged: () -> Unit,
    onOpenReceivedFile: (RecentFileUiModel) -> Unit,
    onMoveReceivedToVault: (RecentFileUiModel) -> Unit,
    onMoveReceivedToTrash: (RecentFileUiModel) -> Unit,
    onRequestMediaStoreTrash: (IntentSender, List<RecentFileUiModel>) -> Unit = { _, fallback ->
        bridge.moveReceivedFilesToTrashBatch(fallback)
    },
) {
    val context = LocalContext.current
    val s = soft
    val haptic = LocalHapticFeedback.current

    var selectedCategoryFilter by rememberSaveable { mutableStateOf(FileCategory.ALL) }
    var selectedSortName by rememberSaveable { mutableStateOf(FileSortOption.DATE_DESC.name) }
    val selectedSort = remember(selectedSortName) {
        FileSortOption.entries.firstOrNull { it.name == selectedSortName } ?: FileSortOption.DATE_DESC
    }

    var showStorage by rememberSaveable { mutableStateOf(false) }
    var confirmClearReceived by remember { mutableStateOf(false) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var selectionModeExplicit by rememberSaveable { mutableStateOf(false) }
    var multiSelect by remember { mutableStateOf(FileMultiSelectState()) }
    val isSelectionMode = selectionModeExplicit || multiSelect.isActive

    BackHandler(enabled = isSelectionMode) {
        selectionModeExplicit = false
        multiSelect = multiSelect.clear()
    }

    val activity = remember(context) { context.findActivity() }
    var hasFileAccess by remember { mutableStateOf(StorageAccess.isGranted(context)) }
    val openAccessSettings = {
        if (!StorageAccess.openSettings(context)) {
            bridge.showToast("Open the phone's settings and allow NexSend to use files")
        }
    }
    // Before Android 11 the system still has a dialog for this. Once it no longer appears, only
    // the settings can change the answer.
    val storagePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasFileAccess = granted
        if (granted) {
            bridge.refreshFiles()
        } else if (activity == null || !ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            )
        ) {
            openAccessSettings()
        }
    }
    // On opening the page and on coming back to it, from the settings or from another app.
    LifecycleResumeEffect(bridge) {
        hasFileAccess = StorageAccess.isGranted(context)
        bridge.refreshFiles()
        onPauseOrDispose { }
    }

    val filteredReceived = remember(state.receivedFiles, searchQuery, selectedCategoryFilter, selectedSort) {
        NexSendAndroidBridge.sortFileEntries(
            RecentFiles.matching(state.receivedFiles, selectedCategoryFilter, searchQuery),
            selectedSort,
        )
    }
    // A long received list would push the files of the phone far down, so it opens on request.
    var showAllReceived by rememberSaveable { mutableStateOf(false) }
    val shownReceived = remember(filteredReceived, showAllReceived) {
        if (showAllReceived) filteredReceived else filteredReceived.take(RECEIVED_PREVIEW)
    }

    val filteredRecent = remember(state.recentFiles, searchQuery, selectedCategoryFilter, selectedSort) {
        RecentFiles.toShow(state.recentFiles, selectedCategoryFilter, searchQuery, selectedSort)
    }

    val allVisibleById = remember(shownReceived, filteredRecent) {
        buildMap {
            shownReceived.forEach { put(it.id, it) }
            filteredRecent.forEach { putIfAbsent(it.id, it) }
        }
    }
    val receivedIds = remember(state.receivedFiles) {
        state.receivedFiles.mapTo(HashSet()) { it.id }
    }

    // Compute real category storage breakdown for the 4 hatched NexSend Soft bars
    val storageBars = remember(state.receivedFiles, state.recentFiles, state.storagePrimaryFraction, state.storageSecondaryFraction, s) {
        val allEntries = (state.receivedFiles + state.recentFiles).distinctBy { it.id }
        var photoBytes = 0L
        var videoBytes = 0L
        var docBytes = 0L
        var otherBytes = 0L
        allEntries.forEach { entry ->
            when (FileCategory.of(entry).label) {
                "Photos" -> photoBytes += entry.sizeBytes.coerceAtLeast(0L)
                "Videos" -> videoBytes += entry.sizeBytes.coerceAtLeast(0L)
                "Documents" -> docBytes += entry.sizeBytes.coerceAtLeast(0L)
                else -> otherBytes += entry.sizeBytes.coerceAtLeast(0L)
            }
        }
        val total = (photoBytes + videoBytes + docBytes + otherBytes)
        val (pPct, vPct, dPct, oPct) = if (total > 0L) {
            val p = ((photoBytes * 100L) / total).toInt()
            val v = ((videoBytes * 100L) / total).toInt()
            val d = ((docBytes * 100L) / total).toInt()
            val o = (100 - p - v - d).coerceAtLeast(0)
            listOf(p, v, d, o)
        } else {
            val usedPct = (state.storagePrimaryFraction * 100f).toInt().coerceIn(0, 100)
            val freePct = (100 - usedPct).coerceAtLeast(0)
            listOf(usedPct, 0, 0, freePct)
        }
        listOf(
            SoftStorageBarItem("Photos", pPct, s.pinkInk, s.ink),
            SoftStorageBarItem("Videos", vPct, s.skyInk, s.ink),
            SoftStorageBarItem("Docs", dPct, s.mintInk, s.ink),
            SoftStorageBarItem("Other", oPct, s.lavenderInk, s.ink),
        )
    }

    LaunchedEffect(allVisibleById.keys) {
        val retained = multiSelect.retainVisible(allVisibleById.keys)
        if (retained.selectedIds != multiSelect.selectedIds) {
            multiSelect = retained
        }
    }

    fun triggerDeleteEntries(entries: List<RecentFileUiModel>) {
        if (entries.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // The system's trash takes photos, videos and music only, and refuses a mixed batch.
            val (mediaEntries, localEntries) = entries.partition { SYSTEM_TRASH_ITEM.containsMatchIn(it.contentUriString) }
            if (localEntries.isNotEmpty()) {
                bridge.moveReceivedFilesToTrashBatch(localEntries)
            }
            if (mediaEntries.isNotEmpty()) {
                val uris = mediaEntries.map { Uri.parse(it.contentUriString) }
                val sender = runCatching {
                    MediaStore.createTrashRequest(context.contentResolver, uris, true).intentSender
                }.getOrNull()
                if (sender != null) {
                    onRequestMediaStoreTrash(sender, mediaEntries)
                } else {
                    bridge.moveReceivedFilesToTrashBatch(mediaEntries)
                }
            }
        } else {
            bridge.moveReceivedFilesToTrashBatch(entries)
        }
    }

    // How the files are sorted and the way to choose several: in the first heading over them.
    val listControls: @Composable () -> Unit = {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                SoftPill(
                    text = selectedSort.label,
                    tone = SoftPillTone.Ghost,
                    onClick = { sortMenuOpen = true },
                    modifier = Modifier
                        .testTag("files_sort")
                        .semantics { contentDescription = "Sorted by ${selectedSort.label}. Change" },
                )
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    FileSortOption.entries.forEach { opt ->
                        DropdownMenuItem(
                            text = { Text(opt.label, style = SoftType.body, color = s.ink) },
                            trailingIcon = if (opt == selectedSort) {
                                { Icon(LucideIcons.Check, contentDescription = "Chosen", tint = s.accentText, modifier = Modifier.size(17.dp)) }
                            } else null,
                            onClick = {
                                selectedSortName = opt.name
                                sortMenuOpen = false
                            },
                        )
                    }
                }
            }
            SoftPill(
                text = if (isSelectionMode) "Done" else "Select",
                tone = if (isSelectionMode) SoftPillTone.SoftOrange else SoftPillTone.Ghost,
                onClick = {
                    if (isSelectionMode) multiSelect = multiSelect.clear()
                    selectionModeExplicit = !isSelectionMode
                },
            )
        }
    }
    val listState = rememberSceneryListState()
    val scope = rememberCoroutineScope()

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "title") {
            SoftRiseIn(index = 0) {
                SoftScreenTitle(title = "Files")
            }
        }

        // Search
        item(key = "search") {
            SoftTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = "Search your files",
                leadingIcon = LucideIcons.Search,
                trailing = if (searchQuery.isNotBlank()) {
                    {
                        SoftCircleButton(
                            icon = LucideIcons.Close,
                            contentDescription = "Clear search",
                            onClick = { onSearchChange("") },
                            size = 32.dp,
                            backgroundColor = s.canvas,
                            iconSize = 15.dp,
                        )
                    }
                } else null,
                modifier = Modifier.testTag("files_search_input"),
            )
        }

        // One line of filters that scrolls sideways, to the very edge of the screen.
        item(key = "categoryChips") {
            val margin = LocalSoftWindowLayout.current.horizontalMargin
            Row(
                modifier = Modifier
                    .bleed(margin)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = margin),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FILE_FILTER_CATEGORIES.forEach { cat ->
                    SoftChip(
                        label = cat,
                        selected = selectedCategoryFilter == cat,
                        onClick = { selectedCategoryFilter = cat },
                    )
                }
            }
        }

        // What can be done with the chosen files
        if (isSelectionMode) {
            item(key = "batchActionBar") {
                val selectedEntries = remember(multiSelect.selectedIds, allVisibleById) {
                    multiSelect.selectedIds.mapNotNull { allVisibleById[it] }
                }
                val selectedReceived = remember(selectedEntries, receivedIds) {
                    selectedEntries.filter { it.id in receivedIds }
                }
                SoftCard(contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${selectedEntries.size} selected",
                            style = SoftType.sectionTitle,
                            color = s.ink,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SoftPill(
                                text = if (multiSelect.count == allVisibleById.size) "Select none" else "Select all",
                                tone = SoftPillTone.Canvas,
                                onClick = {
                                    multiSelect = if (multiSelect.count == allVisibleById.size) {
                                        multiSelect.clear()
                                    } else {
                                        multiSelect.selectAll(allVisibleById.keys)
                                    }
                                },
                            )
                            SoftCircleButton(
                                icon = LucideIcons.Close,
                                contentDescription = "Stop selecting",
                                onClick = {
                                    selectionModeExplicit = false
                                    multiSelect = multiSelect.clear()
                                },
                                size = 34.dp,
                                backgroundColor = s.canvas,
                                iconSize = 15.dp,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SoftButton(
                            label = "Send",
                            leadingIcon = LucideIcons.Send,
                            variant = SoftButtonVariant.Primary,
                            enabled = selectedEntries.isNotEmpty(),
                            onClick = {
                                bridge.stageRecentItemsBatch(selectedEntries)
                                selectionModeExplicit = false
                                multiSelect = multiSelect.clear()
                                onBatchStaged()
                            },
                        )
                        SoftButton(
                            label = "Share",
                            leadingIcon = LucideIcons.Share2,
                            variant = SoftButtonVariant.Ink,
                            enabled = selectedEntries.isNotEmpty(),
                            onClick = { bridge.shareFilesExternally(selectedEntries) },
                        )
                        SoftButton(
                            label = "To vault",
                            leadingIcon = LucideIcons.Lock,
                            variant = SoftButtonVariant.Soft,
                            enabled = selectedEntries.isNotEmpty(),
                            onClick = {
                                if (!state.vaultUnlocked) {
                                    onOpenSafeVault()
                                    bridge.showToast("Unlock the Safe Vault first")
                                } else {
                                    if (selectedReceived.isNotEmpty()) {
                                        bridge.moveReceivedFilesToVaultBatch(selectedReceived)
                                    }
                                    val nonReceivedUris = selectedEntries
                                        .filter { it.id !in receivedIds && it.contentUriString.isNotBlank() }
                                        .map { Uri.parse(it.contentUriString) }
                                    if (nonReceivedUris.isNotEmpty()) {
                                        bridge.lockContentUrisIntoSafeVault(nonReceivedUris)
                                    }
                                    selectionModeExplicit = false
                                    multiSelect = multiSelect.clear()
                                }
                            },
                        )
                        SoftButton(
                            label = "Delete",
                            leadingIcon = LucideIcons.Trash2,
                            variant = SoftButtonVariant.Danger,
                            enabled = selectedEntries.isNotEmpty(),
                            onClick = {
                                triggerDeleteEntries(selectedEntries)
                                selectionModeExplicit = false
                                multiSelect = multiSelect.clear()
                            },
                        )
                    }
                }
            }
        }

        // Without access to files the system shows the app next to nothing.
        if (!hasFileAccess && searchQuery.isBlank()) {
            item(key = "fileAccessPrompt") {
                val allow: @Composable () -> Unit = {
                    SoftButton(
                        label = "Allow",
                        variant = SoftButtonVariant.Ink,
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                openAccessSettings()
                            } else {
                                storagePermLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                            }
                        },
                        modifier = Modifier.testTag("files_allow_access"),
                    )
                }
                val title = "Show the recent files on this phone"
                val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    "Turn on file access for NexSend in the phone's settings. " +
                        "Without it you can still send files with the + button."
                } else {
                    "Allow NexSend to read them. Without it you can still send files with the + button."
                }
                if (state.receivedFiles.isEmpty()) {
                    // The page has nothing else to show, so the picture of an empty page stands here.
                    SoftEmptyState(picture = PaperObject.Files, title = title, subtitle = reason, action = allow)
                } else {
                    SoftCard(contentPadding = PaddingValues(16.dp)) {
                        Text(title, style = SoftType.itemTitle, color = s.ink)
                        Spacer(Modifier.height(4.dp))
                        Text(text = reason, style = SoftType.meta.copy(fontSize = 13.sp), color = s.ink2)
                        Spacer(Modifier.height(12.dp))
                        allow()
                    }
                }
            }
        }

        // The files that were received
        if (filteredReceived.isNotEmpty()) {
            item(key = "receivedHeader") {
                SoftSectionHeader(title = "Received · ${filteredReceived.size}", trailing = listControls)
            }
            itemsIndexed(shownReceived, key = { _, r -> "recv-${r.id}" }) { _, rec ->
                SoftAnimatedItem {
                    val isAppPkg = ApkBundleInstaller.isApkOrBundleName(rec.name)
                    val isSelected = rec.id in multiSelect.selectedIds
                    SoftFileEntryRow(
                        entry = rec,
                        isSelectionMode = isSelectionMode,
                        isSelected = isSelected,
                        openLabel = if (isAppPkg) "Install" else "Open",
                        onTapRow = {
                            if (isSelectionMode) multiSelect = multiSelect.toggle(rec.id)
                            else onOpenReceivedFile(rec)
                        },
                        onLongPressRow = {
                            if (state.enableSoundAndHaptics) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            selectionModeExplicit = true
                            multiSelect = multiSelect.toggle(rec.id)
                        },
                        onSelectFromMenu = {
                            selectionModeExplicit = true
                            multiSelect = multiSelect.toggle(rec.id)
                        },
                        onSendAction = { onStageRecentFile(rec) },
                        onShareAction = { bridge.shareFilesExternally(listOf(rec)) },
                        onVaultAction = { onMoveReceivedToVault(rec) },
                        onDeleteAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                                rec.contentUriString.startsWith("content://media/")
                            ) {
                                triggerDeleteEntries(listOf(rec))
                            } else {
                                onMoveReceivedToTrash(rec)
                            }
                        },
                    )
                }
            }
        }

        if (filteredReceived.isNotEmpty()) {
            item(key = "receivedMore") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (filteredReceived.size > RECEIVED_PREVIEW) {
                        SoftPill(
                            text = if (showAllReceived) "Show fewer" else "Show all ${filteredReceived.size}",
                            tone = SoftPillTone.Ghost,
                            onClick = { showAllReceived = !showAllReceived },
                            modifier = Modifier.testTag("files_received_more"),
                        )
                    }
                    SoftPill(
                        text = "Clear received",
                        tone = SoftPillTone.Bad,
                        onClick = { confirmClearReceived = true },
                        modifier = Modifier.testTag("files_clear_received"),
                    )
                }
            }
        }

        // The recent files of the phone
        if (filteredRecent.isNotEmpty()) {
            item(key = "recentHeader") {
                SoftSectionHeader(
                    title = "On this phone · ${filteredRecent.size}",
                    trailing = listControls.takeIf { filteredReceived.isEmpty() },
                )
            }
            itemsIndexed(filteredRecent, key = { _, r -> "rec-${r.id}" }) { _, rec ->
                SoftAnimatedItem {
                    val isSelected = rec.id in multiSelect.selectedIds
                    SoftFileEntryRow(
                        entry = rec,
                        isSelectionMode = isSelectionMode,
                        isSelected = isSelected,
                        openLabel = if (ApkBundleInstaller.isApkOrBundleName(rec.name)) "Install" else "Open",
                        onTapRow = {
                            if (isSelectionMode) {
                                multiSelect = multiSelect.toggle(rec.id)
                            } else {
                                bridge.openFilePath(
                                    rec.contentUriString.ifBlank { rec.localPath },
                                    displayNameHint = rec.name,
                                )
                            }
                        },
                        onLongPressRow = {
                            if (state.enableSoundAndHaptics) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            selectionModeExplicit = true
                            multiSelect = multiSelect.toggle(rec.id)
                        },
                        onSelectFromMenu = {
                            selectionModeExplicit = true
                            multiSelect = multiSelect.toggle(rec.id)
                        },
                        onSendAction = { onStageRecentFile(rec) },
                        onShareAction = { bridge.shareFilesExternally(listOf(rec)) },
                        onVaultAction = if (rec.contentUriString.isNotBlank()) {
                            {
                                if (!state.vaultUnlocked) {
                                    onOpenSafeVault()
                                    bridge.showToast("Unlock the Safe Vault first")
                                } else {
                                    bridge.lockContentUrisIntoSafeVault(listOf(Uri.parse(rec.contentUriString)))
                                }
                            }
                        } else null,
                        onDeleteAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            rec.contentUriString.startsWith("content://media/")
                        ) {
                            { triggerDeleteEntries(listOf(rec)) }
                        } else null,
                    )
                }
            }
        }

        val narrowed = searchQuery.isNotBlank() || selectedCategoryFilter != FileCategory.ALL
        if (filteredReceived.isEmpty() && filteredRecent.isEmpty() && (hasFileAccess || narrowed)) {
            item(key = "emptyFiles") {
                SoftEmptyState(
                    picture = if (narrowed) PaperObject.Search else PaperObject.Files,
                    title = if (narrowed) "Nothing matches" else "No files yet",
                    subtitle = "Files you receive show up here. To send something, tap the + button.",
                )
            }
        }

        // The vault, the trash and the storage follow the files, one line each.
        item(key = "placesHeader") { SoftSectionHeader(title = "Places") }
        item(key = "places") {
            SoftSettingGroup {
                SoftSettingRow(
                    icon = LucideIcons.Lock,
                    iconBg = soft.lavender,
                    iconTint = soft.lavenderInk,
                    title = "Safe Vault",
                    subtitle = countOf(state.vaultItems.size, "file") + if (state.vaultUnlocked) " · Unlocked" else " · Locked",
                    onClick = onOpenSafeVault,
                    modifier = Modifier.testTag("files_vault_tile"),
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Trash2,
                    iconBg = soft.muted,
                    iconTint = soft.ink2,
                    title = "Trash",
                    subtitle = if (state.trashItems.isEmpty()) "Empty" else countOf(state.trashItems.size, "file") + " you can restore",
                    onClick = onOpenTrash,
                    modifier = Modifier.testTag("files_trash_tile"),
                )
                SoftSettingDivider()
                SoftSettingRow(
                    icon = LucideIcons.Smartphone,
                    iconBg = soft.sky,
                    iconTint = soft.skyInk,
                    title = "Storage",
                    subtitle = "${state.storageFreeGb} GB free of ${state.storageTotalGb} GB",
                    onClick = { showStorage = !showStorage },
                    trailing = {
                        Icon(
                            imageVector = if (showStorage) LucideIcons.ChevronUp else LucideIcons.ChevronDown,
                            contentDescription = if (showStorage) "Hide storage details" else "Show storage details",
                            tint = s.ink3,
                            modifier = Modifier.size(17.dp),
                        )
                    },
                )
                if (showStorage) {
                    Column(modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 18.dp)) {
                        SoftTextWithPill(
                            label = "Used on device",
                            pill = "${state.storageFreeGb} GB free",
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Text(
                                text = state.storageUsedGb.toString(),
                                style = SoftType.heroNumber,
                                color = s.ink,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.alignByBaseline(),
                            )
                            Text(
                                text = "GB",
                                style = SoftType.heroNumberUnit,
                                color = s.ink3,
                                modifier = Modifier
                                    .alignByBaseline()
                                    .padding(start = 6.dp),
                            )
                            Text(
                                text = "of ${state.storageTotalGb} GB",
                                style = SoftType.meta.copy(fontSize = 13.5.sp),
                                color = s.ink2,
                                maxLines = 2,
                                modifier = Modifier
                                    .alignByBaseline()
                                    .padding(start = 12.dp),
                            )
                        }
                        SoftStorageBars(
                            items = storageBars,
                            onBarClick = { barLabel ->
                                selectedCategoryFilter = when (barLabel) {
                                    "Photos" -> "Photos"
                                    "Videos" -> "Videos"
                                    "Docs" -> "Documents"
                                    else -> "All"
                                }
                                // The files it narrows are further up.
                                scope.launch { listState.animateScrollToItem(0) }
                            },
                        )
                    }
                }
            }
        }
    }

    if (confirmClearReceived) {
        SoftSheetContainer(
            onDismiss = { confirmClearReceived = false },
            title = "Clear received files?",
            subtitle = "Your files stay where they are.",
        ) {
            Text(
                text = "Only the list is emptied: ${countOf(state.receivedFiles.size, "file")}. " +
                    "It keeps the last ${ReceivedIndex.MAX_ENTRIES} files you received.",
                style = SoftType.body,
                color = s.ink2,
            )
            SoftButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                spacing = 10.dp,
            ) {
                SoftButton(
                    label = "Cancel",
                    variant = SoftButtonVariant.Soft,
                    onClick = { confirmClearReceived = false },
                )
                SoftButton(
                    label = "Clear received",
                    variant = SoftButtonVariant.Danger,
                    onClick = {
                        confirmClearReceived = false
                        bridge.clearReceivedList()
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SoftFileEntryRow(
    entry: RecentFileUiModel,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    openLabel: String,
    onTapRow: () -> Unit,
    onLongPressRow: () -> Unit,
    onSelectFromMenu: () -> Unit,
    onSendAction: () -> Unit,
    onShareAction: () -> Unit,
    onVaultAction: (() -> Unit)?,
    onDeleteAction: (() -> Unit)?,
) {
    val s = soft
    var menuExpanded by remember(entry.id) { mutableStateOf(false) }
    val shape = RoundedCornerShape(22.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .clip(shape)
            .background(if (isSelected) s.accentSoft else s.card, shape)
            .then(if (isSelected) Modifier.border(1.5.dp, s.accent, shape) else Modifier)
            .combinedClickable(onClick = onTapRow, onLongClick = onLongPressRow)
            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (isSelectionMode) {
            Checkbox(checked = isSelected, onCheckedChange = null)
        }
        FilePicture(
            name = entry.name,
            saved = entry.contentUriString.ifBlank { entry.localPath },
            category = FileCategory.of(entry).label,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry.name,
                style = SoftType.itemTitle,
                color = s.ink,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${FileCategory.of(entry).label} · ${NexSendAndroidBridge.formatShortSize(entry.sizeBytes)}",
                style = SoftType.meta,
                color = s.ink2,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!isSelectionMode) {
            Box {
                SoftCircleButton(
                    icon = LucideIcons.EllipsisVertical,
                    contentDescription = "File options for ${entry.name}",
                    onClick = { menuExpanded = true },
                    size = 38.dp,
                    backgroundColor = s.canvas,
                    iconSize = 18.dp,
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(openLabel) },
                        onClick = {
                            menuExpanded = false
                            onTapRow()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Send via NexSend") },
                        leadingIcon = { Icon(LucideIcons.Send, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onSendAction()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Share...") },
                        leadingIcon = { Icon(LucideIcons.Share2, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onShareAction()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Select") },
                        onClick = {
                            menuExpanded = false
                            onSelectFromMenu()
                        },
                    )
                    onVaultAction?.let { vaultFn ->
                        DropdownMenuItem(
                            text = { Text("Lock in Safe Vault") },
                            leadingIcon = { Icon(LucideIcons.Lock, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                menuExpanded = false
                                vaultFn()
                            },
                        )
                    }
                    onDeleteAction?.let { delFn ->
                        DropdownMenuItem(
                            text = { Text("Delete", color = s.bad) },
                            leadingIcon = {
                                Icon(LucideIcons.Trash2, contentDescription = null, tint = s.bad, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                delFn()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Lets an item run past the page's margin on both sides. */
private fun Modifier.bleed(by: Dp): Modifier = layout { measurable, constraints ->
    val extra = by.roundToPx()
    val placed = measurable.measure(
        constraints.copy(minWidth = constraints.maxWidth + extra * 2, maxWidth = constraints.maxWidth + extra * 2),
    )
    layout(constraints.maxWidth, placed.height) { placed.place(-extra, 0) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
