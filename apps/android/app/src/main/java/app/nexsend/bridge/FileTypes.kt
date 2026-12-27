package app.nexsend.bridge

import java.util.Locale

/** The kinds of files the Files page filters by. */
enum class FileCategory(val label: String) {
    Photos("Photos"),
    Videos("Videos"),
    Documents("Documents"),
    Audio("Audio"),
    Apps("Apps"),
    Archives("Archives");

    companion object {
        /** The filter that lets every kind through. */
        const val ALL = "All"

        /** The kind of a file: the one the system gave it, or else what its name says. */
        fun of(entry: RecentFileUiModel): FileCategory =
            entries.firstOrNull { it.label == entry.category } ?: ofName(entry.name)

        fun ofName(name: String): FileCategory = when (fileExtension(name)) {
            in FileTypes.photo -> Photos
            in FileTypes.video -> Videos
            in FileTypes.audio -> Audio
            in FileTypes.archive -> Archives
            in FileTypes.app, in FileTypes.program -> Apps
            else -> Documents
        }
    }
}

/** What file extensions stand for. The one table behind filters, pictures and the device scan. */
object FileTypes {
    val photo = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "svg", "tif", "tiff", "avif",
        "nef", "cr2", "cr3", "arw", "dng", "raw", "psd",
    )
    val video = setOf("mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp", "wmv", "flv", "mpg", "mpeg", "ts")
    val audio = setOf("mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "wma", "amr", "mid")
    val archive = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "xz", "bz2", "zst", "iso")
    val app = setOf("apk", "apks", "xapk", "apkm", "aab")
    val program = setOf("exe", "msi", "bat", "cmd", "dmg", "pkg", "deb", "rpm", "appimage")

    /** What is looked for on the device as a document. Anything else stays off the list. */
    val document = setOf(
        "pdf", "epub", "mobi", "azw3", "djvu",
        "doc", "docx", "odt", "rtf", "pages",
        "xls", "xlsx", "xlsm", "csv", "ods", "numbers",
        "ppt", "pptx", "odp", "key",
        "txt", "md", "json", "xml", "html", "htm", "ics", "vcf",
    )
}

/** The extension of a name, or nothing when what follows the last dot is not one. */
internal fun fileExtension(name: String): String {
    val last = name.trim().trimEnd('/').substringAfterLast('/')
    val ext = last.substringAfterLast('.', "").lowercase(Locale.US)
    return if (ext.length in 1..8 && ext.all { it.isLetterOrDigit() } && last.length > ext.length + 1) ext else ""
}
