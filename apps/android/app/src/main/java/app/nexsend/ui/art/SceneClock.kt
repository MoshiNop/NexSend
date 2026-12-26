package app.nexsend.ui.art

import android.provider.Settings
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.nexsend.ui.theme.LocalSoftMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The time that the pictures move by, in seconds. One clock runs every moving part of a scene, in
 * step with the screen's own refresh, so a 120 Hz screen gets 120 positions a second.
 *
 * Read it only while drawing or inside `graphicsLayer { }`: then a frame moves finished layers and
 * nothing is composed or laid out again.
 */
@Stable
class SceneClock internal constructor() {
    var seconds by mutableFloatStateOf(0f)
        internal set

    /** False when motion is reduced: moving parts then rest in their usual place. */
    var moving by mutableStateOf(false)
        internal set

    /** A slow swing between -1 and 1, one full swing every [period] seconds. */
    fun swing(period: Float, phase: Float = 0f): Float =
        if (!moving) 0f else sin((seconds / period + phase) * TURN)

    fun swingAcross(period: Float, phase: Float = 0f): Float =
        if (!moving) 0f else cos((seconds / period + phase) * TURN)

    /** Runs from 0 to 1 every [period] seconds, then starts again. */
    fun cycle(period: Float, phase: Float = 0f): Float {
        val t = seconds / period + phase
        return t - kotlin.math.floor(t)
    }

    private companion object {
        const val TURN = (2 * PI).toFloat()
    }
}

/**
 * A clock that runs only while it has something to move: the app is on screen, [running] is true
 * and motion is neither reduced in the app nor turned off in the system.
 */
@Composable
fun rememberSceneClock(running: Boolean = true): SceneClock {
    val clock = remember { SceneClock() }
    val still = rememberMotionStill()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val run = running && !still && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    clock.moving = !still
    LaunchedEffect(run) {
        if (!run) return@LaunchedEffect
        var last = -1L
        while (true) {
            withInfiniteAnimationFrameNanos { now ->
                // A long pause is one step, not a jump.
                if (last >= 0) clock.seconds += ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
            }
        }
    }
    return clock
}

/** True when nothing should move: "Reduce motion" is on, or the system's animations are off. */
@Composable
fun rememberMotionStill(): Boolean {
    val context = LocalContext.current
    val systemOff = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
    return LocalSoftMotion.current.reduced || systemOff
}
