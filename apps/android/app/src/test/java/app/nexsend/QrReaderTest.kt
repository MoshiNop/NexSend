package app.nexsend

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.camera.core.ImageProxy
import androidx.test.core.app.ApplicationProvider
import app.nexsend.ui.components.GrayImage
import app.nexsend.ui.components.QrEncoderIso18004
import app.nexsend.ui.components.QrReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Reads the codes this app and its companions show, as a camera would see them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class QrReaderTest {
    private val pairing = "nexsend://pair?ip=192.168.1.100&port=53319&id=0F3A9C1277B4E8D1&pk=" + "9f".repeat(32) +
        "&name=Pixel%208%20Pro&code=482910"
    private val webLink = "http://192.168.1.100:53320/s/k3Jd82"
    private val quickShare = "https://quickshare.google/qrcode#key=AAACLgkCAQYFBAMCAQ8ODQwLCgkIBwYFBAMCAQAAAAA"
    private val wifi = "WIFI:T:WPA;S:NexSend-1234;P:p4ssw0rd;;"

    /** What a camera at some angle and distance sees of a code on a screen. */
    private fun shot(
        text: String,
        side: Double = 420.0,
        degrees: Double = 0.0,
        tilt: Double = 0.0,
        blur: Double = 0.0,
        noise: Int = 0,
        dark: Int = 30,
        light: Int = 225,
        shade: Double = 0.0,
        mirrored: Boolean = false,
        w: Int = 1280,
        h: Int = 960,
        cx: Double = w * 0.5,
        cy: Double = h * 0.5,
        onto: GrayImage? = null,
    ): GrayImage {
        val m = QrEncoderIso18004.encodeQrMatrix(text)
        val n = m.size
        val out = onto?.pixels ?: ByteArray(w * h) { 110 }
        val a = Math.toRadians(degrees)
        val quiet = 4.0 / n
        val seed = Random(7)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0.0
            var inside = true
            for (k in 0 until 4) {
                val px = (x + 0.25 + 0.5 * (k and 1) - cx) / side
                val py = (y + 0.25 + 0.5 * (k shr 1) - cy) / side
                val rx = px * cos(a) + py * sin(a)
                val ry = -px * sin(a) + py * cos(a)
                val z = 1 + tilt * ry
                var u = rx / z + 0.5
                val v = ry / z + 0.5
                if (mirrored) u = 1 - u
                if (u < -quiet || v < -quiet || u >= 1 + quiet || v >= 1 + quiet) { inside = false; break }
                val on = u >= 0 && v >= 0 && u < 1 && v < 1 && m[(v * n).toInt()][(u * n).toInt()]
                sum += if (on) dark else light
            }
            if (inside) out[y * w + x] = (sum / 4).toInt().toByte()
        }
        var image = GrayImage(out, w, h)
        if (blur > 0) image = blurred(image, blur)
        if (noise > 0 || shade > 0) for (i in image.pixels.indices) {
            val v = (image.pixels[i].toInt() and 0xFF) * (1 - shade * (i % w) / w) + seed.nextGaussian() * noise
            image.pixels[i] = v.coerceIn(0.0, 255.0).toInt().toByte()
        }
        return image
    }

    private fun blurred(image: GrayImage, sigma: Double): GrayImage {
        val r = (sigma * 3).toInt() + 1
        val k = DoubleArray(2 * r + 1) { exp(-(it - r) * (it - r) / (2 * sigma * sigma)) }.let { a -> a.map { it / a.sum() } }
        fun pass(src: ByteArray, step: Int, at: (Int) -> Int, size: Int) = ByteArray(src.size) { i ->
            val p = at(i)
            var s = 0.0
            for (d in -r..r) s += k[d + r] * (src[i + (((p + d).coerceIn(0, size - 1)) - p) * step].toInt() and 0xFF)
            s.toInt().toByte()
        }
        val w = image.width
        val across = pass(image.pixels, 1, { it % w }, w)
        return GrayImage(pass(across, w, { it / w }, image.height), w, image.height)
    }

    /** The camera keeps sending pictures, so a code counts as read when one of the first four gives it. */
    private fun live(image: GrayImage): String? {
        val reader = QrReader()
        return (1..4).firstNotNullOfOrNull { reader.readFrame(image) }
    }

    private fun assertRead(name: String, make: (String) -> GrayImage) {
        for (text in listOf(pairing, webLink, quickShare, wifi)) {
            val image = make(text)
            assertEquals("$name, live", text, live(image))
            assertEquals("$name, photo", text, QrReader().readPhoto(image))
        }
    }

    @Test
    fun codesAreReadAtEverySizeAndAngle() {
        assertRead("straight") { shot(it) }
        assertRead("small") { shot(it, side = 150.0) }
        assertRead("large") { shot(it, side = 820.0) }
        assertRead("in a corner") { shot(it, side = 260.0, cx = 210.0, cy = 200.0) }
        assertRead("small camera picture") { shot(it, side = 260.0, w = 640, h = 480) }
        for (degrees in listOf(17.0, 45.0, 90.0, 180.0, 200.0, 270.0)) assertRead("turned $degrees") { shot(it, degrees = degrees) }
        assertRead("seen from the side") { shot(it, tilt = 0.15, degrees = 30.0) }
        assertRead("mirrored") { shot(it, mirrored = true) }
    }

    @Test
    fun codesAreReadInPoorPictures() {
        assertRead("blurred") { shot(it, blur = 2.0) }
        assertRead("grainy") { shot(it, noise = 45) }
        assertRead("faint") { shot(it, dark = 100, light = 140, noise = 4) }
        assertRead("half in the shade") { shot(it, shade = 0.7) }
        assertRead("light on dark") { shot(it, dark = 235, light = 25, degrees = 33.0) }
        assertRead("held badly") { shot(it, blur = 1.6, noise = 18, degrees = 12.0, tilt = 0.1) }
    }

    @Test
    fun oneOfTwoCodesInViewIsRead() {
        val both = shot(wifi, side = 300.0, cx = 900.0, onto = shot(webLink, side = 300.0, cx = 350.0))
        assertTrue(live(both) in listOf(webLink, wifi))
        assertTrue(QrReader().readPhoto(both) in listOf(webLink, wifi))
    }

    @Test
    fun pictureWithoutACodeGivesNothing() {
        val seed = Random(3)
        val noise = GrayImage(ByteArray(640 * 480) { seed.nextInt(256).toByte() }, 640, 480)
        assertNull(live(noise))
        assertNull(QrReader().readPhoto(noise))
        assertNull(QrReader().readPhoto(GrayImage(ByteArray(12), 4, 3)))
    }

    @Test
    fun cameraPicturesWithPaddedRowsAreRead() {
        val image = shot(pairing)
        val stride = image.width + 64
        val padded = ByteBuffer.allocateDirect(stride * image.height)
        for (y in 0 until image.height) {
            padded.position(y * stride)
            padded.put(image.pixels, y * image.width, image.width)
        }
        // A reader must not depend on where the last user of the buffer left it.
        padded.position(padded.capacity())
        val plane = fake<ImageProxy.PlaneProxy>("getRowStride" to stride, "getPixelStride" to 1, "getBuffer" to padded)
        val frame = fake<ImageProxy>("getWidth" to image.width, "getHeight" to image.height, "getPlanes" to arrayOf(plane))
        assertEquals(pairing, live(QrReader.grayOf(frame)))
    }

    private inline fun <reified T> fake(vararg answers: Pair<String, Any>): T {
        val known = answers.toMap()
        return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> known.getValue(method.name) } as T
    }

    @Test
    fun photosFromTheGalleryAreRead() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun saved(image: GrayImage, format: Bitmap.CompressFormat): Uri {
            val colors = IntArray(image.pixels.size) { val v = image.pixels[it].toInt() and 0xFF; (0xFF shl 24) or (v * 0x010101) }
            val file = File.createTempFile("code", ".img", app.cacheDir)
            val bitmap = Bitmap.createBitmap(colors, image.width, image.height, Bitmap.Config.ARGB_8888)
            file.outputStream().use { bitmap.compress(format, 85, it) }
            return Uri.fromFile(file)
        }
        assertEquals(pairing, QrReader.readPhoto(app, saved(shot(pairing), Bitmap.CompressFormat.PNG)))
        // A code that is a small part of a full photo.
        val photo = shot(pairing, side = 420.0, degrees = 8.0, noise = 10, w = 4000, h = 3000, cx = 2900.0, cy = 900.0)
        assertEquals(pairing, QrReader.readPhoto(app, saved(photo, Bitmap.CompressFormat.JPEG)))
        assertNull(QrReader.readPhoto(app, saved(GrayImage(ByteArray(800 * 600) { 90 }, 800, 600), Bitmap.CompressFormat.PNG)))
    }
}
