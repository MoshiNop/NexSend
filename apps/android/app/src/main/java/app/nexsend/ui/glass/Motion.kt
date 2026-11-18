package app.nexsend.ui.glass

import android.app.ActivityManager
import android.content.Context
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.abs

enum class EaseCurve(val label: String) {
    Drawer("Drawer"),
    Standard("Standard"),
    Emphasized("Emphasized"),
    EaseInOut("Ease in-out"),
    Linear("Linear"),
}

@Immutable
data class MotionStyle(
    val name: String,
    val subtitle: String,
    val dampingRatio: Float,
    val stiffness: Float,
    val durationScale: Float,
    val pressedScale: Float,
    val ease: EaseCurve = EaseCurve.Drawer,
) {
    val spring: SpringSpec<Float>
        get() = spring(dampingRatio = dampingRatio, stiffness = stiffness)

    val springOffset: SpringSpec<Offset>
        get() = spring(
            dampingRatio = dampingRatio,
            stiffness = stiffness,
            visibilityThreshold = Offset(0.5f, 0.5f),
        )

    fun ms(base: Int): Int = (base * durationScale).toInt().coerceAtLeast(1)

    companion object {
        val Calm = MotionStyle(
            name = "Calm",
            subtitle = "Gentle, no overshoot",
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
            durationScale = 1.15f,
            pressedScale = 0.985f,
        )
        val Normal = MotionStyle(
            name = "Balanced",
            subtitle = "Crisp settle, barely there",
            dampingRatio = 0.82f,
            stiffness = 460f,
            durationScale = 1.0f,
            pressedScale = 0.975f,
        )
        val Bouncy = MotionStyle(
            name = "Lively",
            subtitle = "Slight playful kick",
            dampingRatio = 0.65f,
            stiffness = 420f,
            durationScale = 1.0f,
            pressedScale = 0.965f,
        )
        val Jelly = MotionStyle(
            name = "Springy",
            subtitle = "Pronounced bounce",
            dampingRatio = 0.45f,
            stiffness = 340f,
            durationScale = 1.0f,
            pressedScale = 0.955f,
        )
        val Default = Bouncy
        val Presets = listOf(Calm, Normal, Bouncy, Jelly)
    }
}

object MotionSettings {
    private const val PREF_NAME = "nexsend_ui_prefs"
    private const val KEY_MOTION = "motion_preset"
    private const val KEY_DURATION_SCALE = "motion_duration_scale"
    private const val KEY_REDUCE_MOTION = "reduce_motion"

    var style by mutableStateOf(MotionStyle.Default)
    var durationScale by mutableStateOf(1f)
    var reduceMotionOverride by mutableStateOf(false)

    val isCustom: Boolean
        get() = abs(durationScale - 1f) > 0.02f

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.getString(KEY_MOTION, null)?.let { saved ->
            style = MotionStyle.Presets.firstOrNull { it.name.equals(saved, ignoreCase = true) } ?: MotionStyle.Default
        }
        durationScale = prefs.getFloat(KEY_DURATION_SCALE, 1f).coerceIn(0.4f, 2f)
        reduceMotionOverride = prefs.getBoolean(KEY_REDUCE_MOTION, false)
    }

    fun selectStyle(context: Context, value: MotionStyle) {
        style = value
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_MOTION, value.name).apply()
    }

    fun updateDurationScale(context: Context, value: Float) {
        durationScale = value.coerceIn(0.4f, 2f)
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_DURATION_SCALE, durationScale).apply()
    }

    fun setReduceMotion(context: Context, value: Boolean) {
        reduceMotionOverride = value
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_REDUCE_MOTION, value).apply()
    }
}

@Immutable
data class MotionPolicy(
    val reduceMotion: Boolean = false,
    val lowMemoryDevice: Boolean = false,
)

val LocalMotionPolicy = staticCompositionLocalOf { MotionPolicy() }

@Composable
fun rememberMotionPolicy(context: Context, userReduceMotion: Boolean = false): MotionPolicy {
    val systemAnimatorScale = remember(context) {
        try {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (_: Throwable) {
            1f
        }
    }
    val lowRam = remember(context) {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    }
    return MotionPolicy(
        reduceMotion = userReduceMotion || MotionSettings.reduceMotionOverride || systemAnimatorScale == 0f,
        lowMemoryDevice = lowRam,
    )
}

@Composable
fun ProvideMotionPolicy(policy: MotionPolicy, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMotionPolicy provides policy, content = content)
}

private val DrawerEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
private val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val EmphasizedEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val EaseInOutEasing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
private val LinearEasing = androidx.compose.animation.core.LinearEasing

object Fluid {
    val Ease = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val Leave = CubicBezierEasing(0.4f, 0f, 0.68f, 0.06f)
    val Soft = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

