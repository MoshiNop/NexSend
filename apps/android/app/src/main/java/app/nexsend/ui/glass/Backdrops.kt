package app.nexsend.ui.glass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntSize
import app.nexsend.R
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.clear
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

val LocalBackdrop = staticCompositionLocalOf<Backdrop> { emptyBackdrop() }
val LocalBackdropLayer = staticCompositionLocalOf<LayerBackdrop?> { null }
val LocalOverlayBackdrop = staticCompositionLocalOf<Backdrop> { emptyBackdrop() }

@Composable
fun GlassLayer(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
    above: @Composable BoxScope.() -> Unit,
) {
    val below = LocalBackdrop.current
    val layer = rememberLayerBackdrop()
    val combined = rememberCombinedBackdrop(below, layer)
    Box(modifier) {
        Box(Modifier.matchParentSize().layerBackdrop(layer), content = content)
        CompositionLocalProvider(LocalBackdrop provides combined) {
            Box(Modifier.matchParentSize(), content = above)
        }
    }
}

@Immutable
data class AuroraMood(
    val tint: Color = Color.Unspecified,
    val shiftX: Float = 0f,
    val shiftY: Float = 0f,
    val warmth: Float = 0f,
    val bloomScale: Float = 1f,
)

object AuroraMoods {
    val Home = AuroraMood()
    val Files = AuroraMood(tint = Candy.Grape, shiftX = 0.08f, shiftY = -0.05f, bloomScale = 1.05f)
    val Transfer = AuroraMood(tint = Candy.Sky, shiftX = -0.08f, shiftY = 0.05f, bloomScale = 1.04f)
    val Connect = AuroraMood(tint = Candy.Mint, shiftX = 0.06f, shiftY = 0.08f, bloomScale = 1.02f)
    val Settings = AuroraMood(tint = Candy.InkBlue, shiftX = -0.05f, shiftY = -0.06f, bloomScale = 0.96f)
    val Reader = AuroraMood(warmth = 0.25f, bloomScale = 0.85f)
}

@Composable
fun Aurora(
    mood: AuroraMood = AuroraMoods.Home,
    modifier: Modifier = Modifier,
) {
    val c = clear
    val wallpaper = GlassSettings.wallpaper
    val reduce = LocalMotionPolicy.current.reduceMotion

    if (c.isAmoled) {
        Box(modifier.fillMaxSize().background(Color.Black))
        return
    }

    if (wallpaper == Wallpaper.Liquid) {
        val res = if (c.isDark) R.drawable.wallpaper_liquid_dark else R.drawable.wallpaper_liquid_light
        Image(
            painter = painterResource(res),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.fillMaxSize(),
        )
        return
    }

    if (wallpaper == Wallpaper.Custom) {
        val ctx = LocalContext.current
        val uriString = GlassSettings.customWallpaperUri
        val customBitmap by produceState<ImageBitmap?>(initialValue = null, uriString) {
            value = withContext(Dispatchers.IO) {
                uriString?.let { loadSampledWallpaper(ctx, Uri.parse(it)) }
            }
        }
        if (customBitmap != null) {
            Image(
                bitmap = customBitmap!!,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = modifier.fillMaxSize(),
            )
            return
        }
    }

    val animMoodTint by animateColorAsState(
        targetValue = if (mood.tint == Color.Unspecified) Color.Transparent else mood.tint,
        animationSpec = if (reduce) tween(1) else tween(700),
        label = "auroraMoodTint",
    )

    val shiftAnim = remember { Animatable(0f) }
    LaunchedEffect(mood, reduce) {
        if (!reduce) {
            shiftAnim.snapTo(0f)
            shiftAnim.animateTo(1f, tween(900, easing = Fluid.Ease))
        }
    }

    val bmp = remember(c.wall, c.blooms, mood, animMoodTint, c.isDark) {
        buildAuroraBitmap(c.wall, c.blooms, mood, animMoodTint)
    }

    Box(
        modifier
            .fillMaxSize()
            .drawBehind {
                val img = bmp.asImageBitmap()
                drawImage(
                    image = img,
                    dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),
                )
            },
    )
}

