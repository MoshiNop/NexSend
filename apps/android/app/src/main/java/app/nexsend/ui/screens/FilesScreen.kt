package app.nexsend.ui.screens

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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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
import app.nexsend.ui.components.StorageBreakdownBar
import app.nexsend.ui.glass.DeskChip
import app.nexsend.ui.glass.EmptyHero
import app.nexsend.ui.glass.GlassChip
import app.nexsend.ui.glass.GlassCircle
import app.nexsend.ui.glass.GlassIcon
import app.nexsend.ui.glass.GlassPanel
import app.nexsend.ui.glass.GlassPill
import app.nexsend.ui.glass.GlassTextField
import app.nexsend.ui.glass.LocalHapticsEnabled
import app.nexsend.ui.glass.Section
import app.nexsend.ui.glass.ToneBentoTile
import app.nexsend.ui.glass.WashPanel
import app.nexsend.ui.glass.cardPaint
import app.nexsend.ui.glass.chipRowFade
import app.nexsend.ui.glass.pressable
import app.nexsend.ui.glass.riseIn
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val FILE_FILTER_CATEGORIES = listOf("All", "Photos", "Videos", "Audio", "Documents", "Archives", "Apps")

private val fileThumbnailCache = LruCache<String, ImageBitmap>(96)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(
    state: AndroidUiState,
    bridge: NexSendAndroidBridge,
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
    val c = clear
    val haptic = LocalHapticFeedback.current
    val hapticsAllowed = LocalHapticsEnabled.current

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

    val chromeInsets = app.nexsend.ui.glass.LocalScreenChromeInsets.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = chromeInsets.top, bottom = chromeInsets.bottom),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "search") {
            GlassTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = "Search received or recent files...",
                leading = { Icon(LucideIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailing = if (searchQuery.isNotBlank()) {
                    {
                        GlassCircle(onClick = { onSearchChange("") }, size = 34.dp) {
                            Icon(LucideIcons.Close, contentDescription = "Clear search", modifier = Modifier.size(15.dp))
                        }
                    }
                } else null,
            )
        }

        // 2x3 Category Bento Tiles in Clear Tone Palette
        item(key = "categoriesBento") {
            Section(title = "Browse & Stage Media") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ToneBentoTile(
                            tone = CardTone.Blush,
                            icon = LucideIcons.Image,
                            title = "Photos",
                            subtitle = "Photo Picker",
                            onClick = onPickPhotos,
                            modifier = Modifier.weight(1f).fillMaxHeight().riseIn(0, "catPhotos"),
                        )
                        ToneBentoTile(
                            tone = CardTone.Ice,
                            icon = LucideIcons.Film,
                            title = "Videos",
                            subtitle = "Clips & reels",
                            onClick = onPickVideos,
                            modifier = Modifier.weight(1f).fillMaxHeight().riseIn(1, "catVideos"),
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ToneBentoTile(
                            tone = CardTone.Honey,
                            icon = LucideIcons.Headphones,
                            title = "Audio",
                            subtitle = "Music & voice",
                            onClick = onPickAudio,
                            modifier = Modifier.weight(1f).fillMaxHeight().riseIn(2, "catAudio"),
                        )
                        ToneBentoTile(
                            tone = CardTone.Lavender,
                            icon = LucideIcons.FileText,
                            title = "Documents",
                            subtitle = "PDF, Docs & CSV",
                            onClick = onPickDocuments,
                            modifier = Modifier.weight(1f).fillMaxHeight().riseIn(3, "catDocs"),
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ToneBentoTile(
                            tone = CardTone.Sage,
                            icon = LucideIcons.LayoutGrid,
                            title = "Apps",
                            subtitle = "${state.installedApps.size} installed",
                            onClick = onOpenApps,
                            modifier = Modifier.weight(1f).fillMaxHeight().riseIn(4, "catApps"),
                        )
                        ToneBentoTile(
                            tone = CardTone.Peach,
                            icon = LucideIcons.FileArchive,
                            title = "Archives",
                            subtitle = "ZIP, 7z & bundles",
                            onClick = onPickArchives,
                            modifier = Modifier.weight(1f).fillMaxHeight().riseIn(5, "catArchives"),
                        )
                    }
                }
            }
        }

        // Security Vault & Trash Bento Row
        item(key = "securityTools") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ToneBentoTile(
                    tone = CardTone.Lavender,
                    icon = if (state.vaultUnlocked) LucideIcons.LockOpen else LucideIcons.Lock,
                    title = "Safe Vault",
                    subtitle = if (state.vaultUnlocked) "Unlocked" else "PIN encrypted",
                    badge = "${state.vaultItems.size}",
                    activeDot = state.vaultUnlocked,
                    onClick = onOpenSafeVault,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                ToneBentoTile(
                    tone = CardTone.Blush,
                    icon = LucideIcons.Trash2,
                    title = "Trash",
                    subtitle = "Recover deleted",
                    badge = "${state.trashItems.size}",
                    onClick = onOpenTrash,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }

        // Storage Card
        item(key = "storageCard") {
            WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        GlassIcon(tint = Candy.Sky, size = 38.dp) {
                            Icon(LucideIcons.Gauge, contentDescription = null, modifier = Modifier.size(19.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Device Storage", style = ClearType.item, color = c.ink)
                            Text(
                                text = state.downloadDir,
                                style = ClearType.hint,
                                color = c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "${state.storageUsedGb} / ${state.storageTotalGb} GB",
                            style = ClearType.num,
                            color = Candy.Sky,
                        )
                    }
                    StorageBreakdownBar(
                        primaryFraction = state.storagePrimaryFraction,
                        secondaryFraction = state.storageSecondaryFraction,
                    )
                    Text(
                        text = "${state.storageFreeGb} GB free on internal volume",
                        style = ClearType.sub,
                        color = c.muted,
                    )
                }
            }
        }

        // Filter Chips + Sort + Multi-Select
        item(key = "categoryAndSortControls") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .chipRowFade(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(end = 24.dp),
                ) {
                    items(FILE_FILTER_CATEGORIES, key = { it }) { cat ->
                        DeskChip(
                            label = cat,
                            selected = selectedCategoryFilter == cat,
                            onClick = { selectedCategoryFilter = cat },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .chipRowFade()
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        FileSortOption.entries.forEach { opt ->
                            GlassChip(
                                label = opt.label,
                                selected = selectedSort == opt,
                                onClick = { selectedSortName = opt.name },
                                accent = Candy.Sky,
                            )
                        }
                    }

                    if (allVisibleById.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        GlassChip(
                            label = if (isSelectionMode) "Done" else "Select",
                            selected = isSelectionMode,
                            onClick = {
                                if (isSelectionMode) {
                                    selectionModeExplicit = false
                                    multiSelect = multiSelect.clear()
                                } else {
                                    selectionModeExplicit = true
                                }
                            },
                            accent = Candy.Grape,
                        )
                    }
                }
            }
        }

        // Contextual Batch Action Bar
        if (isSelectionMode) {
            item(key = "batchActionBar") {
                val selectedEntries = remember(multiSelect.selectedIds, allVisibleById) {
                    multiSelect.selectedIds.mapNotNull { allVisibleById[it] }
                }
                val selectedReceived = remember(selectedEntries, receivedIds) {
                    selectedEntries.filter { it.id in receivedIds }
                }
                GlassPanel(
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${selectedEntries.size} selected",
                                style = ClearType.card.copy(fontFeatureSettings = "tnum"),
                                color = c.ink,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                GlassChip(
                                    label = if (multiSelect.count == allVisibleById.size) "Clear All" else "Select All",
                                    selected = false,
                                    onClick = {
                                        multiSelect = if (multiSelect.count == allVisibleById.size) {
                                            multiSelect.clear()
                                        } else {
                                            multiSelect.selectAll(allVisibleById.keys)
                                        }
                                    },
                                )
                                GlassCircle(
                                    onClick = {
                                        selectionModeExplicit = false
                                        multiSelect = multiSelect.clear()
                                    },
                                    size = 38.dp,
                                ) {
                                    Icon(LucideIcons.Close, contentDescription = "Exit multi-select", modifier = Modifier.size(16.dp))
                                }
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GlassPill(
                                label = "Send",
                                enabled = selectedEntries.isNotEmpty(),
                                accent = Candy.Sky,
                                leading = { Icon(LucideIcons.Send, null, modifier = Modifier.size(15.dp)) },
                                onClick = {
                                    bridge.stageRecentItemsBatch(selectedEntries)
                                    selectionModeExplicit = false
                                    multiSelect = multiSelect.clear()
                                    onBatchStaged()
                                },
                            )
                            GlassPill(
                                label = "Share",
                                enabled = selectedEntries.isNotEmpty(),
                                leading = { Icon(LucideIcons.Share2, null, modifier = Modifier.size(15.dp)) },
                                onClick = { bridge.shareFilesExternally(selectedEntries) },
                            )
                            GlassPill(
                                label = "Vault",
                                enabled = selectedEntries.isNotEmpty(),
                                accent = Candy.Grape,
                                leading = { Icon(LucideIcons.Lock, null, modifier = Modifier.size(15.dp)) },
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
                            GlassPill(
                                label = "Delete",
                                enabled = selectedEntries.isNotEmpty(),
                                accent = Candy.Tomato,
                                leading = { Icon(LucideIcons.Trash2, null, modifier = Modifier.size(15.dp)) },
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
        }

        if (state.recentFiles.isEmpty() && !hasMediaReadPerm && searchQuery.isBlank()) {
            item(key = "recentMediaPermPrompt") {
                WashPanel(shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Optional: Browse Recent Gallery Inline", style = ClearType.card, color = c.ink)
                        Text(
                            text = "Photos & Videos tiles above work with zero permissions via Android Photo Picker. Grant optional read access to also list thumbnails inline here.",
                            style = ClearType.sub,
                            color = c.muted,
                        )
                        GlassPill(
                            label = "Show Recent Gallery Feed",
                            accent = Candy.Sky,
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
        }

        if (filteredReceived.isNotEmpty()) {
            item(key = "receivedHeader") {
                Section(title = "Received Downloads (${filteredReceived.size})") {}
            }
            itemsIndexed(filteredReceived, key = { _, r -> "recv-${r.id}" }) { idx, rec ->
                val isAppPkg = ApkBundleInstaller.isApkOrBundleName(rec.name)
                val isSelected = rec.id in multiSelect.selectedIds
                FileEntryRow(
                    entry = rec,
                    isSelectionMode = isSelectionMode,
                    isSelected = isSelected,
                    openLabel = if (isAppPkg) "Install APK" else "Open",
                    onTapRow = {
                        if (isSelectionMode) multiSelect = multiSelect.toggle(rec.id)
                        else onOpenReceivedFile(rec)
                    },
                    onLongPressRow = {
                        if (hapticsAllowed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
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
                    modifier = Modifier.riseIn(idx.coerceAtMost(6), "recv-${rec.id}"),
                )
            }
        }

        if (filteredRecent.isNotEmpty()) {
            item(key = "recentHeader") {
                Section(title = "Recent Media (${filteredRecent.size})") {}
            }
            itemsIndexed(filteredRecent, key = { _, r -> "rec-${r.id}" }) { idx, rec ->
                val isSelected = rec.id in multiSelect.selectedIds
                FileEntryRow(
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
                        if (hapticsAllowed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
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
                    modifier = Modifier.riseIn(idx.coerceAtMost(6), "rec-${rec.id}"),
                )
            }
        }

        if (filteredReceived.isEmpty() && filteredRecent.isEmpty()) {
            item(key = "emptyFiles") {
                EmptyHero(
                    icon = LucideIcons.FolderOpen,
                    title = if (searchQuery.isBlank() && selectedCategoryFilter == "All") {
                        "No downloads or recent files yet"
                    } else {
                        "No matching $selectedCategoryFilter files"
                    },
                    subtitle = "Tap any category above to pick Photos, Videos, Audio, Documents, Apps, or Archives to send.",
                    tint = Candy.Grape,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileEntryRow(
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
    modifier: Modifier = Modifier,
) {
    val c = clear
    var menuExpanded by remember(entry.id) { mutableStateOf(false) }

    val rowShape = RoundedCornerShape(22.dp)
    val rowMod = if (isSelected) {
        modifier
            .fillMaxWidth()
            .cardPaint(CardTone.Lavender, radius = 22.dp)
            .combinedClickable(onClick = onTapRow, onLongClick = onLongPressRow)
    } else {
        modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(if (c.isDark) Color(0xFF1E2244).copy(alpha = 0.64f) else Color.White.copy(alpha = 0.56f), rowShape)
            .border(1.dp, c.hair, rowShape)
            .combinedClickable(onClick = onTapRow, onLongClick = onLongPressRow)
    }

    Row(
        modifier = rowMod
            .defaultMinSize(minHeight = 62.dp)
            .padding(start = 14.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (isSelectionMode) {
            Checkbox(checked = isSelected, onCheckedChange = null)
        }
        FileThumbnailBadge(entry = entry)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry.name,
                style = ClearType.item.copy(fontSize = 15.sp),
                color = c.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${classifyFileCategory(entry)} • ${NexSendAndroidBridge.formatShortSize(entry.sizeBytes)}",
                style = ClearType.sub.copy(fontSize = 12.sp),
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!isSelectionMode) {
            Box {
                GlassCircle(
                    onClick = { menuExpanded = true },
                    size = 40.dp,
                ) {
                    Icon(
                        imageVector = LucideIcons.EllipsisVertical,
                        contentDescription = "File options for ${entry.name}",
                        modifier = Modifier.size(18.dp),
                    )
                }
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
                        leadingIcon = {
                            Icon(LucideIcons.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            onSendAction()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Share...") },
                        leadingIcon = {
                            Icon(LucideIcons.Share2, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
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
                            leadingIcon = {
                                Icon(LucideIcons.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                vaultFn()
                            },
                        )
                    }
                    onDeleteAction?.let { delFn ->
                        DropdownMenuItem(
                            text = { Text("Delete", color = Candy.Tomato) },
                            leadingIcon = {
                                Icon(
                                    LucideIcons.Trash2,
                                    contentDescription = null,
                                    tint = Candy.Tomato,
                                    modifier = Modifier.size(18.dp),
                                )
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
private fun FileThumbnailBadge(entry: RecentFileUiModel) {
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

    val (fallbackIcon, tint) = when (resolvedCategory) {
        "Photos" -> LucideIcons.Image to Candy.Bubblegum
        "Videos" -> LucideIcons.Film to Candy.Sky
        "Audio" -> LucideIcons.Headphones to Candy.Tangerine
        "Archives" -> LucideIcons.FileArchive to Candy.Mint
        "Apps" -> LucideIcons.LayoutGrid to Candy.Lime
        else -> LucideIcons.FileText to Candy.Grape
    }

    if (thumb != null) {
        Image(
            bitmap = thumb!!,
            contentDescription = entry.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(13.dp)),
        )
    } else {
        GlassIcon(tint = tint, size = 44.dp, shape = RoundedCornerShape(13.dp)) {
            Icon(fallbackIcon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}
