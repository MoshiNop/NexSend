package app.nexsend.ui.screens

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import app.nexsend.ui.soft.SoftTextWithPill
import app.nexsend.ui.soft.SoftScreenTitle
import app.nexsend.ui.soft.SoftAnimatedItem
import androidx.compose.foundation.layout.heightIn
import android.Manifest
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.FileMultiSelectState
import app.nexsend.bridge.FileSortOption
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftChip
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftEmptyState
import app.nexsend.ui.soft.SoftFileIconBox
import app.nexsend.ui.soft.SoftPastelTile
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftQuickTile
import app.nexsend.ui.soft.SoftRiseIn
import app.nexsend.ui.soft.SoftSectionHeader
import app.nexsend.ui.soft.SoftStorageBarItem
import app.nexsend.ui.soft.SoftStorageBars
import app.nexsend.ui.soft.SoftTextField
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val FILE_FILTER_CATEGORIES = listOf("All", "Photos", "Videos", "Documents", "Audio", "Apps", "Archives")

private val fileThumbnailCache = LruCache<String, ImageBitmap>(96)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
    contentPadding: PaddingValues,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPickAudio: () -> Unit,
    onPickDocuments: () -> Unit,
    onOpenApps: () -> Unit,
    onPickArchives: () -> Unit,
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

    var selectedCategoryFilter by rememberSaveable { mutableStateOf("All") }
    var selectedSortName by rememberSaveable { mutableStateOf(FileSortOption.DATE_DESC.name) }
    val selectedSort = remember(selectedSortName) {
        FileSortOption.entries.firstOrNull { it.name == selectedSortName } ?: FileSortOption.DATE_DESC
    }

    var selectionModeExplicit by rememberSaveable { mutableStateOf(false) }
    var multiSelect by remember { mutableStateOf(FileMultiSelectState()) }
    val isSelectionMode = selectionModeExplicit || multiSelect.isActive

    BackHandler(enabled = isSelectionMode) {
        selectionModeExplicit = false
        multiSelect = multiSelect.clear()
    }

    var hasMediaReadPerm by remember {
        mutableStateOf(checkHasMediaReadPermission(context))
    }
    val mediaPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        hasMediaReadPerm = checkHasMediaReadPermission(context)
        if (hasMediaReadPerm) {
            bridge.refreshAllMediaAndStorage()
        }
    }

    val filteredReceived = remember(state.receivedFiles, searchQuery, selectedCategoryFilter, selectedSort) {
        val base = state.receivedFiles.filter { entry ->
            val matchesQuery = searchQuery.isBlank() || entry.name.contains(searchQuery, ignoreCase = true)
            val matchesCat = selectedCategoryFilter == "All" || classifyFileCategory(entry) == selectedCategoryFilter
            matchesQuery && matchesCat
        }
        NexSendAndroidBridge.sortFileEntries(base, selectedSort)
    }

    val filteredRecent = remember(state.recentFiles, searchQuery, selectedCategoryFilter, selectedSort) {
        val base = state.recentFiles.filter { entry ->
            val matchesQuery = searchQuery.isBlank() || entry.name.contains(searchQuery, ignoreCase = true)
            val matchesCat = selectedCategoryFilter == "All" || classifyFileCategory(entry) == selectedCategoryFilter
            matchesQuery && matchesCat
        }
        NexSendAndroidBridge.sortFileEntries(base, selectedSort).take(40)
    }

    val allVisibleById = remember(filteredReceived, filteredRecent) {
        buildMap {
            filteredReceived.forEach { put(it.id, it) }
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
            when (classifyFileCategory(entry)) {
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
            val mediaEntries = entries.filter { it.contentUriString.startsWith("content://media/") }
            val localEntries = entries.filterNot { it.contentUriString.startsWith("content://media/") }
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "title") {
            SoftRiseIn(index = 0) {
                SoftScreenTitle(title = "Files")
            }
        }

        // 1. Storage: the figure, one thin bar split by kind, and its legend.
        item(key = "storageCard") {
            SoftRiseIn(index = 1) {
                SoftCard(contentPadding = PaddingValues(18.dp)) {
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
                        },
                    )
                }
            }
        }

        // 3. Search Bar
        item(key = "search") {
            SoftTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = "Search received or recent files...",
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

        // 4. Category Filter Chips
        item(key = "categoryChips") {
            // Chips wrap, so no category is ever cut off at the edge of the screen.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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

        // 5. Browse & Stage Media Quick Pickers (6 Android pickers preserved)
        item(key = "quickPickers") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftSectionHeader(title = "Pick & stage")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SoftQuickTile("Photos", LucideIcons.Image, soft.peach, onPickPhotos, Modifier.weight(1f), soft.peachInk)
                    SoftQuickTile("Videos", LucideIcons.Film, soft.blush, onPickVideos, Modifier.weight(1f), soft.blushInk)
                    SoftQuickTile("Audio", LucideIcons.Headphones, soft.pink, onPickAudio, Modifier.weight(1f), soft.pinkInk)
                    SoftQuickTile("Docs", LucideIcons.FileText, soft.butter, onPickDocuments, Modifier.weight(1f), soft.butterInk)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SoftQuickTile(
                        label = "Apps (${state.installedApps.size})",
                        icon = LucideIcons.LayoutGrid,
                        iconBg = soft.lavender,
                        iconTint = soft.lavenderInk,
                        onClick = onOpenApps,
                        modifier = Modifier.weight(1f),
                    )
                    SoftQuickTile(
                        label = "Archives",
                        icon = LucideIcons.FileArchive,
                        iconBg = soft.sky,
                        iconTint = soft.skyInk,
                        onClick = onPickArchives,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 6. Safe Vault & Trash Pastel Tiles
        item(key = "vaultAndTrash") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SoftPastelTile(
                    title = "Safe Vault",
                    value = state.vaultItems.size.toString(),
                    subtitle = (if (state.vaultItems.size == 1) "file" else "files") +
                        " · " + (if (state.vaultUnlocked) "Unlocked" else "PIN locked"),
                    backgroundColor = soft.card,
                    height = 132.dp,
                    onClick = onOpenSafeVault,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .testTag("files_vault_tile"),
                )
                SoftPastelTile(
                    title = "Trash",
                    value = state.trashItems.size.toString(),
                    subtitle = "recoverable",
                    backgroundColor = soft.card,
                    height = 132.dp,
                    onClick = onOpenTrash,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .testTag("files_trash_tile"),
                )
            }
        }

        // 7. Sort Chips + Select Mode Toggle
        item(key = "sortAndSelect") {
            // Sort choices and the select toggle share one wrapping line.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FileSortOption.entries.forEach { opt ->
                    SoftChip(
                        label = opt.label,
                        selected = selectedSort == opt,
                        onClick = { selectedSortName = opt.name },
                    )
                }
                if (allVisibleById.isNotEmpty()) {
                    SoftPill(
                        modifier = Modifier.heightIn(min = 40.dp),
                        text = if (isSelectionMode) "Done" else "Select",
                        tone = if (isSelectionMode) SoftPillTone.SoftOrange else SoftPillTone.Ink,
                        onClick = {
                            if (isSelectionMode) {
                                selectionModeExplicit = false
                                multiSelect = multiSelect.clear()
                            } else {
                                selectionModeExplicit = true
                            }
                        },
                    )
                }
            }
        }

        // 8. Contextual Multi-Select Batch Action Bar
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
                                text = if (multiSelect.count == allVisibleById.size) "Clear All" else "Select All",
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
                                contentDescription = "Exit multi-select",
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
                            label = "Vault",
                            leadingIcon = LucideIcons.Lock,
                            variant = SoftButtonVariant.Soft,
                            enabled = selectedEntries.isNotEmpty(),
                            onClick = {
                                if (!state.vaultUnlocked) {
                                    onOpenSafeVault()
                                    bridge.showToast("Unlock Safe Vault first to encrypt selected files")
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

        // 9. Optional MediaStore Gallery Permission Banner
        if (state.recentFiles.isEmpty() && !hasMediaReadPerm && searchQuery.isBlank()) {
            item(key = "recentMediaPermPrompt") {
                SoftCard(contentPadding = PaddingValues(16.dp)) {
                    Text("Browse recent gallery inline", style = SoftType.itemTitle, color = s.ink)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Photos & Videos pickers above work with zero permissions. Grant optional media access to also preview thumbnails inline here.",
                        style = SoftType.meta.copy(fontSize = 13.sp),
                        color = s.ink2,
                    )
                    Spacer(Modifier.height(12.dp))
                    SoftButton(
                        label = "Show Recent Gallery Feed",
                        variant = SoftButtonVariant.Ink,
                        onClick = {
                            val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                arrayOf(
                                    Manifest.permission.READ_MEDIA_IMAGES,
                                    Manifest.permission.READ_MEDIA_VIDEO,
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

        // 10. Received Downloads List
        if (filteredReceived.isNotEmpty()) {
            item(key = "receivedHeader") {
                SoftSectionHeader(
                    title = "Received downloads",
                    trailing = { SoftPill("${filteredReceived.size}", tone = SoftPillTone.Ghost) },
                )
            }
            itemsIndexed(filteredReceived, key = { _, r -> "recv-${r.id}" }) { _, rec ->
                SoftAnimatedItem {
                    val isAppPkg = ApkBundleInstaller.isApkOrBundleName(rec.name)
                    val isSelected = rec.id in multiSelect.selectedIds
                    SoftFileEntryRow(
                        entry = rec,
                        isSelectionMode = isSelectionMode,
                        isSelected = isSelected,
                        openLabel = if (isAppPkg) "Install APK" else "Open",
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

        // 11. Recent Media List
        if (filteredRecent.isNotEmpty()) {
            item(key = "recentHeader") {
                SoftSectionHeader(
                    title = "Recent media",
                    trailing = { SoftPill("${filteredRecent.size}", tone = SoftPillTone.Ghost) },
                )
            }
            itemsIndexed(filteredRecent, key = { _, r -> "rec-${r.id}" }) { _, rec ->
                SoftAnimatedItem {
                    val isSelected = rec.id in multiSelect.selectedIds
                    SoftFileEntryRow(
                        entry = rec,
                        isSelectionMode = isSelectionMode,
                        isSelected = isSelected,
                        openLabel = "Open",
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
                                    bridge.showToast("Unlock Safe Vault first to encrypt ${rec.name}")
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

        if (filteredReceived.isEmpty() && filteredRecent.isEmpty()) {
            item(key = "emptyFiles") {
                SoftEmptyState(
                    icon = LucideIcons.FolderOpen,
                    title = if (searchQuery.isBlank() && selectedCategoryFilter == "All") {
                        "No downloads or recent files yet"
                    } else {
                        "No matching $selectedCategoryFilter files"
                    },
                    subtitle = "Tap any category tile above to stage Photos, Videos, Audio, Documents, Apps, or Archives.",
                    iconBg = soft.lavender,
                    iconTint = soft.lavenderInk,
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
        SoftFileThumbnailBadge(entry = entry)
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
                text = "${classifyFileCategory(entry)} · ${NexSendAndroidBridge.formatShortSize(entry.sizeBytes)}",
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

private fun checkHasMediaReadPermission(context: android.content.Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val imgOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) ==
            PackageManager.PERMISSION_GRANTED
        val vidOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) ==
            PackageManager.PERMISSION_GRANTED
        val partialOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
            PackageManager.PERMISSION_GRANTED
        imgOk || vidOk || partialOk
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

private fun classifyFileCategory(entry: RecentFileUiModel): String {
    if (entry.category in setOf("Photos", "Videos", "Audio", "Documents", "Archives", "Apps")) {
        return entry.category
    }
    val lower = entry.name.lowercase(Locale.US)
    val ext = lower.substringAfterLast('.', "")
    return when (ext) {
        "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "svg" -> "Photos"
        "mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp" -> "Videos"
        "mp3", "wav", "flac", "aac", "m4a", "ogg", "opus" -> "Audio"
        "zip", "rar", "7z", "tar", "gz", "xz", "bz2", "zst" -> "Archives"
        "apk", "apks", "xapk" -> "Apps"
        else -> "Documents"
    }
}

private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
    val height = options.outHeight
    val width = options.outWidth
    var inSampleSize = 1
    if (height > reqHeight || width > reqWidth) {
        val halfHeight = height / 2
        val halfWidth = width / 2
        while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
            inSampleSize *= 2
        }
    }
    return inSampleSize.coerceAtLeast(1)
}

@Composable
private fun SoftFileThumbnailBadge(entry: RecentFileUiModel) {
    val context = LocalContext.current
    val resolvedCategory = remember(entry.id, entry.name, entry.category) { classifyFileCategory(entry) }
    val cacheKey = remember(entry.id, entry.contentUriString, entry.localPath) {
        "${entry.id}|${entry.contentUriString}|${entry.localPath}"
    }
    var thumb by remember(cacheKey) { mutableStateOf(fileThumbnailCache.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        if (thumb != null) return@LaunchedEffect
        val bitmap: ImageBitmap? = withContext(Dispatchers.IO) {
            fileThumbnailCache.get(cacheKey)?.let { return@withContext it }
            val decoded = runCatching {
                val uriStr = entry.contentUriString
                if (uriStr.startsWith("content://") && (resolvedCategory == "Photos" || resolvedCategory == "Videos")) {
                    val uri = Uri.parse(uriStr)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        return@runCatching context.contentResolver.loadThumbnail(uri, Size(128, 128), null).asImageBitmap()
                    }
                    if (resolvedCategory == "Photos") {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        context.contentResolver.openInputStream(uri)?.use { inp ->
                            BitmapFactory.decodeStream(inp, null, bounds)
                        }
                        val opts = BitmapFactory.Options().apply {
                            inSampleSize = calculateInSampleSize(bounds, 128, 128)
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        return@runCatching context.contentResolver.openInputStream(uri)?.use { inp ->
                            BitmapFactory.decodeStream(inp, null, opts)?.asImageBitmap()
                        }
                    }
                }
                val localPath = entry.localPath
                if (localPath.isNotBlank()) {
                    val file = File(localPath)
                    if (file.exists() && file.isFile) {
                        when (resolvedCategory) {
                            "Photos" -> {
                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeFile(file.absolutePath, bounds)
                                val opts = BitmapFactory.Options().apply {
                                    inSampleSize = calculateInSampleSize(bounds, 128, 128)
                                    inPreferredConfig = Bitmap.Config.RGB_565
                                }
                                return@runCatching BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
                            }
                            "Videos" -> {
                                val retriever = MediaMetadataRetriever()
                                return@runCatching try {
                                    retriever.setDataSource(file.absolutePath)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                                        retriever.getScaledFrameAtTime(
                                            0L,
                                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                            128,
                                            128,
                                        )?.asImageBitmap()
                                    } else {
                                        retriever.getFrameAtTime(0)?.asImageBitmap()
                                    }
                                } finally {
                                    runCatching { retriever.release() }
                                }
                            }
                            "Apps" -> {
                                @Suppress("DEPRECATION")
                                val pkgInfo = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
                                val appInfo = pkgInfo?.applicationInfo?.apply {
                                    sourceDir = file.absolutePath
                                    publicSourceDir = file.absolutePath
                                }
                                val drawable = appInfo?.loadIcon(context.packageManager) ?: return@runCatching null
                                val w = drawable.intrinsicWidth.coerceIn(48, 128)
                                val h = drawable.intrinsicHeight.coerceIn(48, 128)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                val canvas = Canvas(bmp)
                                drawable.setBounds(0, 0, w, h)
                                drawable.draw(canvas)
                                return@runCatching bmp.asImageBitmap()
                            }
                        }
                    }
                }
                null
            }.getOrNull()
            if (decoded != null) {
                fileThumbnailCache.put(cacheKey, decoded)
            }
            decoded
        }
        thumb = bitmap
    }

    if (thumb != null) {
        Image(
            bitmap = thumb!!,
            contentDescription = entry.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(16.dp)),
        )
    } else {
        SoftFileIconBox(categoryOrName = resolvedCategory, size = 44.dp)
    }
}
