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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.FileMultiSelectState
import app.nexsend.bridge.FileSortOption
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.StorageBreakdownBar
import app.nexsend.ui.design.BentoActionTile
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.LocalHapticsEnabled
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.theme.LocalNexSendColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val FILE_FILTER_CATEGORIES = listOf("All", "Photos", "Videos", "Audio", "Documents", "Archives", "Apps")

/**
 * Process-wide bounded thumbnail cache preventing redundant disk/MediaStore decode churn
 * when scrolling `FilesScreen` LazyColumn rows.
 */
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
    }
) {
    val context = LocalContext.current
    val ext = LocalNexSendColors.current
    val scheme = MaterialTheme.colorScheme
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
        ActivityResultContracts.RequestMultiplePermissions()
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

    val tileBottomColor = if (ext.isAmoled) Color.Black else scheme.surfaceContainerLow

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "search") {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = {
                    Text(
                        "Search received or recent files...",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = scheme.primary
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotBlank()) {
                        IconButton(
                            onClick = { onSearchChange("") },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(999.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = if (ext.isAmoled) scheme.surfaceContainer else scheme.surfaceContainerLow,
                    unfocusedContainerColor = if (ext.isAmoled) scheme.surfaceContainerLow else scheme.surfaceContainerLowest
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 2x3 Category Bento Tiles honoring Dynamic Color & #000000 AMOLED
        item(key = "categoriesBento") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.Photo,
                        title = "Photos",
                        subtitle = "Photo Picker",
                        toneTop = ext.tilePhotosBg,
                        toneBottom = tileBottomColor,
                        accentColor = ext.tilePhotosFg,
                        onClick = onPickPhotos,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.Video,
                        title = "Videos",
                        subtitle = "Clips & reels",
                        toneTop = ext.tileVideosBg,
                        toneBottom = tileBottomColor,
                        accentColor = ext.tileVideosFg,
                        onClick = onPickVideos,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.Audio,
                        title = "Audio",
                        subtitle = "Music & voice",
                        toneTop = ext.tileAudioBg,
                        toneBottom = tileBottomColor,
                        accentColor = ext.tileAudioFg,
                        onClick = onPickAudio,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.Document,
                        title = "Documents",
                        subtitle = "PDFs & docs",
                        toneTop = ext.tileDocsBg,
                        toneBottom = tileBottomColor,
                        accentColor = ext.tileDocsFg,
                        onClick = onPickDocuments,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.Apps,
                        title = "Apps",
                        subtitle = "Installed APKs",
                        toneTop = ext.tileAppsBg,
                        toneBottom = tileBottomColor,
                        accentColor = ext.tileAppsFg,
                        onClick = onOpenApps,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.Archive,
                        title = "Archives",
                        subtitle = "ZIP, 7z, TAR",
                        toneTop = ext.tileArchivesBg,
                        toneBottom = tileBottomColor,
                        accentColor = ext.tileArchivesFg,
                        onClick = onPickArchives,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Safe Vault & Trash Quick Cards
        item(key = "securityTools") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                WashCard(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 60.dp)
                        .nexSendPressable(onClick = onOpenSafeVault)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(scheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                NexSendIcons.Lock,
                                contentDescription = null,
                                tint = scheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Safe Vault",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${state.vaultItems.size} locked",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                WashCard(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 60.dp)
                        .nexSendPressable(onClick = onOpenTrash)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ext.warningBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                NexSendIcons.Trash,
                                contentDescription = null,
                                tint = ext.warningFg,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Trash",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${state.trashItems.size} items",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Storage Card with StorageChart Icon
        item(key = "storageCard") {
            WashCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = NexSendIcons.StorageChart,
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Device Storage",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "${state.storageUsedGb} / ${state.storageTotalGb} GB",
                            style = MaterialTheme.typography.labelLarge,
                            color = scheme.primary,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    StorageBreakdownBar(
                        primaryFraction = state.storagePrimaryFraction,
                        secondaryFraction = state.storageSecondaryFraction
                    )
                    Text(
                        text = "${state.storageFreeGb} GB free • Save destination: ${state.downloadDir}",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Category Filters + Sort Chips + Select Mode
        item(key = "categoryAndSortControls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(FILE_FILTER_CATEGORIES, key = { it }) { cat ->
                        FilterChip(
                            selected = selectedCategoryFilter == cat,
                            onClick = { selectedCategoryFilter = cat },
                            label = { Text(cat) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        FileSortOption.entries.forEach { opt ->
                            FilterChip(
                                selected = selectedSort == opt,
                                onClick = { selectedSortName = opt.name },
                                label = {
                                    Text(
                                        opt.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }

                    if (allVisibleById.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = {
                                if (isSelectionMode) {
                                    selectionModeExplicit = false
                                    multiSelect = multiSelect.clear()
                                } else {
                                    selectionModeExplicit = true
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                if (isSelectionMode) "Done" else "Select",
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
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
                    shape = RoundedCornerShape(20.dp),
                    containerColor = scheme.secondaryContainer,
                    borderColor = scheme.primary.copy(alpha = 0.45f),
                    elevation = 4.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${selectedEntries.size} selected",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = scheme.onSecondaryContainer
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = {
                                        multiSelect = if (multiSelect.count == allVisibleById.size) {
                                            multiSelect.clear()
                                        } else {
                                            multiSelect.selectAll(allVisibleById.keys)
                                        }
                                    },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(
                                        if (multiSelect.count == allVisibleById.size) "Clear All" else "Select All",
                                        maxLines = 1
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        selectionModeExplicit = false
                                        multiSelect = multiSelect.clear()
                                    },
                                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Exit multi-select",
                                        tint = scheme.onSecondaryContainer
                                    )
                                }
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    bridge.stageRecentItemsBatch(selectedEntries)
                                    selectionModeExplicit = false
                                    multiSelect = multiSelect.clear()
                                    onBatchStaged()
                                },
                                enabled = selectedEntries.isNotEmpty(),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(NexSendIcons.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Send", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }

                            FilledTonalButton(
                                onClick = {
                                    bridge.shareFilesExternally(selectedEntries)
                                },
                                enabled = selectedEntries.isNotEmpty(),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(NexSendIcons.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }

                            OutlinedButton(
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
                                enabled = selectedEntries.isNotEmpty(),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(NexSendIcons.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Vault", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }

                            OutlinedButton(
                                onClick = {
                                    triggerDeleteEntries(selectedEntries)
                                    selectionModeExplicit = false
                                    multiSelect = multiSelect.clear()
                                },
                                enabled = selectedEntries.isNotEmpty(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(NexSendIcons.Trash, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Delete", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        // Optional Recent Gallery Feed Permission Card
        if (state.recentFiles.isEmpty() && !hasMediaReadPerm && searchQuery.isBlank()) {
            item(key = "recentMediaPermPrompt") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Optional: Browse Recent Gallery Inline",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "The Photos & Videos tiles above work with zero permissions via the Android Photo Picker. Grant optional media read access if you also want recent gallery thumbnails listed inline here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                        FilledTonalButton(
                            onClick = {
                                val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    arrayOf(
                                        Manifest.permission.READ_MEDIA_IMAGES,
                                        Manifest.permission.READ_MEDIA_VIDEO
                                    )
                                } else {
                                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                                }
                                mediaPermLauncher.launch(perms)
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Show Recent Gallery Feed", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        if (filteredReceived.isNotEmpty()) {
            item(key = "receivedHeader") {
                Text(
                    text = "Received Downloads (${filteredReceived.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.semantics { heading() }
                )
            }
            itemsIndexed(filteredReceived, key = { _, r -> "recv-${r.id}" }) { idx, rec ->
                val isAppPkg = ApkBundleInstaller.isApkOrBundleName(rec.name)
                val isSelected = rec.id in multiSelect.selectedIds
                FileEntryRow(
                    entry = rec,
                    shape = rememberConnectedTileShape(idx, filteredReceived.size),
                    isSelectionMode = isSelectionMode,
                    isSelected = isSelected,
                    openLabel = if (isAppPkg) "Install APK" else "Open",
                    onTapRow = {
                        if (isSelectionMode) {
                            multiSelect = multiSelect.toggle(rec.id)
                        } else {
                            onOpenReceivedFile(rec)
                        }
                    },
                    onLongPressRow = {
                        if (hapticsAllowed) {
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
                    }
                )
            }
        }

        if (filteredRecent.isNotEmpty()) {
            item(key = "recentHeader") {
                Text(
                    text = "Recent Media (${filteredRecent.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.semantics { heading() }
                )
            }
            itemsIndexed(filteredRecent, key = { _, r -> "rec-${r.id}" }) { idx, rec ->
                val isSelected = rec.id in multiSelect.selectedIds
                FileEntryRow(
                    entry = rec,
                    shape = rememberConnectedTileShape(idx, filteredRecent.size),
                    isSelectionMode = isSelectionMode,
                    isSelected = isSelected,
                    openLabel = "Open",
                    onTapRow = {
                        if (isSelectionMode) {
                            multiSelect = multiSelect.toggle(rec.id)
                        } else {
                            bridge.openFilePath(
                                rec.contentUriString.ifBlank { rec.localPath },
                                displayNameHint = rec.name
                            )
                        }
                    },
                    onLongPressRow = {
                        if (hapticsAllowed) {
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
                    } else null
                )
            }
        }

        if (filteredReceived.isEmpty() && filteredRecent.isEmpty()) {
            item(key = "emptyFiles") {
                WashCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (searchQuery.isBlank() && selectedCategoryFilter == "All") {
                                "No downloads or recent files yet"
                            } else {
                                "No matching $selectedCategoryFilter files"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Tap any category above to pick Photos, Videos, Audio, Documents, Apps, or Archives to send.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileEntryRow(
    entry: RecentFileUiModel,
    shape: Shape,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    openLabel: String,
    onTapRow: () -> Unit,
    onLongPressRow: () -> Unit,
    onSelectFromMenu: () -> Unit,
    onSendAction: () -> Unit,
    onShareAction: () -> Unit,
    onVaultAction: (() -> Unit)?,
    onDeleteAction: (() -> Unit)?
) {
    val scheme = MaterialTheme.colorScheme
    var menuExpanded by remember(entry.id) { mutableStateOf(false) }

    WashCard(
        shape = shape,
        containerColor = if (isSelected) scheme.secondaryContainer.copy(alpha = 0.72f) else scheme.surfaceContainerLow,
        borderColor = if (isSelected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.72f),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .combinedClickable(
                onClick = onTapRow,
                onLongClick = onLongPressRow
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 60.dp)
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isSelectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = null
                )
            }
            FileThumbnailBadge(entry = entry)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${classifyFileCategory(entry)} • ${NexSendAndroidBridge.formatShortSize(entry.sizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!isSelectionMode) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "File options for ${entry.name}"
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(openLabel) },
                            onClick = {
                                menuExpanded = false
                                onTapRow()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Send via NexSend") },
                            leadingIcon = {
                                Icon(NexSendIcons.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                onSendAction()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Share...") },
                            leadingIcon = {
                                Icon(NexSendIcons.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                onShareAction()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Select") },
                            onClick = {
                                menuExpanded = false
                                onSelectFromMenu()
                            }
                        )
                        onVaultAction?.let { vaultFn ->
                            DropdownMenuItem(
                                text = { Text("Lock in Safe Vault") },
                                leadingIcon = {
                                    Icon(NexSendIcons.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuExpanded = false
                                    vaultFn()
                                }
                            )
                        }
                        onDeleteAction?.let { delFn ->
                            DropdownMenuItem(
                                text = { Text("Delete", color = scheme.error) },
                                leadingIcon = {
                                    Icon(
                                        NexSendIcons.Trash,
                                        contentDescription = null,
                                        tint = scheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    delFn()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun checkHasMediaReadPermission(context: android.content.Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
                                            128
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

    val fallbackIcon = when (resolvedCategory) {
        "Photos" -> NexSendIcons.Photo
        "Videos" -> NexSendIcons.Video
        "Audio" -> NexSendIcons.Audio
        "Archives" -> NexSendIcons.Archive
        "Apps" -> NexSendIcons.Apps
        else -> NexSendIcons.Document
    }

    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        val loaded = thumb
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = entry.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