private fun buildAuroraBitmap(
    wall: List<Color>,
    blooms: List<Pair<Color, Float>>,
    mood: AuroraMood,
    moodTint: Color,
): Bitmap {
    val w = 135
    val h = 240
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)

    val gradientColors = wall.map { it.toArgb() }.toIntArray()
    val linearPaint = AndroidPaint().apply {
        isDither = true
        shader = android.graphics.LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            gradientColors,
            null,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), linearPaint)

    val centers = listOf(
        Offset(0.18f + mood.shiftX, 0.14f + mood.shiftY),
        Offset(0.84f + mood.shiftX, 0.28f + mood.shiftY),
        Offset(0.24f - mood.shiftX * 0.6f, 0.62f + mood.shiftY * 0.5f),
        Offset(0.76f + mood.shiftX * 0.4f, 0.80f - mood.shiftY),
        Offset(0.50f, 0.48f),
    )
    val radii = listOf(0.88f, 0.82f, 0.78f, 0.72f, 0.68f)

    blooms.forEachIndexed { idx, (color, alpha) ->
        val cPos = centers.getOrElse(idx) { Offset(0.5f, 0.5f) }
        val r = radii.getOrElse(idx) { 0.75f } * max(w, h) * mood.bloomScale
        val effectiveColor = if (moodTint != Color.Transparent && idx == 0) {
            androidx.compose.ui.graphics.lerp(color, moodTint, 0.34f)
        } else {
            color
        }
        val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cPos.x * w,
                cPos.y * h,
                r.coerceAtLeast(1f),
                intArrayOf(effectiveColor.copy(alpha = alpha).toArgb(), effectiveColor.copy(alpha = 0f).toArgb()),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cPos.x * w, cPos.y * h, r, paint)
    }

    if (mood.warmth > 0.01f) {
        val warmPaint = AndroidPaint().apply {
            color = Candy.Lemon.copy(alpha = 0.05f * mood.warmth).toArgb()
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), warmPaint)
    }

    return bitmap
}

private fun loadSampledWallpaper(context: Context, uri: Uri): ImageBitmap? =
    try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        val maxDim = max(opts.outWidth, opts.outHeight).coerceAtLeast(1)
        val sample = (maxDim / 1080).coerceAtLeast(1)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
        }
    } catch (_: Throwable) {
        null
    }

@Stable
class GlassOverlayHost {
    internal val entries = mutableStateListOf<OverlayEntry>()
    var size by mutableStateOf(IntSize.Zero)
        internal set

    val hasActiveOverlay: Boolean
        get() = entries.isNotEmpty()

    internal fun register(entry: OverlayEntry) {
        entries.removeAll { it.key === entry.key }
        entries.add(entry)
    }

    internal fun unregister(key: Any) {
        val entry = entries.firstOrNull { it.key === key } ?: return
        if (entry.animatesOut) {
            entry.leaving = true
        } else {
            entries.remove(entry)
        }
    }

    internal fun remove(key: Any) {
        entries.removeAll { it.key === key }
    }
}

internal class OverlayEntry(
    val key: Any,
    val animatesOut: Boolean,
    val content: @Composable BoxScope.() -> Unit,
) {
    var leaving by mutableStateOf(false)
}

@Stable
class OverlayPresence internal constructor(
    private val host: GlassOverlayHost,
    private val entry: OverlayEntry,
) {
    val leaving: Boolean get() = entry.leaving

    fun done() = host.remove(entry.key)
}

val LocalGlassOverlayHost = staticCompositionLocalOf<GlassOverlayHost?> { null }
val LocalOverlayPresence = staticCompositionLocalOf<OverlayPresence?> { null }
val LocalOverlayHost = LocalGlassOverlayHost

