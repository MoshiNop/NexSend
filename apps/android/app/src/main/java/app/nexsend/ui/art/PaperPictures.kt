package app.nexsend.ui.art

import android.graphics.Typeface
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.nexsend.ui.soft.softSeedTone
import app.nexsend.ui.theme.SoftSkin
import app.nexsend.ui.theme.soft
import java.util.Locale
import kotlin.math.min

/*
 * The small pictures: devices, a cover for each kind of file, and the ways to connect. All are
 * drawn on a square of 64 units and kept in [PaperCache].
 */

// ---------------------------------------------------------------- devices

enum class DeviceKind { Phone, IPhone, Tablet, Laptop, Desktop, Tv, Browser }

private val LaptopWords = listOf("laptop", "book", "thinkpad", "ideapad", "surface", "inspiron", "notebook")
private val TvWords = listOf(" tv", "tv ", "television", "chromecast", "fire stick", "shield")

/**
 * The device to draw for a platform and a name; the name tells a tablet, a laptop or a TV apart.
 * [form] is the shape the device gives itself, which counts unless it is one of the two defaults.
 */
fun deviceKindOf(platform: String?, name: String? = null, form: String? = null): DeviceKind {
    val p = "${platform.orEmpty()} ${form.orEmpty().takeIf { it !in listOf("Phone", "Desktop") }.orEmpty()}"
        .trim().lowercase(Locale.US)
    val n = " ${name.orEmpty().lowercase(Locale.US)} "
    return when {
        "browser" in p || "web" in p -> DeviceKind.Browser
        TvWords.any { it in n } || "tv" in p.split(' ', '-', '/') -> DeviceKind.Tv
        "ipad" in p || "ipad" in n || "tablet" in p || " tab " in n || "tablet" in n -> DeviceKind.Tablet
        "ios" in p || "iphone" in p || "iphone" in n -> DeviceKind.IPhone
        "mac" in p -> if ("imac" in n || "mini" in n || "studio" in n) DeviceKind.Desktop else DeviceKind.Laptop
        "laptop" in p -> DeviceKind.Laptop
        "windows" in p || "linux" in p || "desktop" in p || "pc" in p ->
            if (LaptopWords.any { it in n }) DeviceKind.Laptop else DeviceKind.Desktop
        else -> DeviceKind.Phone
    }
}

/** A device drawn as itself, its screen in the color that belongs to its name. */
@Composable
fun DevicePicture(
    platform: String?,
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    away: Boolean = false,
    form: String? = null,
) {
    val s = soft
    val hue = if (away) s.ink3 else softSeedTone(name).second
    val kind = remember(platform, name, form) { deviceKindOf(platform, name, form) }
    val dark = s.isDark
    PaperPicture("device-$kind-${hue.value}-$dark", size, modifier) { device(kind, hue, dark) }
}

