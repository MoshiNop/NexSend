package app.nexsend.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.clear
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Morphing-shape GlassLoader inside a 64dp frosted glass circle (`clear.frost`,
 * `12.dp` blur) with a smooth `0.8f -> 1f` scale entrance and a multi-lobed expressive morphing shape.
 */
@Composable
fun GlassLoader(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    color: Color = Candy.Sky,
    label: String? = null,
) {
    val c = clear
    val reduce = LocalMotionPolicy.current.reduceMotion
    val appear = remember { Animatable(0f) }
    LaunchedEffect(reduce) {
        if (reduce) appear.snapTo(1f)
        else appear.animateTo(1f, Fluid.quick())
    }

    val transition = rememberInfiniteTransition(label = "glassLoaderMorph")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "angle",
    )
    val morphPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart),
        label = "morphPhase",
    )

    Box(
        modifier
            .graphicsLayer {
                val s = 0.8f + 0.2f * appear.value
                scaleX = s
                scaleY = s
                alpha = appear.value.coerceIn(0f, 1f)
            }
            .size(size)
            .glass(shape = CircleShape, surface = c.frost, blur = 12.dp)
            .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.54f)) {
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val baseR = this.size.minDimension * 0.38f
            val lobeAmp = if (reduce) 0.10f else (0.14f + 0.08f * sin(morphPhase))
            val path = Path()
            val steps = 48
            for (i in 0 until steps) {
                val theta = (i.toFloat() / steps) * 2f * PI.toFloat()
                val r = baseR * (1f + lobeAmp * cos(4f * theta + morphPhase * 0.5f))
                val x = cx + r * cos(theta)
                val y = cy + r * sin(theta)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            rotate(degrees = if (reduce) 0f else angle, pivot = Offset(cx, cy)) {
                drawPath(path, color = color)
            }
        }
    }
}
