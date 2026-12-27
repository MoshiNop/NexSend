package app.nexsend.bridge

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

/** The newest files on this phone, read from the system's own index of shared storage. */
object RecentFiles {

    /** How many recent files the Files page shows at most. */
    const val LIMIT = 100

    /**
     * The newest [LIMIT] files of every kind, newest first. Each kind has its own share, so a
     * hundred new photos do not push the last document out of the Documents filter.
     *
     * Without access to all files the system leaves out what the app may not see.
     * [received] files are skipped: they have a list of their own.
     */
    fun read(resolver: ContentResolver, received: List<RecentFileUiModel>): List<RecentFileUiModel> {
        val skip = SavedFiles.of(received)
        return FileCategory.entries
            .flatMap { category ->
                safeCatching("RecentFiles", "read recent ${category.label}") {
                    readCategory(resolver, category, skip)
                }.orEmpty()
            }
            .sortedByDescending { it.modifiedMs }
            .mapIndexed { index, entry -> entry.copy(accentIndex = index) }
    }

    /** The recent files to list: the newest [LIMIT] that fit the filter and the search, in the order of [sort]. */
    fun toShow(
        files: List<RecentFileUiModel>,
        filter: String,
        search: String,
        sort: FileSortOption,
    ): List<RecentFileUiModel> {
        val newest = NexSendAndroidBridge.sortFileEntries(matching(files, filter, search), FileSortOption.DATE_DESC)
        return NexSendAndroidBridge.sortFileEntries(newest.take(LIMIT), sort)
    }

    /** The files of the kind named by [filter] whose name contains [search]. */
    fun matching(files: List<RecentFileUiModel>, filter: String, search: String): List<RecentFileUiModel> {
        val wanted = search.trim()
        return files.filter { file ->
            (filter == FileCategory.ALL || FileCategory.of(file).label == filter) &&
                file.name.contains(wanted, ignoreCase = true)
        }
    }

    @Suppress("DEPRECATION") // DATA is the only column that tells the folder on every Android version.
    private fun readCategory(
        resolver: ContentResolver,
        category: FileCategory,
        skip: SavedFiles,
    ): List<RecentFileUiModel> {
        val (selection, args) = selectionFor(category)
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
            putString(
                ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC, ${MediaStore.Files.FileColumns._ID} DESC",
            )
            // Older versions ignore the limit; the loop below stops there.
            putInt(ContentResolver.QUERY_ARG_LIMIT, LIMIT + skip.size)
        }
        val columns = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.MIME_TYPE,
        )
        val found = mutableListOf<RecentFileUiModel>()
        resolver.query(MediaStore.Files.getContentUri(VOLUME), columns, query, null)?.use { cursor ->
            while (cursor.moveToNext() && found.size < LIMIT) {
                val id = cursor.getLong(0)
                val path = cursor.getString(4).orEmpty()
                if (skip.contains(id, path)) continue
                // The index holds folders too, and one may be called "backup.zip".
                if (cursor.isNull(5) && File(path).isDirectory) continue
                val name = cursor.getString(1)?.takeIf { it.isNotBlank() }
                    ?: File(path).name.takeIf { it.isNotBlank() }
                    ?: continue
                found.add(
                    RecentFileUiModel(
                        id = "media-$id",
                        name = name,
                        category = category.label,
                        sizeBytes = cursor.getLong(2),
                        localPath = "",
                        contentUriString = ContentUris.withAppendedId(collectionOf(category), id).toString(),
                        accentIndex = 0,
                        modifiedMs = cursor.getLong(3) * 1000L,
                    )
                )
            }
        }
        return found
    }

    /** Photos, videos and music need the address of their own collection for the system's trash. */
    private fun collectionOf(category: FileCategory): Uri = when (category) {
        FileCategory.Photos -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        FileCategory.Videos -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        FileCategory.Audio -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> MediaStore.Files.getContentUri(VOLUME)
    }

    /**
     * Photos, videos and music are what the system recognized as such; the rest goes by extension.
     * Empty files, hidden folders and the private folders of other apps are left out.
     */
    @Suppress("DEPRECATION")
    internal fun selectionFor(category: FileCategory): Pair<String, Array<String>> {
        val path = MediaStore.Files.FileColumns.DATA
        val type = MediaStore.Files.FileColumns.MEDIA_TYPE
        val image = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
        val video = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
        val audio = MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO
        val extensions = when (category) {
            FileCategory.Photos, FileCategory.Videos, FileCategory.Audio -> emptySet()
            FileCategory.Documents -> FileTypes.document
            FileCategory.Apps -> FileTypes.app + FileTypes.program
            FileCategory.Archives -> FileTypes.archive
        }
        val kind = when (category) {
            FileCategory.Photos -> "$type = $image"
            FileCategory.Videos -> "$type = $video"
            FileCategory.Audio -> "$type = $audio"
            else -> "$type NOT IN ($image, $video, $audio) AND (" +
                extensions.joinToString(" OR ") { "$path LIKE ?" } + ")"
        }
        val selection = "$kind AND ${MediaStore.Files.FileColumns.SIZE} > 0" +
            " AND $path NOT LIKE ? AND $path NOT LIKE ? AND $path NOT LIKE ?"
        val args = extensions.map { "%.$it" } + listOf("%/.%", "%/Android/data/%", "%/Android/obb/%")
        return selection to args.toTypedArray()
    }

    private const val VOLUME = "external"
}

/** Where files were saved, by their number in the system's index or by their path. */
internal class SavedFiles(private val ids: Set<Long>, private val paths: Set<String>) {
    val size: Int get() = ids.size + paths.size

    fun contains(id: Long, path: String): Boolean = id in ids || path in paths

    companion object {
        fun of(files: List<RecentFileUiModel>): SavedFiles {
            val ids = HashSet<Long>()
            val paths = HashSet<String>()
            for (file in files) {
                if (file.localPath.isNotBlank()) paths.add(file.localPath)
                if (file.contentUriString.isBlank()) continue
                val uri = Uri.parse(file.contentUriString)
                when (uri.authority) {
                    MediaStore.AUTHORITY -> uri.lastPathSegment?.toLongOrNull()?.let(ids::add)
                    "com.android.externalstorage.documents" ->
                        runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                            ?.takeIf { it.startsWith("primary:") }
                            ?.let { paths.add("${Environment.getExternalStorageDirectory().path}/${it.removePrefix("primary:")}") }
                }
            }
            return SavedFiles(ids, paths)
        }
    }
}