internal fun DrawScope.device(kind: DeviceKind, hue: Color, dark: Boolean) {
    val shell = Color(if (dark) 0xFF4A4843 else 0xFF2B2A27)
    val rim = Color(if (dark) 0xFF6B6861 else 0xFF55524B)
    val metal = Color(if (dark) 0xFF8C8980 else 0xFFC9C5BA)
    when (kind) {
        DeviceKind.Phone, DeviceKind.IPhone -> {
            val apple = kind == DeviceKind.IPhone
            ground(32f, 15f, 59f, dark)
            box(18f, 4f, 28f, 54f, if (apple) 8f else 6.5f, shell)
            box(18.5f, 4.5f, 27f, 53f, if (apple) 7.5f else 6f, rim, stroke = 1f)
            screen(20.5f, 6.5f, 23f, 49f, if (apple) 5.8f else 4.5f, hue)
            if (apple) {
                box(28f, 8.6f, 8f, 2.6f, 1.3f, shell)
            } else {
                dot(32f, 10f, 1.4f, shell)
                line("M46.5 18v8", rim, 1.4f)
            }
        }
        DeviceKind.Tablet -> {
            ground(32f, 21f, 59f, dark)
            box(11f, 6f, 42f, 52f, 5.5f, shell)
            box(11.5f, 6.5f, 41f, 51f, 5f, rim, stroke = 1f)
            screen(14.5f, 9.5f, 35f, 45f, 2.5f, hue)
        }
        DeviceKind.Laptop -> {
            ground(32f, 30f, 53f, dark)
            box(9f, 13f, 46f, 32f, 3.5f, shell)
            screen(11f, 15f, 42f, 28f, 1.8f, hue)
            fill("M3 45H61L58 50.5H6Z", metal)
            fill("M3 45H61V46.6H3Z", Color.White, 0.5f)
            fill("M27 45h10l-1 2h-8z", Color.Black, 0.2f)
        }
        DeviceKind.Desktop -> {
            ground(32f, 17f, 59f, dark)
            fill("M27 46h10l2 11H25z", Color(if (dark) 0xFF77746C else 0xFFB5B1A6))
            box(20f, 56f, 24f, 2.5f, 1.2f, metal)
            box(4f, 9f, 56f, 38f, 4f, shell)
            screen(6.5f, 11.5f, 51f, 31f, 2f, hue)
        }
        DeviceKind.Tv -> {
            ground(32f, 24f, 56f, dark)
            line("M15 48l-4 8M49 48l4 8", rim, 2.4f)
            box(2f, 11f, 60f, 38f, 3f, shell)
            screen(3.8f, 12.8f, 56.4f, 33.6f, 1.8f, hue)
        }
        DeviceKind.Browser -> {
            ground(32f, 24f, 56f, dark)
            box(6f, 10f, 52f, 43f, 5.5f, if (dark) Color(0xFFE9E5DB) else Color.White)
            box(6f, 10f, 52f, 43f, 5.5f, rim, 0.5f, stroke = 1f)
            screen(8.5f, 21f, 47f, 29.5f, 3f, hue)
            dot(12f, 15.5f, 1.5f, Hues.claret)
            dot(16.5f, 15.5f, 1.5f, Hues.ochre)
            dot(21f, 15.5f, 1.5f, Hues.pine)
            box(26f, 13.5f, 28f, 4f, 2f, Color.Black, 0.1f)
        }
    }
}

/** A lit screen that shows a small landscape in the device's color. */
private fun DrawScope.screen(x: Float, y: Float, w: Float, h: Float, r: Float, hue: Color) = rounded(x, y, w, h, r) {
    drawRect(
        Brush.verticalGradient(
            listOf(mix(hue, Color.White, 0.72f), mix(hue, Color.White, 0.36f)),
            startY = y,
            endY = y + h,
        ),
        Offset(x, y),
        Size(w, h),
    )
    dot(x + w * 0.68f, y + h * 0.38f, min(w, h) * 0.15f, Color.White, 0.85f)
    val far = "M$x ${y + h * 0.72f}Q${x + w * 0.35f} ${y + h * 0.5f} ${x + w * 0.62f} ${y + h * 0.7f}" +
        "T${x + w} ${y + h * 0.62f}V${y + h}H${x}Z"
    fill(far, mix(hue, Color.White, 0.18f))
    fill(
        "M$x ${y + h * 0.86f}Q${x + w * 0.5f} ${y + h * 0.66f} ${x + w} ${y + h * 0.88f}V${y + h}H${x}Z",
        mix(hue, Color.Black, 0.18f),
    )
    fill("M$x ${y}H${x + w * 0.55f}L$x ${y + h * 0.62f}Z", Color.White, 0.13f)
}

/** The fixed colors of the file covers: like printed labels, they do not follow the accent. */
internal object Hues {
    val claret = Color(0xFFA3423F)
    val ochre = Color(0xFF96701F)
    val pine = Color(0xFF2F6B52)
    val azure = Color(0xFF2C5F8F)
    val stone = Color(0xFF5F5C54)
    val rose = Color(0xFFA4566A)
}

// ---------------------------------------------------------------- files

enum class FileKind { Photo, Video, Audio, Page, App, Program, Archive, Folder }

private val PhotoTypes = setOf(
    "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "svg", "tif", "tiff", "avif",
    "nef", "cr2", "cr3", "arw", "dng", "raw", "psd",
)
private val VideoTypes = setOf("mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp", "wmv", "flv", "mpg", "mpeg", "ts")
private val AudioTypes = setOf("mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "wma", "amr", "mid")
private val ArchiveTypes = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "xz", "bz2", "zst", "iso")
private val AppTypes = setOf("apk", "apks", "xapk", "apkm", "aab")
private val ProgramTypes = setOf("exe", "msi", "bat", "cmd", "dmg", "pkg", "deb", "rpm", "appimage")

