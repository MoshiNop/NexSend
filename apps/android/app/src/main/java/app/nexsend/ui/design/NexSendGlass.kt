package app.nexsend.ui.design

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.LocalNexSendColors
import kotlinx.coroutines.delay

enum class AuroraMood {
    Home, Files, Transfer, Connect, Settings
}

@Immutable
data class ConnectedRadii(
    val outer: Dp = 22.dp,
    val inner: Dp = 8.dp
)

fun connectedTileShape(
    index: Int,
    count: Int,
    radii: ConnectedRadii = ConnectedRadii(),
    layoutDirection: LayoutDirection = LayoutDirection.Ltr
): Shape {
    if (count <= 1) return RoundedCornerShape(radii.outer)
    val startTop = if (index == 0) radii.outer else radii.inner
    val endTop = if (index == 0) radii.outer else radii.inner
    val startBottom = if (index == count - 1) radii.outer else radii.inner
    val endBottom = if (index == count - 1) radii.outer else radii.inner
    return if (layoutDirection == LayoutDirection.Rtl) {
        RoundedCornerShape(
            topStart = endTop,
            topEnd = startTop,
            bottomStart = endBottom,
            bottomEnd = startBottom
        )
    } else {
        RoundedCornerShape(
            topStart = startTop,
            topEnd = endTop,
            bottomStart = startBottom,
            bottomEnd = endBottom
        )
    }
}


@Composable
fun NexSendAuroraBackdrop(
    mood: AuroraMood,
    isAmoled: Boolean,
    modifier: Modifier = Modifier
) {
    val ext = LocalNexSendColors.current
    val baseColor = MaterialTheme.colorScheme.background
    val targetGlow1 = when (mood) {
        AuroraMood.Home -> if (ext.isDark) Color(0xFF1663FF).copy(alpha = 0.28f) else Color(0xFF5298FF).copy(alpha = 0.30f)
        AuroraMood.Files -> if (ext.isDark) Color(0xFF3B82F6).copy(alpha = 0.24f) else Color(0xFF7DAEFF).copy(alpha = 0.28f)
        AuroraMood.Transfer -> if (ext.isDark) Color(0xFF0EA5E9).copy(alpha = 0.28f) else Color(0xFF38BDF8).copy(alpha = 0.26f)
        AuroraMood.Connect -> if (ext.isDark) Color(0xFF6366F1).copy(alpha = 0.24f) else Color(0xFF818CF8).copy(alpha = 0.24f)
        AuroraMood.Settings -> if (ext.isDark) Color(0xFF2563EB).copy(alpha = 0.20f) else Color(0xFFA7CCFF).copy(alpha = 0.34f)
    }
    val glow1 by animateColorAsState(
        targetValue = targetGlow1,
        animationSpec = tween(durationMillis = 750, easing = NexSendMotion.SoftEasing),
        label = "auroraGlow1"
    )
    val glow2 = if (ext.isDark) Color(0xFF1D4ED8).copy(alpha = 0.16f) else Color(0xFFC4DCFF).copy(alpha = 0.42f)

    if (isAmoled) {
        Box(modifier = modifier.background(Color.Black))
        return
    }

    val bitmap: ImageBitmap = remember(baseColor, glow1, glow2) {
        val w = 136
        val h = 240
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = AndroidCanvas(bmp)
        c.drawColor(baseColor.toArgb())

        val p1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.2f, h * 0.08f, w * 0.95f,
                glow1.toArgb(), Color.Transparent.toArgb(), Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p1)

        val p2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.88f, h * 0.85f, w * 0.9f,
                glow2.toArgb(), Color.Transparent.toArgb(), Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p2)
        bmp.asImageBitmap()
    }

    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
    )
}


fun Modifier.nexSendPressable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    pressedScale: Float = 0.968f,
    enableHaptics: Boolean = true,
    role: Role = Role.Button
): Modifier = composed {
    val policy = LocalMotionPolicy.current
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale = remember { Animatable(1f) }
    var downAt by remember { mutableLongStateOf(0L) }

    LaunchedEffect(isPressed, policy.reduceMotion) {
        if (policy.reduceMotion) {
            scale.snapTo(1f)
            return@LaunchedEffect
        }
        if (isPressed) {
            downAt = SystemClock.uptimeMillis()
            scale.animateTo(pressedScale, tween(90, easing = NexSendMotion.DrawerEasing))
        } else {
            val held = SystemClock.uptimeMillis() - downAt
            if (downAt > 0L && held < NexSendMotion.MinPressMillis) {
                delay(NexSendMotion.MinPressMillis - held)
            }
            scale.animateTo(1f, NexSendMotion.fineFloatSpring())
        }
    }

    this
        .graphicsLayer {
            val s = scale.value
            scaleX = s
            scaleY = s
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role
        ) {
            if (enableHaptics) NexSendHaptics.tap(view)
            onClick()
        }
}

/**
 * Frosted glass card for prominent Showcase panels & floating containers.
 */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    elevation: Dp = 8.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val ext = LocalNexSendColors.current
    val rimColor = if (ext.isDark) Color(0xFF93C5FD).copy(alpha = 0.20f) else Color.White.copy(alpha = 0.88f)
    Box(
        modifier = modifier
            .shadow(elevation = elevation, shape = shape, clip = false, ambientColor = Color(0xFF123EA0).copy(alpha = 0.14f))
            .clip(shape)
            .background(containerColor)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(rimColor, borderColor)),
                shape = shape
            ),
        content = content
    )
}

/**
 * Lightweight frosted surface optimized for scrollable lists (zero render-target blur overhead).
 */
