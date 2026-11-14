package app.nexsend.ui.design

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.R
import app.nexsend.ui.theme.LocalNexSendColors
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Official NexSend brand icon artwork.
 */
@Composable
fun NexSendBrandMark(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp
) {
    Image(
        painter = painterResource(id = R.drawable.ic_nexsend_brand),
        contentDescription = "NexSend",
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.24f))
    )
}

/**
 * Cute Blue Elephant Mascot holding the N-emblem laptop from NexSend Showcase.png.
 */
@Composable
fun NexSendElephantMascot(
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
    floating: Boolean = true
) {
    val policy = LocalMotionPolicy.current
    val inf = rememberInfiniteTransition(label = "mascotFloat")
    val dy by if (floating && !policy.reduceMotion) {
        inf.animateFloat(
            initialValue = -3f,
            targetValue = 3f,
            animationSpec = infiniteRepeatable(
                animation = tween(2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "mascotDy"
        )
    } else {
        androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0f) }
    }

    Canvas(
        modifier = modifier
            .size(size)
            .graphicsLayer { translationY = dy * density }
    ) {
        val w = this.size.width
        val h = this.size.height

        // Ground shadow
        drawOval(
            color = Color(0xFF0A2E7A).copy(alpha = 0.22f),
            topLeft = Offset(w * 0.18f, h * 0.88f),
            size = Size(w * 0.64f, h * 0.09f)
        )

        // Ears
        drawOval(
            color = Color(0xFF2874FF),
            topLeft = Offset(w * 0.06f, h * 0.24f),
            size = Size(w * 0.26f, h * 0.34f)
        )
        drawOval(
            color = Color(0xFF93C5FD),
            topLeft = Offset(w * 0.11f, h * 0.29f),
            size = Size(w * 0.15f, h * 0.23f)
        )
        drawOval(
            color = Color(0xFF2874FF),
            topLeft = Offset(w * 0.68f, h * 0.24f),
            size = Size(w * 0.26f, h * 0.34f)
        )
        drawOval(
            color = Color(0xFF93C5FD),
            topLeft = Offset(w * 0.74f, h * 0.29f),
            size = Size(w * 0.15f, h * 0.23f)
        )

        // Body
        drawRoundRect(
            brush = Brush.verticalGradient(listOf(Color(0xFF5EA3FF), Color(0xFF2563EB))),
            topLeft = Offset(w * 0.25f, h * 0.44f),
            size = Size(w * 0.50f, h * 0.44f),
            cornerRadius = CornerRadius(w * 0.24f, w * 0.24f)
        )

        // Head
        drawCircle(
            brush = Brush.verticalGradient(listOf(Color(0xFF77B4FF), Color(0xFF2F7BFF))),
            radius = w * 0.26f,
            center = Offset(w * 0.50f, h * 0.34f)
        )

        // Eyes
        drawCircle(Color(0xFF0F1B33), radius = w * 0.032f, center = Offset(w * 0.40f, h * 0.31f))
        drawCircle(Color.White, radius = w * 0.012f, center = Offset(w * 0.41f, h * 0.30f))
        drawCircle(Color(0xFF0F1B33), radius = w * 0.032f, center = Offset(w * 0.60f, h * 0.31f))
        drawCircle(Color.White, radius = w * 0.012f, center = Offset(w * 0.61f, h * 0.30f))

        // Curled trunk
        val trunk = Path().apply {
            moveTo(w * 0.46f, h * 0.37f)
            quadraticTo(w * 0.50f, h * 0.54f, w * 0.60f, h * 0.49f)
        }
        drawPath(
            trunk,
            color = Color(0xFF3E89FF),
            style = Stroke(width = w * 0.085f, cap = StrokeCap.Round)
        )

        // Laptop on lap with white lid + glowing N mark
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(w * 0.29f, h * 0.56f),
            size = Size(w * 0.42f, h * 0.26f),
            cornerRadius = CornerRadius(w * 0.045f, w * 0.045f)
        )
        val nPath = Path().apply {
            moveTo(w * 0.44f, h * 0.74f)
            lineTo(w * 0.44f, h * 0.63f)
            lineTo(w * 0.56f, h * 0.74f)
            lineTo(w * 0.56f, h * 0.63f)
        }
        drawPath(
            nPath,
            color = Color(0xFF1663FF),
            style = Stroke(width = w * 0.038f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/**
 * 6-digit segmented pairing/SAS pill strip from Showcase Pair-with-Code & SAS verification cards.
 */
@Composable
fun SegmentedCodeStrip(
    code: String,
    modifier: Modifier = Modifier
) {
    val ext = LocalNexSendColors.current
    val clean = code.replace("-", "").replace(" ", "").trim().ifBlank { "------" }
    val digits = clean.take(6).padEnd(6, '-')

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        digits.forEach { ch ->
            val bg = if (ext.isDark) Color(0xFF142140) else Color(0xFFF6FAFF)
            val border = if (ext.isDark) Color(0xFF60A5FA).copy(alpha = 0.35f) else Color(0xFF1663FF).copy(alpha = 0.22f)
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(bg)
                    .border(1.dp, border, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = ch.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/**
 * Large Showcase Radial Progress Ring for active transfer progress.
 */
@Composable
fun TransferWaveRing(
    progress: Float,
    primaryLabel: String,
    secondaryLabel: String,
    modifier: Modifier = Modifier,
    size: Dp = 152.dp
) {
    val clamped = progress.coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = clamped,
        animationSpec = NexSendMotion.fineFloatSpring(),
        label = "ringProgress"
    )
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 12.dp.toPx()
            val pad = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)

            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(pad, pad),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )
            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(Color(0xFF1663FF), Color(0xFF38BDF8), Color(0xFF5298FF), Color(0xFF1663FF))
                ),
                startAngle = -90f,
                sweepAngle = 360f * animatedProgress,
                useCenter = false,
                topLeft = Offset(pad, pad),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "${(animatedProgress * 100f).roundToInt()}%",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = secondaryLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Dual layered translucent ocean waves along the footer of Showcase Transferring screens.
 */
@Composable
fun OceanWavesBackdrop(
    modifier: Modifier = Modifier,
    isDark: Boolean
) {
    val policy = LocalMotionPolicy.current
    val inf = rememberInfiniteTransition(label = "oceanWave")
    val phase by if (!policy.reduceMotion) {
        inf.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing)),
            label = "wavePhase"
        )
    } else {
        androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0f) }
    }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val wave1 = Path().apply {
            moveTo(0f, h)
            var x = 0f
            while (x <= w + 16f) {
                val y = h * 0.42f + sin((x / w) * 2.5f * PI.toFloat() + phase) * (h * 0.14f)
                lineTo(x, y)
                x += 16f
            }
            lineTo(w, h)
            close()
        }
        drawPath(
            wave1,
            color = if (isDark) Color(0xFF2563EB).copy(alpha = 0.22f) else Color(0xFF1663FF).copy(alpha = 0.10f)
        )

        val wave2 = Path().apply {
            moveTo(0f, h)
            var x = 0f
            while (x <= w + 16f) {
                val y = h * 0.62f + sin((x / w) * 3.1f * PI.toFloat() - phase * 0.8f) * (h * 0.12f)
                lineTo(x, y)
                x += 16f
            }
            lineTo(w, h)
            close()
        }
        drawPath(
            wave2,
            color = if (isDark) Color(0xFF38BDF8).copy(alpha = 0.16f) else Color(0xFF5298FF).copy(alpha = 0.14f)
        )
    }
}