/** The extension of a name, or nothing when what follows the last dot is not one. */
internal fun fileExtension(name: String): String {
    val last = name.trim().trimEnd('/').substringAfterLast('/')
    val ext = last.substringAfterLast('.', "").lowercase(Locale.US)
    return if (ext.length in 1..8 && ext.all { it.isLetterOrDigit() } && last.length > ext.length + 1) ext else ""
}

/** The kind of a file from its name, or from its category when the name does not tell. */
fun fileKindOf(name: String, category: String? = null): FileKind {
    val c = category.orEmpty().lowercase(Locale.US)
    if (c == "directory" || c == "folder" || name.endsWith("/")) return FileKind.Folder
    when (fileExtension(name)) {
        in PhotoTypes -> return FileKind.Photo
        in VideoTypes -> return FileKind.Video
        in AudioTypes -> return FileKind.Audio
        in ArchiveTypes -> return FileKind.Archive
        in AppTypes -> return FileKind.App
        in ProgramTypes -> return FileKind.Program
    }
    val n = name.lowercase(Locale.US)
    return when {
        c.startsWith("photo") && c != "photoorvideo" || c.startsWith("image") || c.startsWith("picture") -> FileKind.Photo
        c.startsWith("video") -> FileKind.Video
        c.startsWith("audio") || c.startsWith("music") -> FileKind.Audio
        c.startsWith("archive") -> FileKind.Archive
        c == "apps" || c == "app" || c == "apk" -> FileKind.App
        // A name that stands for several files, such as "Lake trip, 24 photos".
        fileExtension(name).isEmpty() && Regex("\\bphotos?\\b").containsMatchIn(n) -> FileKind.Photo
        fileExtension(name).isEmpty() && Regex("\\bvideos?\\b").containsMatchIn(n) -> FileKind.Video
        fileExtension(name).isEmpty() && Regex("\\bfolder\\b").containsMatchIn(n) -> FileKind.Folder
        else -> FileKind.Page
    }
}

private enum class PageStyle(val hue: Color) {
    Pdf(Hues.claret), Text(Hues.pine), Word(Hues.azure), Table(Hues.pine), Slides(Hues.ochre), Code(Hues.stone), Other(Hues.stone)
}

private fun pageStyleOf(ext: String): PageStyle = when (ext) {
    "pdf", "epub" -> PageStyle.Pdf
    "doc", "docx", "odt", "rtf", "pages" -> PageStyle.Word
    "xls", "xlsx", "csv", "ods", "numbers" -> PageStyle.Table
    "ppt", "pptx", "odp", "key" -> PageStyle.Slides
    "json", "xml", "html", "htm", "js", "kt", "py", "java", "css", "sh", "c", "cpp", "rs", "yml", "yaml" -> PageStyle.Code
    "txt", "md", "log" -> PageStyle.Text
    else -> PageStyle.Other
}

/** The drawn cover for a file. Pages carry the file's own type on their label. */
@Composable
fun FileCover(name: String, modifier: Modifier = Modifier, category: String? = null, size: Dp = 46.dp) {
    val kind = remember(name, category) { fileKindOf(name, category) }
    FileKindCover(kind, name, modifier, size)
}

@Composable
fun FileKindCover(kind: FileKind, name: String = "", modifier: Modifier = Modifier, size: Dp = 46.dp) {
    val dark = soft.isDark
    val ext = remember(name) { fileExtension(name) }
    val label = ext.uppercase(Locale.US).take(4)
    // Photos without a preview take turns between two views, always the same one for a name.
    val lake = kind == FileKind.Photo && (name.hashCode() and 1) == 1
    PaperPicture("file-$kind-${if (kind == FileKind.Page) label else ""}-$lake-$dark", size, modifier) { face ->
        when (kind) {
            FileKind.Photo -> if (lake) {
                view(SoftSkin.Mist, 220f, Color.White, Offset(336f, 150f), 14f)
            } else {
                view(SoftSkin.Sage, 250f, Color(0xFFF2C14E), Offset(290f, 166f), 20f)
            }
            FileKind.Video -> {
                view(SoftSkin.Paper, 224f, Color(0xFFF0884A), Offset(320f, 190f), 34f)
                dot(32f, 32f, 12.5f, Color.Black, 0.5f)
                fill("M28.5 26v12l10-6z", Color.White)
            }
            FileKind.Page -> page(pageStyleOf(ext), label, dark, face)
            FileKind.Archive -> parcel()
            FileKind.App -> robot()
            FileKind.Program -> program()
            FileKind.Audio -> record()
            FileKind.Folder -> folder()
        }
    }
}