    private fun curve(): androidx.compose.animation.core.Easing = when (MotionSettings.style.ease) {
        EaseCurve.Drawer -> DrawerEasing
        EaseCurve.Standard -> StandardEasing
        EaseCurve.Emphasized -> EmphasizedEasing
        EaseCurve.EaseInOut -> EaseInOutEasing
        EaseCurve.Linear -> LinearEasing
    }

    private fun scaled(base: Int): Int {
        val mult = (MotionSettings.style.durationScale * MotionSettings.durationScale).coerceIn(0.2f, 3f)
        return (base * mult).toInt().coerceAtLeast(1)
    }

    val PushMillis: Int get() = scaled(420)
    val PopMillis: Int get() = scaled(360)
    val RiseMillis: Int get() = scaled(400)
    val DismissMillis: Int get() = scaled(260)
    val QuickMillis: Int get() = scaled(260)
    val FadeMillis: Int get() = scaled(200)
    val SheetLeaveMillis: Int get() = scaled(240)

    val PressedScale: Float get() = MotionSettings.style.pressedScale

    fun <T> push(): TweenSpec<T> = tween(PushMillis, easing = curve())
    fun <T> pop(): TweenSpec<T> = tween(PopMillis, easing = curve())
    fun <T> rise(): TweenSpec<T> = tween(RiseMillis, easing = curve())
    fun <T> dismiss(): TweenSpec<T> = tween(DismissMillis, easing = Leave)
    fun <T> sheetLeave(): TweenSpec<T> = tween(SheetLeaveMillis, easing = Leave)
    fun <T> quick(): TweenSpec<T> = tween(QuickMillis, easing = Ease)
    fun <T> fade(): TweenSpec<T> = tween(FadeMillis, easing = Soft)

    fun <T> follow(
        visibilityThreshold: T? = null,
        bounceScale: Float = 1f,
    ): SpringSpec<T> {
        val st = MotionSettings.style
        val ratio = (st.dampingRatio / bounceScale.coerceAtLeast(0.5f)).coerceIn(0.32f, 1.0f)
        return spring(
            dampingRatio = ratio,
            stiffness = st.stiffness,
            visibilityThreshold = visibilityThreshold,
        )
    }

    fun <T> pressIn(): SpringSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 900f)

    fun <T> pressOut(): SpringSpec<T> {
        val st = MotionSettings.style
        return spring(
            dampingRatio = (st.dampingRatio * 0.92f).coerceIn(0.38f, 0.92f),
            stiffness = (st.stiffness * 0.95f).coerceAtLeast(240f),
        )
    }

    fun tabContentTransform(forward: Boolean, reduceMotion: Boolean): ContentTransform {
        if (reduceMotion) {
            return fadeIn(tween(1)) togetherWith fadeOut(tween(1))
        }
        val sign = if (forward) 1 else -1
        return (slideInHorizontally(
            animationSpec = tween(PushMillis, easing = curve()),
            initialOffsetX = { fullWidth -> (fullWidth * 0.16f * sign).toInt() },
        ) + fadeIn(tween(QuickMillis, easing = Soft))) togetherWith
            (slideOutHorizontally(
                animationSpec = tween(PopMillis, easing = curve()),
                targetOffsetX = { fullWidth -> (-fullWidth * 0.10f * sign).toInt() },
            ) + fadeOut(tween(FadeMillis, easing = Soft)))
    }

    fun dialogEnter(reduceMotion: Boolean): EnterTransition =
        if (reduceMotion) fadeIn(tween(1))
        else scaleIn(initialScale = 0.90f, animationSpec = follow(bounceScale = 1.06f)) + fadeIn(quick())

    fun dialogExit(reduceMotion: Boolean): ExitTransition =
        if (reduceMotion) fadeOut(tween(1))
        else scaleOut(targetScale = 0.94f, animationSpec = dismiss()) + fadeOut(dismiss())
}

object GlassMotion {
    fun <T> settle(): SpringSpec<T> = Fluid.follow()
    fun <T> unfold(): SpringSpec<T> = Fluid.follow()
    fun <T> unfoldLag(): SpringSpec<T> = Fluid.follow(bounceScale = 1.08f)
    fun morph(): SpringSpec<Float> = Fluid.follow(visibilityThreshold = 0.002f)
    fun pop(): SpringSpec<Offset> = Fluid.follow(visibilityThreshold = Offset(0.5f, 0.5f))
    fun fold(): TweenSpec<Float> = Fluid.dismiss()
    fun shape(): TweenSpec<Float> = Fluid.rise()
    fun shapeBack(): TweenSpec<Float> = Fluid.pop()

    const val MinPressMillis = 90L
}

fun SpringSpec<IntOffset>.withIntOffsetThreshold(): SpringSpec<IntOffset> =
    spring(
        dampingRatio = dampingRatio,
        stiffness = stiffness,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )
