package app.nexsend.ui.design

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset

@Immutable
data class MotionPolicy(
    val reduceMotion: Boolean = false,
    val lowMemoryDevice: Boolean = false
)

val LocalMotionPolicy = staticCompositionLocalOf { MotionPolicy() }

val LocalHapticsEnabled = staticCompositionLocalOf { true }

@Composable
fun rememberMotionPolicy(userReduceMotion: Boolean = false): MotionPolicy {
    val context = LocalContext.current
    return remember(userReduceMotion, context) {
        val animatorsEnabled = runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)
        val durationScaleZero = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice ?: false
        MotionPolicy(
            reduceMotion = userReduceMotion || !animatorsEnabled || durationScaleZero,
            lowMemoryDevice = isLowRam
        )
    }
}

object NexSendMotion {
    const val MinPressMillis = 90L

    val DrawerEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    val SoftEasing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
    val LeaveEasing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.5f)

    fun <T> uiSpring(
        dampingRatio: Float = 0.86f,
        stiffness: Float = 420f,
        visibilityThreshold: T? = null
    ): FiniteAnimationSpec<T> = spring(
        dampingRatio = dampingRatio,
        stiffness = stiffness,
        visibilityThreshold = visibilityThreshold
    )

    fun fineFloatSpring(): FiniteAnimationSpec<Float> = spring(
        dampingRatio = 0.86f,
        stiffness = 440f,
        visibilityThreshold = 0.0005f
    )

    fun intOffsetSpring(): FiniteAnimationSpec<IntOffset> = spring(
        dampingRatio = 0.88f,
        stiffness = 460f,
        visibilityThreshold = IntOffset(1, 1)
    )

    fun tabContentTransform(directionSign: Int, reduceMotion: Boolean): ContentTransform {
        if (reduceMotion) {
            return fadeIn(tween(1)) togetherWith fadeOut(tween(1))
        }
        val sign = if (directionSign >= 0) 1 else -1
        return (slideInHorizontally(tween(300, easing = DrawerEasing)) { full -> sign * (full / 14) } +
            fadeIn(tween(240, easing = DrawerEasing)) +
            scaleIn(initialScale = 0.985f, animationSpec = tween(280, easing = DrawerEasing)))
            .togetherWith(
                slideOutHorizontally(tween(190, easing = LeaveEasing)) { full -> -sign * (full / 18) } +
                    fadeOut(tween(160, easing = LeaveEasing))
            )
    }

    fun dialogEnter(reduceMotion: Boolean): EnterTransition =
        if (reduceMotion) fadeIn(tween(1))
        else fadeIn(tween(220, easing = DrawerEasing)) +
            scaleIn(initialScale = 0.92f, animationSpec = spring(dampingRatio = 0.82f, stiffness = 500f))

    fun dialogExit(reduceMotion: Boolean): ExitTransition =
        if (reduceMotion) fadeOut(tween(1))
        else fadeOut(tween(150, easing = LeaveEasing)) +
            scaleOut(targetScale = 0.95f, animationSpec = tween(150, easing = LeaveEasing))
}

/**
 * Accessibility-safe haptics helper respecting both Android system touch feedback settings
 * (`LocalHapticFeedback` / `View.performHapticFeedback`) and `state.enableSoundAndHaptics`.
 */
object NexSendHaptics {
    private var lastUptimeMs = 0L

    fun tap(haptic: HapticFeedback, enabled: Boolean = true) {
        if (!enabled) return
        val now = SystemClock.uptimeMillis()
        if (now - lastUptimeMs < 35L) return
        lastUptimeMs = now
        runCatching { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }

    fun tap(view: View, enabled: Boolean = true) {
        if (!enabled) return
        val now = SystemClock.uptimeMillis()
        if (now - lastUptimeMs < 35L) return
        lastUptimeMs = now
        runCatching { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
    }

    fun confirm(view: View, enabled: Boolean = true) {
        if (!enabled) return
        lastUptimeMs = SystemClock.uptimeMillis()
        runCatching { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    }
}