/**
 * Showcase dark QR reticle overlay with glowing cyan corner brackets and animated sweep laser.
 */
@Composable
fun QrScannerReticleOverlay(modifier: Modifier = Modifier) {
    val policy = LocalMotionPolicy.current
    val inf = rememberInfiniteTransition(label = "qrLaser")
    val progress by if (!policy.reduceMotion) {
        inf.animateFloat(
            initialValue = 0.12f,
            targetValue = 0.88f,
            animationSpec = infiniteRepeatable(
                animation = tween(1800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "laserY"
        )
    } else {
        androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0.5f) }
    }

    Box(modifier = modifier.size(182.dp)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val arm = 26.dp.toPx()
            val sw = 4.dp.toPx()
            val cyan = Color(0xFF38BDF8)

            // 4 illuminated L brackets
            drawLine(cyan, Offset(0f, arm), Offset(0f, 0f), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(cyan, Offset(0f, 0f), Offset(arm, 0f), strokeWidth = sw, cap = StrokeCap.Round)

            drawLine(cyan, Offset(w - arm, 0f), Offset(w, 0f), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(cyan, Offset(w, 0f), Offset(w, arm), strokeWidth = sw, cap = StrokeCap.Round)

            drawLine(cyan, Offset(0f, h - arm), Offset(0f, h), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(cyan, Offset(0f, h), Offset(arm, h), strokeWidth = sw, cap = StrokeCap.Round)

            drawLine(cyan, Offset(w - arm, h), Offset(w, h), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(cyan, Offset(w, h - arm), Offset(w, h), strokeWidth = sw, cap = StrokeCap.Round)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .offset { IntOffset(0, (progress * 176.dp.toPx()).roundToInt()) }
                .background(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, Color(0xFF38BDF8), Color(0xFF93C5FD), Color(0xFF38BDF8), Color.Transparent)
                    )
                )
        )
    }
}
