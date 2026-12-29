package app.nexsend.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.camera.core.ImageProxy
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.Result
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader
import kotlin.math.max

/** A gray picture: one byte for the brightness of each point, row by row. */
class GrayImage(val pixels: ByteArray, val width: Int, val height: Int) {

    /** Half the size, each point the mean of four. It also smooths the grid of a photographed screen. */
    fun halved(): GrayImage {
        val w = width / 2
        val h = height / 2
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            var top = 2 * y * width
            var bottom = top + width
            val row = y * w
            for (x in 0 until w) {
                val sum = (pixels[top].toInt() and 0xFF) + (pixels[top + 1].toInt() and 0xFF) +
                    (pixels[bottom].toInt() and 0xFF) + (pixels[bottom + 1].toInt() and 0xFF)
                out[row + x] = (sum shr 2).toByte()
                top += 2
                bottom += 2
            }
        }
        return GrayImage(out, w, h)
    }

    internal fun source(): LuminanceSource =
        PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false)
}

/**
 * Finds and reads QR codes in camera pictures and photos, on the device itself. Codes are read at
 * any rotation, mirrored, and light on dark. Not for use by several threads at once.
 */
class QrReader {
    private val single = QRCodeReader()
    private val several = QRCodeMultiReader()
    private var frames = 0

    /**
     * One picture of the running camera. Successive pictures are looked at in different ways, so
     * that each one is quick and a code that one way misses is found a moment later by another.
     */
    fun readFrame(image: GrayImage): String? {
        val turn = frames++ % 4
        return when (turn) {
            0, 2 -> readOne(image) ?: readOne(image.halved())
            1 -> readOne(image.halved(), inverted = true) ?: readOne(image, plain = true)
            else -> readAny(image) ?: readOne(image, inverted = true)
        }
    }

    /** A photo: there is time to try everything. */
    fun readPhoto(image: GrayImage): String? {
        val sizes = generateSequence(image) { it.halved() }
            .takeWhile { it === image || max(it.width, it.height) >= SMALLEST_SIDE }
            .toList()
        for (inverted in listOf(false, true)) {
            for (size in sizes.asReversed()) {
                readOne(size, inverted)?.let { return it }
                readOne(size, inverted, plain = true)?.let { return it }
                if (!inverted) readAny(size)?.let { return it }
            }
        }
        return null
    }

    private fun readOne(image: GrayImage, inverted: Boolean = false, plain: Boolean = false): String? =
        attempt(image) { single.decode(bitmapOf(image, inverted, plain), HINTS).usableText() }

    /** For a picture with more than one code in it, which the plain search takes for one. */
    private fun readAny(image: GrayImage): String? =
        attempt(image) {
            several.decodeMultiple(bitmapOf(image, inverted = false, plain = false), HINTS)
                .firstNotNullOfOrNull { it.usableText() }
        }

    private fun bitmapOf(image: GrayImage, inverted: Boolean, plain: Boolean): BinaryBitmap {
        val source = if (inverted) image.source().invert() else image.source()
        return BinaryBitmap(if (plain) GlobalHistogramBinarizer(source) else HybridBinarizer(source))
    }

    private inline fun attempt(image: GrayImage, read: () -> String?): String? {
        if (image.width < SMALLEST_CODE || image.height < SMALLEST_CODE) return null
        return try {
            read()
        } catch (_: ReaderException) {
            null
        } catch (_: RuntimeException) {
            // A damaged code can lead the decoder outside its tables. It is a code not read.
            null
        }
    }

    private fun Result.usableText(): String? = text?.trim()?.takeIf(String::isNotEmpty)

    companion object {
        private val HINTS = mapOf(DecodeHintType.TRY_HARDER to true)
        private const val SMALLEST_CODE = 21
        private const val SMALLEST_SIDE = 480
        private const val LARGEST_PHOTO_SIDE = 4096

        /** The brightness of a camera picture. Its other parts, the colors, are not needed. */
        fun grayOf(frame: ImageProxy): GrayImage {
            val plane = frame.planes[0]
            val buffer = plane.buffer.duplicate().apply { rewind() }
            val width = frame.width
            val height = frame.height
            val out = ByteArray(width * height)
            if (plane.pixelStride == 1) {
                for (y in 0 until height) {
                    buffer.position(y * plane.rowStride)
                    buffer.get(out, y * width, width)
                }
            } else {
                for (y in 0 until height) for (x in 0 until width) {
                    out[y * width + x] = buffer.get(y * plane.rowStride + x * plane.pixelStride)
                }
            }
            return GrayImage(out, width, height)
        }

        fun grayOf(bitmap: Bitmap): GrayImage {
            val width = bitmap.width
            val height = bitmap.height
            val out = ByteArray(width * height)
            val row = IntArray(width)
            for (y in 0 until height) {
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
                for (x in 0 until width) {
                    val c = row[x]
                    // Transparent parts count as the white page they are usually shown on.
                    val alpha = c ushr 24
                    val gray = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                    out[y * width + x] = ((gray * alpha + 255 * (255 - alpha)) / 255).toByte()
                }
            }
            return GrayImage(out, width, height)
        }

        /** The text of a QR code in a photo, or null when there is none that can be read. */
        fun readPhoto(context: Context, uri: Uri): String? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > LARGEST_PHOTO_SIDE) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = context.contentResolver.openInputStream(uri)
                ?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return null
            val gray = grayOf(bitmap)
            bitmap.recycle()
            return QrReader().readPhoto(gray)
        }
    }
}
