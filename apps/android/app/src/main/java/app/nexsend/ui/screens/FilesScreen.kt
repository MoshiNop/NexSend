package app.nexsend.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.ui.components.HeaderAvatarBar
import app.nexsend.ui.components.NexSendIcons
import app.nexsend.ui.components.StorageBreakdownBar
import app.nexsend.ui.design.BentoActionTile
import app.nexsend.ui.design.WashCard
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.design.rememberConnectedTileShape
import app.nexsend.ui.theme.LocalNexSendColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val FILE_FILTER_CATEGORIES = listOf("All", "Photos", "Videos", "Audio", "Documents", "Archives", "Apps")

@Composable
fun FilesScreen(
    state: AndroidUiState,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onOpenProfile: () -> Unit,
    onPickPhotos: () -> Unit,
    onPickVideos: () -> Unit,
    onPickAudio: () -> Unit,
    onPickDocuments: () -> Unit,
    onOpenApps: () -> Unit,
    onPickArchives: () -> Unit,
    onOpenSafeVault: () -> Unit,
    onOpenTrash: () -> Unit,
    onStageRecentFile: (RecentFileUiModel) -> Unit,
    onOpenReceivedFile: (RecentFileUiModel) -> Unit,
    onMoveReceivedToVault: (RecentFileUiModel) -> Unit,
    onMoveReceivedToTrash: (RecentFileUiModel) -> Unit
) {
    val ext = LocalNexSendColors.current
    var selectedCategoryFilter by remember { mutableStateOf("All") }

    val filteredReceived = remember(state.receivedFiles, searchQuery, selectedCategoryFilter) {
        state.receivedFiles.filter { entry ->
            val matchesQuery = searchQuery.isBlank() || entry.name.contains(searchQuery, ignoreCase = true)
            val matchesCat = selectedCategoryFilter == "All" || classifyFileCategory(entry) == selectedCategoryFilter
            matchesQuery && matchesCat
        }
    }
    val filteredRecent = remember(state.recentFiles, searchQuery, selectedCategoryFilter) {
        state.recentFiles.filter { entry ->
            val matchesQuery = searchQuery.isBlank() || entry.name.contains(searchQuery, ignoreCase = true)
            val matchesCat = selectedCategoryFilter == "All" || classifyFileCategory(entry) == selectedCategoryFilter
            matchesQuery && matchesCat
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "header") {
            HeaderAvatarBar(
                title = "Files",
                alias = state.alias,
                onOpenSearch = null,
                onOpenProfile = onOpenProfile
            )
        }

        item(key = "search") {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("Search received or recent files...") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotBlank()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(999.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.84f)
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 2x3 Category Bento Tiles
        item(key = "categoriesBento") {
            val isDark = ext.isDark
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BentoActionTile(
                        icon = NexSendIcons.Photo,
                        title = "Photos",
                        subtitle = "Gallery images",
                        toneTop = if (isDark) Color(0xFF192B52) else Color(0xFFE6F0FF),
                        toneBottom = if (isDark) Color(0xFF121F3C) else Color(0xFFD5E6FF),
                        accentColor = ext.tilePhotosFg,
                        onClick = onPickPhotos,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.Video,
                        title = "Videos",
                        subtitle = "Clips & reels",
                        toneTop = if (isDark) Color(0xFF21244D) else Color(0xFFEDE8FF),
                        toneBottom = if (isDark) Color(0xFF171A38) else Color(0xFFDFD7FF),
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
                        toneTop = if (isDark) Color(0xFF13333A) else Color(0xFFE0F7F4),
                        toneBottom = if (isDark) Color(0xFF0E262B) else Color(0xFFCCF0EC),
                        accentColor = ext.tileAudioFg,
                        onClick = onPickAudio,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.Document,
                        title = "Documents",
                        subtitle = "PDFs & files",
                        toneTop = if (isDark) Color(0xFF332D1B) else Color(0xFFFFF6DC),
                        toneBottom = if (isDark) Color(0xFF241F12) else Color(0xFFFFECC2),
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
                        toneTop = if (isDark) Color(0xFF332620) else Color(0xFFFFEFE5),
                        toneBottom = if (isDark) Color(0xFF261C17) else Color(0xFFFFE1CE),
                        accentColor = ext.tileAppsFg,
                        onClick = onOpenApps,
                        modifier = Modifier.weight(1f)
                    )
                    BentoActionTile(
                        icon = NexSendIcons.Archive,
                        title = "Archives",
                        subtitle = "Compressed files",
                        toneTop = if (isDark) Color(0xFF361F31) else Color(0xFFFDEAF6),
                        toneBottom = if (isDark) Color(0xFF281624) else Color(0xFFFAD7EE),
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
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                NexSendIcons.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text("Safe Vault", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "${state.vaultItems.size} locked",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                WashCard(
                    modifier = Modifier
                        .weight(1f)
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
                        Column {
                            Text("Trash", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "${state.trashItems.size} items",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Storage Card
        item(key = "storageCard") {
            WashCard(
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Device Storage",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${state.storageUsedGb} GB / ${state.storageTotalGb} GB",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    StorageBreakdownBar(
                        primaryFraction = state.storagePrimaryFraction,
                        secondaryFraction = state.storageSecondaryFraction
                    )
                    Text(
                        text = "${state.storageFreeGb} GB free • Save destination: ${state.downloadDir}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        item(key = "categoryFilters") {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(FILE_FILTER_CATEGORIES, key = { it }) { cat ->
                    FilterChip(
                        selected = selectedCategoryFilter == cat,
                        onClick = { selectedCategoryFilter = cat },
                        label = { Text(cat) }
                    )
                }
            }
        }

        if (filteredReceived.isNotEmpty()) {
            item(key = "receivedHeader") {
                Text(
                    text = "Received Downloads (${filteredReceived.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            itemsIndexed(filteredReceived, key = { _, r -> "recv-${r.id}" }) { idx, rec ->
                FileEntryRow(
                    entry = rec,
                    shape = rememberConnectedTileShape(idx, filteredReceived.size),
                    primaryActionLabel = "Open",
                    onPrimaryAction = { onOpenReceivedFile(rec) },
                    onStageAction = { onStageRecentFile(rec) },
                    onVaultAction = { onMoveReceivedToVault(rec) },
                    onTrashAction = { onMoveReceivedToTrash(rec) }
                )
            }
        }

        if (filteredRecent.isNotEmpty()) {
            item(key = "recentHeader") {
                Text(
                    text = "Recent Media (${filteredRecent.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            itemsIndexed(filteredRecent.take(30), key = { _, r -> "rec-${r.id}" }) { idx, rec ->
                val listSize = filteredRecent.size.coerceAtMost(30)
                FileEntryRow(
                    entry = rec,
                    shape = rememberConnectedTileShape(idx, listSize),
                    primaryActionLabel = "Stage",
                    onPrimaryAction = { onStageRecentFile(rec) },
                    onStageAction = null,
                    onVaultAction = null,
                    onTrashAction = null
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FileEntryRow(
    entry: RecentFileUiModel,
    shape: androidx.compose.ui.graphics.Shape,
    primaryActionLabel: String,
    onPrimaryAction: () -> Unit,
    onStageAction: (() -> Unit)?,
    onVaultAction: (() -> Unit)?,
    onTrashAction: (() -> Unit)?
) {
    var menuExpanded by remember(entry.id) { mutableStateOf(false) }

    WashCard(
        shape = shape,
        modifier = Modifier
            .fillMaxWidth()
            .nexSendPressable(onClick = onPrimaryAction)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FileThumbnailBadge(entry = entry)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${classifyFileCategory(entry)} • ${NexSendAndroidBridge.formatShortSize(entry.sizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            if (onStageAction != null) {
                OutlinedButton(
                    onClick = onStageAction,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text("Send", style = MaterialTheme.typography.labelMedium)
                }
            }
            FilledTonalButton(
                onClick = onPrimaryAction,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
            ) {
                Text(primaryActionLabel, style = MaterialTheme.typography.labelMedium)
            }
            if (onVaultAction != null || onTrashAction != null) {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "File options for ${entry.name}"
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        onVaultAction?.let { vaultFn ->
                            DropdownMenuItem(
                                text = { Text("Move to Safe Vault") },
                                onClick = {
                                    menuExpanded = false
                                    vaultFn()
                                }
                            )
                        }
                        onTrashAction?.let { trashFn ->
                            DropdownMenuItem(
                                text = { Text("Move to Trash", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    menuExpanded = false
                                    trashFn()
                                }
                            )
                        }
                    }
                }
            }
        }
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

@Composable
private fun FileThumbnailBadge(entry: RecentFileUiModel) {
    val context = LocalContext.current
    val resolvedCategory = remember(entry.id, entry.name, entry.category) { classifyFileCategory(entry) }
    var thumb by remember(entry.id) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(entry.id, entry.contentUriString, entry.localPath) {
        val bitmap: ImageBitmap? = withContext(Dispatchers.IO) {
            runCatching {
                val uriStr = entry.contentUriString
                if (uriStr.startsWith("content://") && (resolvedCategory == "Photos" || resolvedCategory == "Videos")) {
                    val uri = Uri.parse(uriStr)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        return@runCatching context.contentResolver.loadThumbnail(uri, Size(128, 128), null).asImageBitmap()
                    }
                    if (resolvedCategory == "Photos") {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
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
                                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                                return@runCatching BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
                            }
                            "Videos" -> {
                                val retriever = MediaMetadataRetriever()
                                return@runCatching try {
                                    retriever.setDataSource(file.absolutePath)
                                    retriever.getFrameAtTime(0)?.asImageBitmap()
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
            .size(42.dp)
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