/** A small view of one of the landscapes, always by day, as a photo would show it. */
private fun DrawScope.view(skin: SoftSkin, left: Float, sun: Color, at: Offset, r: Float) =
    rounded(1f, 1f, 62f, 62f, 15f) {
        scale(62f / 160f, Offset.Zero) {
            translate(1.6f - left, 2.6f - 120f) {
                stillScene(SceneColors(skin, false, sun, Color.White), at, r, sun)
            }
        }
    }

private fun DrawScope.page(style: PageStyle, label: String, dark: Boolean, face: Typeface?) {
    val hue = style.hue
    translate(1.5f, 2f) {
        fill("M15 6h26l11 11v39a4 4 0 0 1-4 4H15a4 4 0 0 1-4-4V10a4 4 0 0 1 4-4z", Color.Black, 0.12f)
    }
    val sheet = "M15 5h26l11 11v39a4 4 0 0 1-4 4H15a4 4 0 0 1-4-4V9a4 4 0 0 1 4-4z"
    fill(sheet, if (dark) Color(0xFFF1ECE0) else Color.White)
    line(sheet, Color.Black, 1f, 0.16f)
    val fold = "M41 5v8a3 3 0 0 0 3 3h8z"
    fill(fold, mix(hue, Color.White, 0.6f))
    line(fold, Color.Black, 1f, 0.12f)
    fun rows(data: String) = line(data, Color.Black, 2.2f, 0.2f)
    when (style) {
        PageStyle.Pdf -> {
            rows("M17 14h16M17 21h28M17 27h28")
            line("M18 38v-4M24 38v-7M30 38v-5M36 38v-9", hue, 3.5f, 0.55f, androidx.compose.ui.graphics.StrokeCap.Butt)
        }
        PageStyle.Table -> {
            line("M17 14h14", Color.Black, 2.2f, 0.2f)
            for (row in 0 until 3) for (col in 0 until 3) {
                box(17f + col * 9.6f, 20f + row * 6.6f, 8.4f, 5.2f, 1f, hue, if (row == 0) 0.6f else 0.22f)
            }
        }
        PageStyle.Slides -> {
            box(17f, 20f, 28f, 18f, 2f, hue, 0.24f)
            line("M17 14h16", Color.Black, 2.2f, 0.2f)
            dot(26f, 29f, 5f, hue, 0.7f)
            line("M35 26h6M35 31h4", hue, 2.2f, 0.7f)
        }
        PageStyle.Code -> {
            line("M22 18l-5 5 5 5M30 28l5-5-5-5", hue, 2.6f, 0.75f)
            rows("M17 35h22")
        }
        else -> rows("M17 14h16M17 21h28M17 27h24M17 33h28")
    }
    if (label.isNotEmpty()) {
        box(7f, 43f, label.length * 7.2f + 8f, 13f, 4f, hue)
        stamp(label, 11f + label.length * 3.6f, 52.6f, 9.5f, Color.White, face)
    }
}

private fun DrawScope.parcel() {
    translate(1f, 2f) { fill("M8 22L32 11L56 22V48L32 60L8 48Z", Color.Black, 0.12f) }
    fill("M8 21L32 10L56 21L32 32Z", Color(0xFFE3C79C))
    fill("M8 21L32 32V59L8 47Z", Color(0xFFD0AC78))
    fill("M56 21L32 32V59L56 47Z", Color(0xFFB88F5A))
    fill("M18 16.5L42 27.5V54.5L46 52.5V25.5L22 14.6Z", Hues.azure, 0.85f)
    line("M8 21L32 32L56 21M32 32V59", Color.White, 1f, 0.4f)
}

private fun DrawScope.robot() {
    box(7f, 8.5f, 50f, 50f, 14f, Color.Black, 0.12f)
    box(7f, 6f, 50f, 50f, 14f, Hues.pine)
    fill("M7 38Q26 26 40 36T57 32V42a14 14 0 0 1-14 14H21A14 14 0 0 1 7 42Z", Color.White, 0.18f)
    fill("M20 38a12 12 0 0 1 24 0z", Color.White)
    line("M20 38a12 12 0 0 1 24 0zM23.5 23l3.5 5M40.5 23L37 28", Color.White, 2.2f)
    dot(27f, 33.5f, 1.6f, Hues.pine)
    dot(37f, 33.5f, 1.6f, Hues.pine)
}

