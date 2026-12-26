package app.nexsend.ui.art

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.util.LruCache
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.res.ResourcesCompat
import app.nexsend.R
import kotlin.math.max

/*
 * The tools the app's pictures are drawn with: outlines, sheets of cut paper with a soft edge
 * shadow, the paper plane, and a cache that keeps each finished small picture as a bitmap.
 * Nothing here is an image file, so every picture takes its colors from the theme.
 */

/** A mix of two colors, channel by channel. */
internal fun mix(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = 1f,
)

/** Outlines written as SVG path data, parsed once. Main thread only. */
internal object PaperPaths {
    private val parsed = HashMap<String, Path>()
    fun of(data: String): Path = parsed.getOrPut(data) { PathParser().parsePathString(data).toPath() }
}

internal fun DrawScope.fill(data: String, color: Color, alpha: Float = 1f) =
    drawPath(PaperPaths.of(data), color, alpha)

internal fun DrawScope.line(
    data: String,
    color: Color,
    width: Float,
    alpha: Float = 1f,
    cap: StrokeCap = StrokeCap.Round,
    dash: PathEffect? = null,
) = drawPath(
    PaperPaths.of(data),
    color,
    alpha,
    Stroke(width = width, cap = cap, join = StrokeJoin.Round, pathEffect = dash),
)

internal fun DrawScope.box(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    r: Float,
    color: Color,
    alpha: Float = 1f,
    stroke: Float? = null,
) = drawRoundRect(
    color = color,
    topLeft = Offset(x, y),
    size = Size(w, h),
    cornerRadius = CornerRadius(r),
    alpha = alpha,
    style = if (stroke == null) androidx.compose.ui.graphics.drawscope.Fill else Stroke(stroke),
)

internal fun DrawScope.dot(x: Float, y: Float, r: Float, color: Color, alpha: Float = 1f) =
    drawCircle(color, r, Offset(x, y), alpha)

/** The soft shadow an object stands on. */
internal fun DrawScope.ground(x: Float, w: Float, y: Float, dark: Boolean) =
    drawOval(Color.Black, Offset(x - w, y - 2.6f), Size(w * 2, 5.2f), if (dark) 0.4f else 0.14f)

/** Short capital text inside a picture, in the app's mono face. */
internal fun DrawScope.stamp(text: String, x: Float, y: Float, size: Float, color: Color, face: Typeface?) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        textAlign = Paint.Align.CENTER
        typeface = face
        this.color = color.toArgb()
        runCatching { fontVariationSettings = "'wght' 600" }
    }
    drawContext.canvas.nativeCanvas.drawText(text, x, y, paint)
}

/** The mono face for text inside pictures, loaded once. */
internal object PaperType {
    @Volatile private var face: Typeface? = null
    fun mono(context: Context): Typeface? = face
        ?: runCatching { ResourcesCompat.getFont(context.applicationContext, R.font.geist_mono) }
            .getOrNull()
            ?.also { face = it }
}

/** The outline of a hill or a ridge, filled down to well below the picture. */
internal class Ridge(points: List<Offset>, smooth: Boolean) {
    /** The upper edge alone, for the light that catches it. */
    val edge = Path()
    val body = Path()
    val top: Float = points.minOf { it.y }

    init {
        val p = wide(points)
        for (path in listOf(edge, body)) {
            path.moveTo(p[0].x, p[0].y)
            for (i in 0 until p.size - 1) {
                val b = p[i + 1]
                if (smooth) {
                    val a = p[i]
                    val before = p.getOrElse(i - 1) { a }
                    val after = p.getOrElse(i + 2) { b }
                    path.cubicTo(
                        a.x + (b.x - before.x) / 6, a.y + (b.y - before.y) / 6,
                        b.x - (after.x - a.x) / 6, b.y - (after.y - a.y) / 6,
                        b.x, b.y,
                    )
                } else {
                    path.lineTo(b.x, b.y)
                }
            }
        }
        body.lineTo(p.last().x, FLOOR)
        body.lineTo(p.first().x, FLOOR)
        body.close()
    }

    /** The land goes on past both sides, mirrored, so it can slide without showing an end. */
    private fun wide(p: List<Offset>): List<Offset> {
        // As many points as it takes to pass the margin, however far apart they are.
        val first = p.filter { it.x > 0f }
        val left = first.take(first.count { it.x <= MARGIN } + 1).reversed().map { Offset(-it.x, it.y) }
        val last = p.filter { it.x < SCENE_WIDTH }
        val right = last.takeLast(last.count { it.x >= SCENE_WIDTH - MARGIN } + 1)
            .reversed().map { Offset(2 * SCENE_WIDTH - it.x, it.y) }
        return left + p + right
    }

    companion object {
        const val FLOOR = 520f
        /** How far the land is drawn past each side. */
        const val MARGIN = 64f
    }
}

/** The width every landscape is drawn on. Heights use the same units. */
internal const val SCENE_WIDTH = 412f

/**
 * One sheet of paper: a soft edge shadow on what lies behind it, the sheet itself with its shaded
 * side, and a light upper edge.
 */
