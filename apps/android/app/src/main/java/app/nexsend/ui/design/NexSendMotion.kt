package app.nexsend.ui.design

import android.content.Context
import android.view.View
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import app.nexsend.ui.glass.Feel
import app.nexsend.ui.glass.Fluid
import app.nexsend.ui.glass.GlassMotion
import app.nexsend.ui.glass.Haptics
import app.nexsend.ui.glass.LocalHapticsEnabled as GlassHapticsEnabled
import app.nexsend.ui.glass.LocalMotionPolicy as GlassMotionPolicy
import app.nexsend.ui.glass.MotionPolicy as GlassMotionPolicyModel
import app.nexsend.ui.glass.withIntOffsetThreshold
import app.nexsend.ui.glass.rememberMotionPolicy as rememberGlassMotionPolicy

typealias MotionPolicy = GlassMotionPolicyModel

val LocalMotionPolicy = GlassMotionPolicy
val LocalHapticsEnabled = GlassHapticsEnabled

@Composable
fun rememberMotionPolicy(userReduceMotion: Boolean = false): MotionPolicy =
    rememberGlassMotionPolicy(LocalContext.current, userReduceMotion)

@Composable
fun rememberMotionPolicy(context: Context, userReduceMotion: Boolean = false): MotionPolicy =
    rememberGlassMotionPolicy(context, userReduceMotion)

object NexSendMotion {
    const val MinPressMillis = GlassMotion.MinPressMillis
    val DrawerEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    val SoftEasing = Fluid.Soft
    val LeaveEasing = Fluid.Leave

    fun <T> uiSpring(
        dampingRatio: Float = 0.78f,
        stiffness: Float = 420f,
        visibilityThreshold: T? = null,
    ): FiniteAnimationSpec<T> = Fluid.follow(visibilityThreshold = visibilityThreshold)

    fun fineFloatSpring(): FiniteAnimationSpec<Float> =
        Fluid.follow(visibilityThreshold = 0.0005f)

    fun intOffsetSpring(): FiniteAnimationSpec<IntOffset> =
        Fluid.follow(visibilityThreshold = IntOffset(1, 1))

    fun tabContentTransform(directionSign: Int, reduceMotion: Boolean): ContentTransform =
        Fluid.tabContentTransform(forward = directionSign >= 0, reduceMotion = reduceMotion)

    fun dialogEnter(reduceMotion: Boolean): EnterTransition = Fluid.dialogEnter(reduceMotion)
    fun dialogExit(reduceMotion: Boolean): ExitTransition = Fluid.dialogExit(reduceMotion)
}

object NexSendHaptics {
    fun tap(haptic: HapticFeedback, enabled: Boolean = true) {
        if (!enabled) return
        runCatching { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }

    fun tap(view: View, enabled: Boolean = true) {
        if (enabled) Haptics(view).play(Feel.Tap)
    }

    fun confirm(view: View, enabled: Boolean = true) {
        if (enabled) Haptics(view).play(Feel.Confirm)
    }
}