@Composable
fun GlassOverlay(
    animatesOut: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val host = LocalGlassOverlayHost.current
    if (host == null) {
        Box(Modifier.fillMaxSize(), content = content)
        return
    }
    val latestContent by rememberUpdatedState(content)
    val key = remember { Any() }
    DisposableEffect(host, key) {
        host.register(OverlayEntry(key, animatesOut) { latestContent() })
        onDispose { host.unregister(key) }
    }
}

@Composable
fun GlassOverlayLayer(
    host: GlassOverlayHost? = LocalGlassOverlayHost.current,
    backdrop: Backdrop = LocalOverlayBackdrop.current,
    modifier: Modifier = Modifier,
) {
    if (host == null) return
    val safeBackdrop = if (backdrop == emptyBackdrop()) LocalBackdrop.current else backdrop
    CompositionLocalProvider(LocalBackdrop provides safeBackdrop) {
        Box(
            modifier
                .fillMaxSize()
                .onGloballyPositioned { host.size = it.size },
        ) {
            host.entries.forEach { entry ->
                key(entry.key) {
                    val presence = remember(entry) { OverlayPresence(host, entry) }
                    CompositionLocalProvider(LocalOverlayPresence provides presence) {
                        Box(Modifier.matchParentSize()) {
                            entry.content(this)
                        }
                    }
                    // Consume pointers while animating out to prevent accidental double-triggers.
                    if (entry.leaving) {
                        Box(
                            Modifier
                                .matchParentSize()
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            awaitPointerEvent().changes.forEach { it.consume() }
                                        }
                                    }
                                },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun rememberOverlayAppear(
    enter: AnimationSpec<Float> = Fluid.rise(),
    exit: AnimationSpec<Float> = Fluid.sheetLeave(),
): Animatable<Float, AnimationVector1D> {
    val reduce = LocalMotionPolicy.current.reduceMotion
    val presence = LocalOverlayPresence.current
    val leaving = presence?.leaving == true
    val anim = remember { Animatable(0f) }

    LaunchedEffect(leaving, reduce) {
        if (!leaving) {
            if (reduce) anim.snapTo(1f)
            else anim.animateTo(1f, enter)
        } else {
            if (reduce) anim.snapTo(0f)
            else anim.animateTo(0f, exit)
            presence?.done()
        }
    }
    return anim
}

@Composable
fun rememberOverlayAppear(shown: Boolean): Float {
    val reduce = LocalMotionPolicy.current.reduceMotion
    val anim = remember { Animatable(0f) }
    LaunchedEffect(shown, reduce) {
        val target = if (shown) 1f else 0f
        if (reduce) anim.snapTo(target)
        else anim.animateTo(target, if (shown) Fluid.rise() else Fluid.dismiss())
    }
    return anim.value
}

@Composable
fun GlassStage(
    mood: AuroraMood = AuroraMoods.Home,
    modifier: Modifier = Modifier,
    overlayHost: GlassOverlayHost = remember { GlassOverlayHost() },
    overlayContent: @Composable BoxScope.() -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val wallBackdrop = rememberLayerBackdrop()
    CompositionLocalProvider(LocalGlassOverlayHost provides overlayHost) {
        Box(modifier.fillMaxSize()) {
            // Wallpaper sits in its own layer strictly beneath glass consumers so RenderNodes never cycle.
            Box(
                Modifier
                    .fillMaxSize()
                    .layerBackdrop(wallBackdrop),
            ) {
                Aurora(mood = mood)
            }
            CompositionLocalProvider(
                LocalBackdrop provides wallBackdrop,
                LocalBackdropLayer provides wallBackdrop,
            ) {
                Box(Modifier.fillMaxSize(), content = content)
            }
            CompositionLocalProvider(
                LocalBackdrop provides wallBackdrop,
                LocalOverlayBackdrop provides wallBackdrop,
            ) {
                overlayContent()
            }
        }
    }
}

fun Modifier.cachedOffscreen(active: Boolean): Modifier =
    if (active) graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen } else this
