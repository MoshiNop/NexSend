package app.nexsend.ui.glass

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.core.view.doOnPreDraw
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.ClearColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private const val SampleMinIntervalMs = 200L
private const val SampleMaxW = 16
private const val SampleMaxH = 8
private const val ContrastTarget = 4.2f
private const val ExtremeDarkL = 0.08f
private const val ExtremeLightL = 0.88f

private val WarmTintLightInk = Color(0xFF1E293B)
private val LightBackdropInk = Color(0xFF172033)
private val DarkBackdropInk = Color(0xFFF5F7FF)

data class GlassInk(
    val ink: Color,
    val muted: Color,
    val tint: Color,
    val active: Color,
    val pill: Color,
    val rim: Color,
    val isDark: Boolean,
    val luminance: Float,
)

fun interface InkSampleTrigger {
    fun requestResample()
}

private data class SampledTone(val lum: Float, val tint: Color)

private val NeutralTint = Color(0xFF8896B0)

@Composable
fun rememberGlassInk(
    clear: ClearColors,
    boundsRef: () -> Rect?,
    fallback: GlassLuminance = LocalGlassLuminance.current,
    onLuminance: (Float) -> Unit = {},
    register: (InkSampleTrigger) -> Unit = {},
): GlassInk {
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() }
    val enabled = GlassSettings.wallpaper == Wallpaper.Custom && activity != null

    var sampledTone by remember { mutableStateOf<SampledTone?>(null) }
    var bump by remember { mutableLongStateOf(0L) }
    val onLumState by rememberUpdatedState(onLuminance)
    val boundsState by rememberUpdatedState(boundsRef)

    DisposableEffect(register) {
        val trigger = InkSampleTrigger { bump = System.nanoTime() }
        register(trigger)
        onDispose {}
    }

    LaunchedEffect(enabled, bump, view) {
        if (!enabled) {
            sampledTone = null
            return@LaunchedEffect
        }
        val hostActivity = activity ?: return@LaunchedEffect
        val bounds = boundsState() ?: return@LaunchedEffect
        if (bounds.isEmpty) return@LaunchedEffect

        val window = hostActivity.window ?: return@LaunchedEffect
        val loc = IntArray(2).apply { view.getLocationInWindow(this) }
        val winRect = android.graphics.Rect(
            (bounds.left + loc[0]).roundToInt().coerceAtLeast(0),
            (bounds.top + loc[1]).roundToInt().coerceAtLeast(0),
            (bounds.right + loc[0]).roundToInt().coerceAtLeast(1),
            (bounds.bottom + loc[1]).roundToInt().coerceAtLeast(1),
        )
        if (winRect.width() <= 0 || winRect.height() <= 0) return@LaunchedEffect

        val result = sampleWindowRegion(window, winRect)
        if (result != null) {
            sampledTone = result
            onLumState(result.lum)
        }
    }

    val rawLum = sampledTone?.lum ?: fallback.brightness
    val smoothedLum by animateFloatAsStateOrImmediate(rawLum)

    val effectiveDark = smoothedLum < 0.42f
    val targetInk = when {
        sampledTone != null -> if (effectiveDark) DarkBackdropInk else LightBackdropInk
        effectiveDark -> DarkBackdropInk
        else -> clear.ink
    }
    val targetMuted = when {
        sampledTone != null -> targetInk.copy(alpha = 0.64f)
        effectiveDark -> DarkBackdropInk.copy(alpha = 0.64f)
        else -> clear.muted
    }
    val targetTint = if (sampledTone != null) {
        val bg = sampledTone!!.tint
        val mixBase = if (effectiveDark) Color(0xFF141830) else Color.White
        lerp(mixBase, bg, 0.25f).copy(alpha = if (effectiveDark) 0.26f else 0.22f)
    } else {
        GlassLuminance(smoothedLum).glassTintColor(clear)
    }

    val targetActive = when {
        effectiveDark -> Color(0xFF72BAFF)
        rawLum > ExtremeLightL -> WarmTintLightInk
        else -> Candy.InkBlue
    }
    val targetPill = when {
        effectiveDark -> Color.White.copy(alpha = 0.20f)
        rawLum < ExtremeDarkL -> Color.White.copy(alpha = 0.22f)
        else -> Color.White.copy(alpha = 0.80f)
    }
    val targetRim = when {
        effectiveDark -> Color.White.copy(alpha = 0.28f)
        else -> Color.White.copy(alpha = 0.72f)
    }

    val animInk by animateColorAsState(targetInk, tween(220), label = "ink")
    val animMuted by animateColorAsState(targetMuted, tween(220), label = "muted")
    val animTint by animateColorAsState(targetTint, tween(220), label = "tint")
    val animActive by animateColorAsState(targetActive, tween(220), label = "active")
    val animPill by animateColorAsState(targetPill, tween(220), label = "pill")
    val animRim by animateColorAsState(targetRim, tween(220), label = "rim")

    return GlassInk(
        ink = animInk,
        muted = animMuted,
        tint = animTint,
        active = animActive,
        pill = animPill,
        rim = animRim,
        isDark = effectiveDark,
        luminance = smoothedLum,
    )
}

