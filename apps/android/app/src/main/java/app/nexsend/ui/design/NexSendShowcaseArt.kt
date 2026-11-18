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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.R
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
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.24f))
    )
}

/**
 * NexSend mascot graphic; pauses infinite animation when `floating == false` or `reduceMotion == true`.
 */
@Composable
fun NexSendElephantMascot(
    modifier: Modifier = Modifier,
    size: Dp = 96.dp,
    floating: Boolean = false
) {
    val policy = LocalMotionPolicy.current
    val dy = if (floating && !policy.reduceMotion) {
        val inf = rememberInfiniteTransition(label = "mascotFloat")
        val animated by inf.animateFloat(
            initialValue = -3f,
            targetValue = 3f,
            animationSpec = infiniteRepeatable(
                animation = tween(2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "mascotDy"
        )
        animated
    } else {
        0f
    }

    Canvas(
        modifier = modifier
            .size(size)
            .graphicsLayer { translationY = dy * density }
    ) {
        val w = this.size.width
        val h = this.size.height

        drawOval(
            color = Color(0xFF0A2E7A).copy(alpha = 0.22f),
            topLeft = Offset(w * 0.18f, h * 0.88f),
            size = Size(w * 0.64f, h * 0.09f)
        )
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
        drawRoundRect(
            brush = Brush.verticalGradient(listOf(Color(0xFF5EA3FF), Color(0xFF2563EB))),
            topLeft = Offset(w * 0.25f, h * 0.44f),
            size = Size(w * 0.50f, h * 0.44f),
            cornerRadius = CornerRadius(w * 0.24f, w * 0.24f)
        )
        drawCircle(
            brush = Brush.verticalGradient(listOf(Color(0xFF77B4FF), Color(0xFF2F7BFF))),
            radius = w * 0.26f,
            center = Offset(w * 0.50f, h * 0.34f)
        )
        drawCircle(Color(0xFF0F1B33), radius = w * 0.032f, center = Offset(w * 0.40f, h * 0.31f))
        drawCircle(Color.White, radius = w * 0.012f, center = Offset(w * 0.41f, h * 0.30f))
        drawCircle(Color(0xFF0F1B33), radius = w * 0.032f, center = Offset(w * 0.60f, h * 0.31f))
        drawCircle(Color.White, radius = w * 0.012f, center = Offset(w * 0.61f, h * 0.30f))

        val trunk = Path().apply {
            moveTo(w * 0.46f, h * 0.37f)
            quadraticTo(w * 0.50f, h * 0.54f, w * 0.60f, h * 0.49f)
        }
        drawPath(trunk, color = Color(0xFF3E89FF), style = Stroke(width = w * 0.085f, cap = StrokeCap.Round))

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
 * Fluid, font-scale-resilient 6-digit pairing/SAS strip with merged TalkBack semantics.
 */
@Composable
fun SegmentedCodeStrip(
    code: String,
    modifier: Modifier = Modifier
) {
    val clean = code.replace("-", "").replace(" ", "").trim().ifBlank { "------" }
    val digits = clean.take(6).padEnd(6, '-')
    val spokenCode = digits.toCharArray().joinToString(" ")
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    val border = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Security code $spokenCode"
            },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        digits.forEach { ch ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(bg)
                    .border(1.dp, border, RoundedCornerShape(12.dp))
                    .padding(vertical = 6.dp, horizontal = 2.dp)
                    .clearAndSetSemantics { },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = ch.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/**
 * Adaptive radial transfer progress ring scaling cleanly with `LocalDensity.current.fontScale`
 * and supporting `headlineOverride` (`"Ready"` instead of misleading `"100%"` in standby).
 */
@Composable
fun TransferWaveRing(
    progress: Float,
    primaryLabel: String,
    secondaryLabel: String,
    modifier: Modifier = Modifier,
    size: Dp = 152.dp,
    headlineOverride: String? = null
) {
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.38f)
    val adaptiveSize = size * fontScale
    val clamped = progress.coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = clamped,
        animationSpec = NexSendMotion.fineFloatSpring(),
        label = "ringProgress"
    )
    val scheme = MaterialTheme.colorScheme
    val trackColor = scheme.surfaceContainerHighest
    val ringColors = listOf(scheme.primary, scheme.tertiary, scheme.secondary, scheme.primary)
    val headlineText = headlineOverride ?: "${(animatedProgress * 100f).roundToInt()}%"

    Box(
        modifier = modifier
            .size(adaptiveSize)
            .semantics(mergeDescendants = true) {
                contentDescription = "$headlineText, $primaryLabel, $secondaryLabel"
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 11.dp.toPx()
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
            if (animatedProgress > 0.001f) {
                drawArc(
                    brush = Brush.sweepGradient(colors = ringColors),
                    startAngle = -90f,
                    sweepAngle = 360f * animatedProgress,
                    useCenter = false,
                    topLeft = Offset(pad, pad),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }
        }
        Column(
            modifier = Modifier.padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = headlineText,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.labelLarge,
                color = scheme.primary,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = secondaryLabel,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Dual layered translucent waves along the footer of Transfer cards; pauses infinite redraws when idle.
 */
@Composable
fun OceanWavesBackdrop(
    modifier: Modifier = Modifier,
    isDark: Boolean,
    active: Boolean = false
) {
    val policy = LocalMotionPolicy.current
    val scheme = MaterialTheme.colorScheme
    val phase = if (active && !policy.reduceMotion) {
        val inf = rememberInfiniteTransition(label = "oceanWave")
        val animated by inf.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing)),
            label = "wavePhase"
        )
        animated
    } else {
        val staticPhase by remember { mutableFloatStateOf(0.8f) }
        staticPhase
    }

    val wave1Color = scheme.primary.copy(alpha = if (isDark) 0.16f else 0.09f)
    val wave2Color = scheme.tertiary.copy(alpha = if (isDark) 0.12f else 0.11f)

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val wave1 = Path().apply {
            moveTo(0f, h)
            var x = 0f
            while (x <= w + 16f) {
                val y = h * 0.46f + sin((x / w.coerceAtLeast(1f)) * 2.5f * PI.toFloat() + phase) * (h * 0.12f)
                lineTo(x, y)
                x += 16f
            }
            lineTo(w, h)
            close()
        }
        drawPath(wave1, color = wave1Color)

        val wave2 = Path().apply {
            moveTo(0f, h)
            var x = 0f
            while (x <= w + 16f) {
                val y = h * 0.66f + sin((x / w.coerceAtLeast(1f)) * 3.1f * PI.toFloat() - phase * 0.8f) * (h * 0.10f)
                lineTo(x, y)
                x += 16f
            }
            lineTo(w, h)
            close()
        }
        drawPath(wave2, color = wave2Color)
    }
}

/**
 * QR reticle overlay with corner brackets and sweep line; respects `reduceMotion`.
 */
@Composable
fun QrScannerReticleOverlay(modifier: Modifier = Modifier) {
    val policy = LocalMotionPolicy.current
    val progress = if (!policy.reduceMotion) {
        val inf = rememberInfiniteTransition(label = "qrLaser")
        val animated by inf.animateFloat(
            initialValue = 0.12f,
            targetValue = 0.88f,
            animationSpec = infiniteRepeatable(
                animation = tween(1800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "laserY"
        )
        animated
    } else {
        0.5f
    }

    val accent = MaterialTheme.colorScheme.primary

    Box(modifier = modifier.size(168.dp)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val arm = 24.dp.toPx()
            val sw = 4.dp.toPx()
            val bracketColor = Color(0xFF38BDF8)

            drawLine(bracketColor, Offset(0f, arm), Offset(0f, 0f), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(bracketColor, Offset(0f, 0f), Offset(arm, 0f), strokeWidth = sw, cap = StrokeCap.Round)

            drawLine(bracketColor, Offset(w - arm, 0f), Offset(w, 0f), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(bracketColor, Offset(w, 0f), Offset(w, arm), strokeWidth = sw, cap = StrokeCap.Round)

            drawLine(bracketColor, Offset(0f, h - arm), Offset(0f, h), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(bracketColor, Offset(0f, h), Offset(arm, h), strokeWidth = sw, cap = StrokeCap.Round)

            drawLine(bracketColor, Offset(w - arm, h), Offset(w, h), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(bracketColor, Offset(w, h - arm), Offset(w, h), strokeWidth = sw, cap = StrokeCap.Round)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .offset { IntOffset(0, (progress * 162.dp.toPx()).roundToInt()) }
                .background(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, Color(0xFF38BDF8), accent, Color(0xFF38BDF8), Color.Transparent)
                    )
                )
        )
    }
}
