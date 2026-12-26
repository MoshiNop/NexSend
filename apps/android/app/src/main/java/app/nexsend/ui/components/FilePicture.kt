package app.nexsend.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nexsend.ui.art.FileCover
import app.nexsend.ui.art.FileKind
import app.nexsend.ui.art.fileKindOf
import app.nexsend.ui.art.rememberMotionStill
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** The longest side a preview is decoded at. */
private const val PREVIEW_PX = 192

private val previews = object : LruCache<String, ImageBitmap>(24 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap): Int =
        (value.asAndroidBitmap().allocationByteCount / 1024).coerceAtLeast(1)
}

/** Files that could not be read, so a list does not try them again on every scroll. */
private val unreadable = LruCache<String, Long>(256)
private const val RETRY_AFTER_MS = 30_000L

/** Decoding many files at once would take the time of the frames being drawn. */
private val decoding = Semaphore(3)

/**
 * A file as it looks: its own preview when the file can be read here, and the drawn cover of its
 * kind until then or otherwise.
 *
 * @param saved where the file is: a path on this phone or a `content://` address
 */
@Composable
fun FilePicture(
    name: String,
    modifier: Modifier = Modifier,
    saved: String? = null,
    category: String? = null,
    size: Dp = 46.dp,
    preview: ImageBitmap? = null,
) {
    val context = LocalContext.current
    val kind = remember(name, category) { fileKindOf(name, category) }
    val canPreview = !saved.isNullOrBlank() && kind in setOf(FileKind.Photo, FileKind.Video, FileKind.App)
    val key = if (canPreview) "$kind|$saved" else null
    var picture by remember(key, preview) { mutableStateOf(preview ?: key?.let(previews::get)) }
    val still = rememberMotionStill()
    // A preview that is already here is shown at once; one that is read later fades in.
    val shown = remember(key, preview) { Animatable(if (picture != null || still) 1f else 0f) }

    if (key != null && saved != null) {
        LaunchedEffect(key) {
            if (picture != null) return@LaunchedEffect
            val failedAt = unreadable.get(key)
            if (failedAt != null && System.currentTimeMillis() - failedAt < RETRY_AFTER_MS) return@LaunchedEffect
            val read = decoding.withPermit {
                withContext(Dispatchers.IO) { runCatching { readPreview(context, saved, kind) }.getOrNull() }
            }
            if (read == null) {
                unreadable.put(key, System.currentTimeMillis())
            } else {
                previews.put(key, read)
                picture = read
                if (shown.value < 1f) shown.animateTo(1f, tween(260))
            }
        }
    }

    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val now = picture
        if (now == null || shown.isRunning || shown.value < 1f) FileCover(name, category = category, size = size)
        if (now != null) {
            val shape = RoundedCornerShape(size * 0.28f)
            Image(
                bitmap = now,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(size - 2.dp)
                    .graphicsLayer { alpha = shown.value }
                    .clip(shape)
                    .border(1.dp, Color.Black.copy(alpha = 0.10f), shape),
            )
        }
    }
}

private fun readPreview(context: Context, saved: String, kind: FileKind): ImageBitmap? {
    if (saved.startsWith("content://")) {
        val uri = Uri.parse(saved)
        if (kind == FileKind.App) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(PREVIEW_PX, PREVIEW_PX), null) }
                .getOrNull()?.let { return it.ready() }
        }
        return when (kind) {
            FileKind.Photo -> decodePhoto(
                source = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        ImageDecoder.createSource(context.contentResolver, uri)
                    } else {
                        null
                    }
                },
                decode = { options ->
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                },
            )
            else -> videoFrame { it.setDataSource(context, uri) }
        }?.ready()
    }
    val file = File(saved)
    if (!file.isFile) return null
    return when (kind) {
        FileKind.Photo -> decodePhoto(
            source = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ImageDecoder.createSource(file) else null
            },
            decode = { options -> BitmapFactory.decodeFile(file.absolutePath, options) },
        )
        FileKind.Video -> videoFrame { it.setDataSource(file.absolutePath) }
        else -> appIcon(context, file)
    }?.ready()
}

/** Sent to the graphics chip now, away from the frame that will show it. */
private fun Bitmap.ready(): ImageBitmap {
    runCatching { prepareToDraw() }
    return asImageBitmap()
}

/** The decoder that turns a photo the right way up, or the older one where that is missing. */
private fun decodePhoto(source: () -> Any?, decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val from = source() as? ImageDecoder.Source
        if (from != null) {
            runCatching {
                ImageDecoder.decodeBitmap(from) { decoder, info, _ ->
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > PREVIEW_PX) decoder.setTargetSampleSize((longest / PREVIEW_PX).coerceAtLeast(1))
                    decoder.isMutableRequired = false
                }
            }.getOrNull()?.let { return it }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PREVIEW_PX) sample *= 2
    return decode(BitmapFactory.Options().apply { inSampleSize = sample })
}

private fun videoFrame(open: (MediaMetadataRetriever) -> Unit): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        open(retriever)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, PREVIEW_PX, PREVIEW_PX)
        } else {
            retriever.getFrameAtTime(0L)
        }
    } finally {
        runCatching { retriever.release() }
    }
}

private fun appIcon(context: Context, file: File): Bitmap? {
    @Suppress("DEPRECATION")
    val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)?.applicationInfo ?: return null
    info.sourceDir = file.absolutePath
    info.publicSourceDir = file.absolutePath
    val icon = info.loadIcon(context.packageManager) ?: return null
    val w = icon.intrinsicWidth.coerceIn(48, PREVIEW_PX)
    val h = icon.intrinsicHeight.coerceIn(48, PREVIEW_PX)
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
        icon.setBounds(0, 0, w, h)
        icon.draw(Canvas(it))
    }
}
