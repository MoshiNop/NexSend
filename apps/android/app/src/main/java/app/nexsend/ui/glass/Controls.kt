package app.nexsend.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.clear
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Capsule toggle switch (`GlassToggle`): 58x32dp pill track with spring thumb stretch.
 */
@Composable
fun GlassToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color = Candy.Lime,
) {
    val c = clear
    val reduce = LocalMotionPolicy.current.reduceMotion
    val playFeel = rememberFeel()
    val scope = rememberCoroutineScope()

    val fraction = remember { Animatable(if (checked) 1f else 0f) }
    val stretch = remember { Animatable(0f) }

    LaunchedEffect(checked, reduce) {
        val target = if (checked) 1f else 0f
        if (reduce) {
            fraction.snapTo(target)
        } else {
            launch { stretch.snapTo(0.18f); stretch.animateTo(0f, Fluid.follow(bounceScale = 1.1f)) }
            fraction.animateTo(target, Fluid.follow(bounceScale = 1.05f))
        }
    }

    val trackColor by animateColorAsState(
        targetValue = when {
            !enabled -> c.hair
            checked -> accent
            c.isDark -> Color.White.copy(alpha = 0.16f)
            else -> Color(0xFF172033).copy(alpha = 0.14f)
        },
        animationSpec = Fluid.fade(),
        label = "toggleTrack",
    )

    val density = LocalDensity.current
    val travelPx = with(density) { (58.dp - 32.dp).toPx() }

    Box(
        modifier
            .semantics { role = Role.Switch }
            .size(width = 58.dp, height = 32.dp)
            .clip(CircleShape)
            .background(trackColor, CircleShape)
            .border(1.dp, if (checked) Color.Transparent else c.rim.copy(alpha = 0.5f), CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                playFeel(Feel.Toggle)
                onCheckedChange(!checked)
            }
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset { IntOffset((fraction.value * travelPx).roundToInt(), 0) }
                .graphicsLayer {
                    scaleX = 1f + stretch.value
                    scaleY = 1f - stretch.value * 0.25f
                }
                .size(26.dp)
                .shadow(4.dp, CircleShape)
                .background(Color.White, CircleShape),
        )
    }
}

/**
 * Fluid track slider (`GlassSlider`) with draggable glass knob and throttled haptics.
 */
@Composable
fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    accent: Color = Candy.Sky,
) {
    val c = clear
    val playFeel = rememberFeel()
    val throttled = remember(playFeel) { ThrottledHaptics(playFeel, 45L) }
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val norm = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    var draggingFraction by remember { mutableFloatStateOf(-1f) }
    val activeFraction = if (draggingFraction >= 0f) draggingFraction else norm

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(36.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val density = LocalDensity.current
        val knobSize = 26.dp
        val maxPx = with(density) { (maxWidth - knobSize).toPx().coerceAtLeast(1f) }

        val updateFromPx = { xPx: Float ->
            val f = (xPx / maxPx).coerceIn(0f, 1f)
            draggingFraction = f
            onValueChange(valueRange.start + f * span)
            throttled.maybe(Feel.Slide)
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(CircleShape)
                .background(if (c.isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF172033).copy(alpha = 0.10f))
                .pointerInput(valueRange, maxPx) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset -> updateFromPx(offset.x - with(density) { (knobSize / 2).toPx() }) },
                        onDragEnd = { draggingFraction = -1f },
                        onDragCancel = { draggingFraction = -1f },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            updateFromPx(change.position.x - with(density) { (knobSize / 2).toPx() })
                        },
                    )
                },
        ) {
            Box(
                Modifier
                    .fillMaxWidth(activeFraction.coerceAtLeast(0.02f))
                    .height(8.dp)
                    .background(accent, CircleShape),
            )
        }

        Box(
            Modifier
                .offset { IntOffset((activeFraction * maxPx).roundToInt(), 0) }
                .size(knobSize)
                .shadow(5.dp, CircleShape)
                .background(Color.White, CircleShape)
                .border(1.5.dp, accent.copy(alpha = 0.7f), CircleShape),
        )
    }
}