private fun DrawScope.program() {
    box(6f, 12f, 52f, 42f, 7f, Color.Black, 0.12f)
    box(6f, 9f, 52f, 42f, 7f, Color.White)
    fill("M6 19V16a7 7 0 0 1 7-7H51a7 7 0 0 1 7 7V19Z", Hues.azure)
    box(6f, 9f, 52f, 42f, 7f, Color.Black, 0.16f, stroke = 1f)
    line("M32 25v13M26 33l6 6 6-6M22 44h20", Hues.azure, 3f)
}

private fun DrawScope.record() {
    dot(40f, 33f, 20f, Color(0xFF1C1B19))
    drawCircle(Color.White, 14f, Offset(40f, 33f), 0.14f, androidx.compose.ui.graphics.drawscope.Stroke(1f))
    dot(40f, 33f, 6.5f, Hues.rose)
    dot(40f, 33f, 1.5f, Color.White)
    box(6f, 11f, 42f, 44f, 6f, mix(Hues.rose, Color.White, 0.55f))
    fill("M6 41Q20 28 32 38T48 34V49a6 6 0 0 1-6 6H12a6 6 0 0 1-6-6Z", Hues.rose)
    line("M23 40V24l12-3v15", Color.White, 2.8f)
    dot(20f, 40f, 3.8f, Color.White)
    dot(32f, 36.5f, 3.8f, Color.White)
}

private fun DrawScope.folder() {
    fill(
        "M8 16a5 5 0 0 1 5-5h11l5 6h22a5 5 0 0 1 5 5v28a5 5 0 0 1-5 5H13a5 5 0 0 1-5-5z",
        mix(Hues.ochre, Color.White, 0.18f),
    )
    rotate(-4f, Offset(32f, 26f)) { box(15f, 14f, 33f, 26f, 3f, Color.White) }
    rotate(3f, Offset(34f, 30f)) { box(17f, 18f, 33f, 26f, 3f, Color(0xFFF2ECE0)) }
    fill(
        "M6 29a4 4 0 0 1 4-4.5H54A4 4 0 0 1 58 29L55.5 50.5a5 5 0 0 1-5 4.5H13.5a5 5 0 0 1-5-4.5Z",
        mix(Hues.ochre, Color.White, 0.45f),
    )
    line("M7 28.5H57", Color.White, 1f, 0.6f)
}

// ---------------------------------------------------------------- ways to connect

enum class ConnectWay { ScanQr, WebLink, Hotspot, Code, Room }

@Composable
fun WayPicture(way: ConnectWay, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val s = soft
    val accent = s.accent
    val dark = s.isDark
    PaperPicture("way-$way-${accent.value}-$dark", size, modifier) { face -> way(way, accent, dark, face) }
}