@Composable
fun WashCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    containerColor: Color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f),
    content: @Composable BoxScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp
    ) {
        Box(content = content)
    }
}

@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp)),
        content = content
    )
}

@Composable
fun GlassCircle(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(containerColor)
            .border(1.dp, borderColor, CircleShape),
        content = content
    )
}

@Composable
fun rememberConnectedTileShape(index: Int, count: Int, radii: ConnectedRadii = ConnectedRadii()): Shape {
    val dir = LocalLayoutDirection.current
    return remember(index, count, radii, dir) {
        connectedTileShape(index, count, radii, dir)
    }
}

/**
 * Pastel bento action tile with vertical tonal wash, radial ambient corner glow,
 * specular glass rim, rotated top-right watermark icon, and left/bottom-aligned typography.
 */
@Composable
fun BentoActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    toneTop: Color,
    toneBottom: Color,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isActive: Boolean = false
) {
    val ext = LocalNexSendColors.current
    val shape = RoundedCornerShape(24.dp)
    val rimTop = if (ext.isDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.82f)
    val rimBottom = if (ext.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.24f)
    val inkPrimary = if (ext.isDark) Color(0xFFF1F5FF) else Color(0xFF0F1B33)
    val inkMuted = if (ext.isDark) Color(0xFFBACAE6) else Color(0xFF425474)

    Box(
        modifier = modifier
            .shadow(
                elevation = if (ext.isDark) 6.dp else 8.dp,
                shape = shape,
                clip = false,
                ambientColor = accentColor.copy(alpha = 0.22f)
            )
            .nexSendPressable(onClick = onClick, pressedScale = 0.955f)
            .clip(shape)
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(toneTop, toneBottom)))
                val glowCenter = Offset(size.width * 0.86f, size.height * 0.12f)
                val glowRadius = size.maxDimension * 0.78f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (ext.isDark) 0.12f else 0.48f),
                            Color.Transparent
                        ),
                        center = glowCenter,
                        radius = glowRadius
                    ),
                    radius = glowRadius,
                    center = glowCenter
                )
            }
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(rimTop, rimBottom)),
                shape = shape
            )
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor.copy(alpha = if (ext.isDark) 0.26f else 0.16f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = 12.dp, y = (-6).dp)
                .size(64.dp)
                .rotate(-12f)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (ext.isDark) accentColor.copy(alpha = 0.24f)
                            else Color.White.copy(alpha = 0.76f)
                        )
                        .border(
                            1.dp,
                            Color.White.copy(alpha = if (ext.isDark) 0.18f else 0.90f),
                            RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(accentColor)
                            .border(1.5.dp, Color.White, CircleShape)
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Floating frosted glass capsule Snackbar host rising smoothly above the dock.
 */
@Composable
fun NexSendSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    SnackbarHost(
        hostState = hostState,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        snackbar = { data: SnackbarData ->
            val ext = LocalNexSendColors.current
            val policy = LocalMotionPolicy.current
            val appear = remember(data) { Animatable(if (policy.reduceMotion) 1f else 0f) }

            LaunchedEffect(data, policy.reduceMotion) {
                if (policy.reduceMotion) {
                    appear.snapTo(1f)
                } else {
                    appear.animateTo(1f, NexSendMotion.fineFloatSpring())
                }
            }

            val capsuleShape = RoundedCornerShape(999.dp)
            val frostBg = when {
                ext.isAmoled -> Color(0xFF0C0D12).copy(alpha = 0.97f)
                ext.isDark -> Color(0xFF101C3A).copy(alpha = 0.94f)
                else -> Color(0xFFF6FAFF).copy(alpha = 0.95f)
            }
            val rimTop = when {
                ext.isAmoled -> Color.White.copy(alpha = 0.16f)
                ext.isDark -> Color(0xFF93C5FD).copy(alpha = 0.34f)
                else -> Color.White.copy(alpha = 0.96f)
            }
            val rimBottom = if (ext.isDark) Color(0xFF3B82F6).copy(alpha = 0.16f) else Color(0xFF1663FF).copy(alpha = 0.16f)
            val ink = if (ext.isDark) Color(0xFFF1F5FF) else Color(0xFF0F1B33)

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .graphicsLayer {
                            val p = appear.value.coerceIn(0f, 1.05f)
                            translationY = (1f - p) * 20.dp.toPx()
                            alpha = p.coerceIn(0f, 1f)
                            val s = 0.95f + 0.05f * p
                            scaleX = s
                            scaleY = s
                        }
                        .widthIn(max = 520.dp)
                        .shadow(
                            elevation = 16.dp,
                            shape = capsuleShape,
                            clip = false,
                            ambientColor = Color(0xFF1663FF).copy(alpha = 0.24f)
                        )
                        .clip(capsuleShape)
                        .background(frostBg)
                        .border(1.dp, Brush.verticalGradient(listOf(rimTop, rimBottom)), capsuleShape)
                        .padding(
                            start = 12.dp,
                            end = if (data.visuals.actionLabel != null) 6.dp else 18.dp,
                            top = 8.dp,
                            bottom = 8.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF1663FF), Color(0xFF5298FF))
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "N",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                    }
                    Text(
                        text = data.visuals.message,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val actionLabel = data.visuals.actionLabel
                    if (!actionLabel.isNullOrBlank()) {
                        Spacer(Modifier.width(2.dp))
                        Surface(
                            shape = capsuleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.nexSendPressable(onClick = { data.performAction() })
                        ) {
                            Text(
                                text = actionLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }
        }
    )
}