internal fun DrawScope.sheet(
    ridge: Ridge,
    color: Color,
    dark: Boolean,
    from: Float = 190f,
    to: Color = mix(color, if (dark) Color.Black else Color.White, 0.18f),
    shade: (DrawScope.() -> Unit)? = null,
) {
    val shadows = if (dark) DARK_EDGE else LIGHT_EDGE
    for ((dy, alpha) in shadows) translate(top = dy) { drawPath(ridge.body, Color.Black, alpha) }
    drawPath(ridge.body, Brush.verticalGradient(listOf(color, to), startY = from, endY = from + 130f))
    if (shade != null) clipPath(ridge.body) { shade() }
    drawPath(ridge.edge, Color.White, if (dark) 0.1f else 0.5f, Stroke(1.2f))
}

private val LIGHT_EDGE = listOf(-9f to 0.035f, -5f to 0.05f, -2f to 0.07f)
private val DARK_EDGE = listOf(-9f to 0.16f, -5f to 0.2f, -2f to 0.22f)

/** A folded fir: three tiers, lit from the left. */
internal fun DrawScope.fir(x: Float, y: Float, h: Float, color: Color, dark: Boolean) {
    val w = h * 0.42f
    drawRect(mix(color, Color(0xFF3A2A1A), 0.6f), Offset(x - 1.5f, y), Size(3f, h * 0.16f))
    val lit = mix(color, Color.White, if (dark) 0.06f else 0.16f)
    val shaded = mix(color, Color.Black, 0.2f)
    for (i in 0 until 3) {
        val tip = y - h * (0.32f + i * 0.24f) - h * 0.12f
        val base = y - h * i * 0.24f
        val half = w * (1 - i * 0.24f) / 1.3f
        for ((side, c) in listOf(-half to lit, half to shaded)) {
            val tier = Path().apply {
                moveTo(x, tip)
                lineTo(x + side, base)
                lineTo(x, base)
                close()
            }
            drawPath(tier, c)
        }
    }
}

/** Half the width of the plane, in its own units. */
internal const val PLANE_REACH = 50f

/** The paper plane, nose to the upper right, centered on zero and 100 units wide. */
internal fun DrawScope.planeShape(accent: Color, dark: Boolean) {
    fill("M50-48L-50-6L-16 9Z", if (dark) Color(0xFFF2ECE0) else Color.White)
    fill("M50-48L-16 9L-10 46Z", mix(accent, Color.Black, 0.22f))
    fill("M50-48L-10 46L4 16Z", accent)
    fill("M50-48L4 16L30 30Z", if (dark) Color(0xFFD8D0C2) else Color(0xFFEFE8DC))
    line("M50-48L-50-6L-16 9M50-48L4 16L30 30Z", Color.Black, 1f, 0.12f)
}

/** The plane at a place, a size and an angle. */
internal fun DrawScope.plane(x: Float, y: Float, size: Float, angle: Float, accent: Color, dark: Boolean) =
    withTransform({
        translate(x, y)
        rotate(angle, Offset.Zero)
        scale(size, size, Offset.Zero)
    }) { planeShape(accent, dark) }

/**
 * The small pictures, each kept as a bitmap once it is drawn. A list of fifty files then costs one
 * drawing per kind, and scrolling it costs none. The key names everything the picture depends on.
 */
internal object PaperCache {
    private const val MAX_KB = 12 * 1024
    private val kept = object : LruCache<String, ImageBitmap>(MAX_KB) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = max(1, value.width * value.height * 4 / 1024)
    }

    fun get(key: String, width: Int, height: Int, density: Density, draw: DrawScope.() -> Unit): ImageBitmap {
        val full = "$key@${width}x$height"
        kept.get(full)?.let { return it }
        val bitmap = ImageBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1))
        CanvasDrawScope().draw(
            density,
            LayoutDirection.Ltr,
            Canvas(bitmap),
            Size(bitmap.width.toFloat(), bitmap.height.toFloat()),
            draw,
        )
        // Sent to the graphics chip ahead of the frame that shows it.
        runCatching { bitmap.asAndroidBitmap().prepareToDraw() }
        kept.put(full, bitmap)
        return bitmap
    }

    fun clear() = kept.evictAll()
}

/** The side of the square that small pictures are drawn on. */
internal const val PICTURE_SIDE = 64f

/** One small picture, drawn on a square of 64 units. It is decoration: the text beside it speaks. */
@Composable
internal fun PaperPicture(
    key: String,
    size: Dp,
    modifier: Modifier = Modifier,
    draw: DrawScope.(Typeface?) -> Unit,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val px = with(density) { size.roundToPx() }
    val bitmap = remember(key, px) {
        val face = PaperType.mono(context)
        PaperCache.get(key, px, px, density) {
            scale(px / PICTURE_SIDE, Offset.Zero) { draw(face) }
        }
    }
    Spacer(
        modifier
            .size(size)
            .drawBehind {
                drawImage(bitmap, dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()))
            },
    )
}

/** Clips to a rounded square of the picture. */
internal inline fun DrawScope.rounded(x: Float, y: Float, w: Float, h: Float, r: Float, block: DrawScope.() -> Unit) {
    val shape = Path().apply {
        addRoundRect(androidx.compose.ui.geometry.RoundRect(Rect(x, y, x + w, y + h), CornerRadius(r)))
    }
    clipPath(shape) { block() }
}