private fun DrawScope.way(way: ConnectWay, accent: Color, dark: Boolean, face: Typeface?) {
    val paper = if (dark) Color(0xFFF1ECE0) else Color.White
    val ink = Color(0xFF1C1B19)
    val mast = Color(if (dark) 0xFFB4B1A9 else 0xFF3A3835)
    when (way) {
        ConnectWay.ScanQr -> {
            box(13f, 13f, 38f, 38f, 5f, paper)
            box(13f, 13f, 38f, 38f, 5f, Color.Black, 0.15f, stroke = 1f)
            fill("M18 18h10v10H18zM36 18h10v10H36zM18 36h10v10H18z", ink)
            fill("M21 21h4v4h-4zM39 21h4v4h-4zM21 39h4v4h-4z", paper)
            fill("M34 34h5v5h-5zM42 34h4v4h-4zM35 42h4v4h-4zM41 41h5v5h-5zM31 20h3v5h-3zM31 29h3v3h-3z", ink)
            line(
                "M6 17V11a5 5 0 0 1 5-5h6M47 6h6a5 5 0 0 1 5 5v6M58 47v6a5 5 0 0 1-5 5h-6M17 58h-6a5 5 0 0 1-5-5v-6",
                accent,
                3.4f,
            )
        }
        ConnectWay.WebLink -> {
            dot(31.5f, 35f, 23f, Color.Black, 0.12f)
            dot(30f, 33f, 23f, mix(Hues.azure, Color.White, 0.55f))
            val globe = androidx.compose.ui.graphics.Path().apply {
                addOval(androidx.compose.ui.geometry.Rect(Offset(30f, 33f), 23f))
            }
            clipPath(globe) {
                fill(
                    "M8 22Q22 14 27 24T20 38Q12 40 6 34ZM34 10Q50 14 54 26Q44 34 38 26T34 10ZM28 44Q38 36 48 44L40 60H28Z",
                    mix(Hues.pine, Color.White, 0.25f),
                )
                fill("M36 6Q62 30 34 60H60V6Z", Color.Black, 0.12f)
            }
            plane(47f, 17f, 0.27f, 0f, accent, dark)
        }
        ConnectWay.Hotspot -> {
            fill("M8 56Q24 40 34 48T58 46V54a5 5 0 0 1-5 5H12Z", mix(Hues.ochre, Color.White, 0.45f))
            line("M27 52L31 24h2l4 28", mast, 2.8f)
            line("M28.5 43h7M30 34h4", mast, 2.4f)
            dot(32f, 20f, 4.5f, accent)
            line(
                "M22 28a13 13 0 0 1 0-16M42 28a13 13 0 0 0 0-16M15 33a21 21 0 0 1 0-26M49 33a21 21 0 0 0 0-26",
                accent,
                2.8f,
                0.7f,
            )
        }
        ConnectWay.Code -> rotate(-10f, Offset(32f, 32f)) {
            val ticket = "M9 21a4 4 0 0 1 4-4H51a4 4 0 0 1 4 4v6a5 5 0 0 0 0 10v6a4 4 0 0 1-4 4H13" +
                "a4 4 0 0 1-4-4V37a5 5 0 0 0 0-10z"
            translate(1f, 2f) { fill(ticket, Color.Black, 0.12f) }
            fill(ticket, if (dark) accent else mix(accent, Color.White, 0.12f))
            line("M44 19v26", Color.White, 1.5f, 0.7f, dash = PathEffect.dashPathEffect(floatArrayOf(2f, 3f)))
            stamp("748", 27.5f, 36.5f, 12.5f, if (dark) ink else Color.White, face)
        }
        ConnectWay.Room -> {
            // A table with devices around it.
            drawOval(Color.Black, Offset(9f, 26f), Size(46f, 28f), 0.12f)
            drawOval(mix(Hues.ochre, Color.White, 0.55f), Offset(9f, 23f), Size(46f, 28f))
            drawOval(mix(Hues.ochre, Color.White, 0.72f), Offset(15f, 26f), Size(34f, 19f))
            translate(18f, 2f) { scale(0.44f, Offset.Zero) { device(DeviceKind.Laptop, Hues.azure, dark) } }
            translate(-1f, 22f) { scale(0.5f, Offset.Zero) { device(DeviceKind.Phone, Hues.pine, dark) } }
            translate(34f, 24f) { scale(0.5f, Offset.Zero) { device(DeviceKind.IPhone, accent, dark) } }
        }
    }
}

// ---------------------------------------------------------------- landscapes that stand still

/** A landscape as a still picture, cut from the scene: for the theme choices and small headers. */
@Composable
internal fun StillLandscape(
    colors: SceneColors,
    modifier: Modifier = Modifier,
    left: Float = 196f,
    top: Float = 96f,
    width: Float = 180f,
) {
    Spacer(
        modifier
            .fillMaxSize()
            .drawWithCache {
                val bitmap = PaperCache.get(
                    "scene-${colors.key}-$left-$top-$width",
                    size.width.toInt(),
                    size.height.toInt(),
                    this,
                ) {
                    // A wide frame shows more of the land to its left instead of coming closer.
                    val shown = maxOf(width, size.width / size.height * 158f).coerceAtMost(SCENE_WIDTH)
                    val from = if (shown > width) (left + width - shown).coerceAtLeast(0f) else left
                    scale(size.width / shown, Offset.Zero) {
                        translate(-from, -top) { stillScene(colors) }
                    }
                }
                onDrawBehind {
                    drawImage(bitmap, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                }
            },
    )
}