@Composable
private fun animateFloatAsStateOrImmediate(target: Float): androidx.compose.runtime.State<Float> {
    val state = remember { mutableFloatStateOf(target) }
    LaunchedEffect(target) {
        state.floatValue = target
    }
    return state
}

fun Modifier.sampleInkBounds(onBounds: (Rect) -> Unit): Modifier =
    onGloballyPositioned { coords ->
        if (coords.isAttached) onBounds(coords.boundsInWindow())
    }

@Composable
fun ScrollSettledResampleEffect(isScrolling: Boolean, trigger: InkSampleTrigger?) {
    LaunchedEffect(isScrolling, trigger) {
        if (!isScrolling && trigger != null) {
            delay(SampleMinIntervalMs)
            trigger.requestResample()
        }
    }
}

private suspend fun sampleWindowRegion(window: android.view.Window, srcRect: android.graphics.Rect): SampledTone? {
    if (srcRect.width() <= 0 || srcRect.height() <= 0) return null
    val decor = window.decorView
    if (decor.width <= 0 || decor.height <= 0) return null
    val clamped = android.graphics.Rect(
        srcRect.left.coerceIn(0, decor.width - 1),
        srcRect.top.coerceIn(0, decor.height - 1),
        srcRect.right.coerceIn(1, decor.width),
        srcRect.bottom.coerceIn(1, decor.height),
    )
    if (clamped.width() <= 0 || clamped.height() <= 0) return null

    val bmp = Bitmap.createBitmap(SampleMaxW, SampleMaxH, Bitmap.Config.ARGB_8888)
    return suspendCancellableCoroutine { cont ->
        try {
            val handler = Handler(Looper.getMainLooper())
            PixelCopy.request(window, clamped, bmp, { copyResult ->
                if (!cont.isActive) {
                    bmp.recycle()
                    return@request
                }
                if (copyResult == PixelCopy.SUCCESS) {
                    val pixels = IntArray(SampleMaxW * SampleMaxH)
                    bmp.getPixels(pixels, 0, SampleMaxW, 0, 0, SampleMaxW, SampleMaxH)
                    var sumLum = 0.0
                    var sumR = 0L
                    var sumG = 0L
                    var sumB = 0L
                    for (px in pixels) {
                        val r = (px shr 16) and 0xFF
                        val g = (px shr 8) and 0xFF
                        val b = px and 0xFF
                        sumR += r
                        sumG += g
                        sumB += b
                        sumLum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
                    }
                    val count = pixels.size.coerceAtLeast(1)
                    val avgLum = (sumLum / count).toFloat().coerceIn(0f, 1f)
                    val avgColor = Color(
                        red = (sumR / count / 255f).coerceIn(0f, 1f),
                        green = (sumG / count / 255f).coerceIn(0f, 1f),
                        blue = (sumB / count / 255f).coerceIn(0f, 1f),
                        alpha = 1f,
                    )
                    bmp.recycle()
                    cont.resume(SampledTone(avgLum, avgColor))
                } else {
                    bmp.recycle()
                    cont.resume(null)
                }
            }, handler)
        } catch (_: Throwable) {
            bmp.recycle()
            if (cont.isActive) cont.resume(null)
        }
    }
}

fun View.onNextPreDraw(action: () -> Unit) {
    doOnPreDraw { action() }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun contrastRatio(l1: Float, l2: Float): Float {
    val hi = maxOf(l1, l2) + 0.05f
    val lo = minOf(l1, l2) + 0.05f
    return hi / lo
}

@Suppress("unused")
private fun meetsTargetContrast(bgLum: Float, inkLum: Float): Boolean =
    contrastRatio(bgLum, inkLum) >= ContrastTarget
