package app.nexsend.ui.glass

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView

/**
 * Tactile feedback vocabulary (`Haptics.kt`).
 * Honors NexSend's `enableSoundAndHaptics` user preference via `LocalHapticsEnabled`.
 */
enum class Feel {
    Tap,
    Toggle,
    Confirm,
    Drop,
    Slide,
    Nudge,
    Warning,
    Celebrate,
}

@Immutable
class Haptics(private val view: View) {
    private val vibrator: Vibrator? = run {
        val ctx = view.context
        if (Build.VERSION.SDK_INT >= 31) {
            ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }?.takeIf { it.hasVibrator() }

    private val hasPrimitives: BooleanArray = if (Build.VERSION.SDK_INT >= 30 && vibrator != null) {
        vibrator.arePrimitivesSupported(
            VibrationEffect.Composition.PRIMITIVE_CLICK,
            VibrationEffect.Composition.PRIMITIVE_TICK,
            VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
            VibrationEffect.Composition.PRIMITIVE_THUD,
            VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
        )
    } else {
        BooleanArray(5)
    }

    private fun compose(block: VibrationEffect.Composition.() -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < 30 || vibrator == null) return false
        return try {
            val comp = VibrationEffect.startComposition().apply(block)
            vibrator.vibrate(comp.compose())
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun fallback(constant: Int) {
        view.performHapticFeedback(constant)
    }

    fun play(feel: Feel) {
        when (feel) {
            Feel.Tap -> {
                if (!hasPrimitives[0] || !compose { addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f) }) {
                    fallback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
            }
            Feel.Toggle -> {
                if (Build.VERSION.SDK_INT >= 34) {
                    fallback(HapticFeedbackConstants.TOGGLE_ON)
                } else if (!hasPrimitives[1] || !compose { addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.7f) }) {
                    fallback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            Feel.Confirm -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    fallback(HapticFeedbackConstants.CONFIRM)
                } else {
                    fallback(HapticFeedbackConstants.LONG_PRESS)
                }
            }
            Feel.Drop -> {
                if (!hasPrimitives[3] || !compose { addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.75f) }) {
                    fallback(HapticFeedbackConstants.CONTEXT_CLICK)
                }
            }
            Feel.Slide -> {
                if (!hasPrimitives[2] || !compose { addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.5f) }) {
                    fallback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            Feel.Nudge -> {
                if (!hasPrimitives[4] || !compose {
                        addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.55f)
                        addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.65f, 45)
                    }
                ) {
                    fallback(HapticFeedbackConstants.LONG_PRESS)
                }
            }
            Feel.Warning -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    fallback(HapticFeedbackConstants.REJECT)
                } else {
                    fallback(HapticFeedbackConstants.LONG_PRESS)
                }
            }
            Feel.Celebrate -> {
                val ok = if (hasPrimitives[0] && hasPrimitives[4]) {
                    compose {
                        addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.45f)
                        addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.65f, 70)
                        addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.85f, 70)
                    }
                } else false
                if (!ok) {
                    if (Build.VERSION.SDK_INT >= 30) fallback(HapticFeedbackConstants.CONFIRM)
                    else fallback(HapticFeedbackConstants.LONG_PRESS)
                }
            }
        }
    }
}

val LocalHapticsEnabled = compositionLocalOf { true }
val LocalHaptics = staticCompositionLocalOf<Haptics?> { null }

@Composable
fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}

@Composable
fun ProvideGlassHaptics(enabled: Boolean = true, content: @Composable () -> Unit) {
    val h = rememberHaptics()
    CompositionLocalProvider(
        LocalHaptics provides h,
        LocalHapticsEnabled provides enabled,
        content = content,
    )
}

@Composable
fun rememberFeel(): (Feel) -> Unit {
    val h = LocalHaptics.current
    val enabled = LocalHapticsEnabled.current
    val compose = LocalHapticFeedback.current
    return remember(h, enabled, compose) {
        { feel: Feel ->
            if (enabled) {
                if (h != null) h.play(feel)
                else compose.performHapticFeedback(
                    when (feel) {
                        Feel.Nudge, Feel.Confirm, Feel.Celebrate, Feel.Warning -> HapticFeedbackType.LongPress
                        else -> HapticFeedbackType.TextHandleMove
                    },
                )
            }
        }
    }
}

@Stable
class ThrottledHaptics(
    private val play: (Feel) -> Unit,
    private val minIntervalMs: Long = 50L,
) {
    private var lastMs = 0L

    fun maybe(feel: Feel = Feel.Slide) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastMs >= minIntervalMs) {
            lastMs = now
            play(feel)
        }
    }

    fun now(feel: Feel) {
        lastMs = android.os.SystemClock.uptimeMillis()
        play(feel)
    }
}

object NexSendHaptics {
    fun tap(view: View, enabled: Boolean) {
        if (enabled) Haptics(view).play(Feel.Tap)
    }

    fun confirm(view: View, enabled: Boolean) {
        if (enabled) Haptics(view).play(Feel.Confirm)
    }
}
