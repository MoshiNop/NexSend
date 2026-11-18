package app.nexsend.ui.design

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.LocalNexSendColors
import kotlinx.coroutines.delay

val LocalNexSendSnackbarHostState = staticCompositionLocalOf<SnackbarHostState?> { null }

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

/**
 * Zero-allocation ambient backdrop drawn strictly via `Modifier.drawWithCache` radial gradients
 * derived from `MaterialTheme.colorScheme`, honoring `#000000` AMOLED black.
 */
@Composable
fun NexSendAuroraBackdrop(
    mood: AuroraMood,
    isAmoled: Boolean,
    modifier: Modifier = Modifier
) {
    if (isAmoled) {
        Box(modifier = modifier.background(Color.Black))
        return
    }

    val scheme = MaterialTheme.colorScheme
    val ext = LocalNexSendColors.current
    val policy = LocalMotionPolicy.current
    val baseColor = scheme.background

    val glowAlpha1 = if (ext.isDark) 0.16f else 0.18f
    val targetGlow1 = when (mood) {
        AuroraMood.Home -> scheme.primary.copy(alpha = glowAlpha1)
        AuroraMood.Files -> scheme.secondary.copy(alpha = glowAlpha1)
        AuroraMood.Transfer -> scheme.tertiary.copy(alpha = glowAlpha1)
        AuroraMood.Connect -> scheme.primary.copy(alpha = glowAlpha1 * 0.9f)
        AuroraMood.Settings -> scheme.secondary.copy(alpha = glowAlpha1 * 0.8f)
    }
    val glow1 by animateColorAsState(
        targetValue = targetGlow1,
        animationSpec = if (policy.reduceMotion) snap() else tween(durationMillis = 600, easing = NexSendMotion.SoftEasing),
        label = "auroraGlow1"
    )
    val glow2 = scheme.tertiaryContainer.copy(alpha = if (ext.isDark) 0.14f else 0.28f)

    Box(
        modifier = modifier.drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val maxDim = size.maxDimension.coerceAtLeast(1f)
            val brush1 = Brush.radialGradient(
                colors = listOf(glow1, Color.Transparent),
                center = Offset(w * 0.18f, h * 0.08f),
                radius = maxDim * 0.72f
            )
            val brush2 = Brush.radialGradient(
                colors = listOf(glow2, Color.Transparent),
                center = Offset(w * 0.88f, h * 0.86f),
                radius = maxDim * 0.68f
            )
            onDrawBehind {
                drawRect(color = baseColor)
                drawRect(brush = brush1)
                drawRect(brush = brush2)
            }
        }
    )
}

/**
 * Standard Material 3 interactive modifier preserving `LocalIndication.current` (`ripple()` + visible
 * keyboard/Chromebook/D-Pad focus rings) and gating haptics on `LocalHapticsEnabled`.
 */
fun Modifier.nexSendPressable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    pressedScale: Float = 0.975f,
    enableHaptics: Boolean = true,
    role: Role = Role.Button
): Modifier = composed {
    val policy = LocalMotionPolicy.current
    val haptic = LocalHapticFeedback.current
    val hapticsAllowed = LocalHapticsEnabled.current
    val indication = LocalIndication.current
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
            indication = indication,
            enabled = enabled,
            role = role
        ) {
            if (enableHaptics && hapticsAllowed) {
                NexSendHaptics.tap(haptic, enabled = true)
            }
            onClick()
        }
}

/**
 * Elevated Material 3 container derived from `MaterialTheme.colorScheme`.
 */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    elevation: Dp = 6.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val ext = LocalNexSendColors.current
    val effectiveElevation = if (ext.isAmoled) 0.dp else elevation
    Surface(
        modifier = modifier.shadow(
            elevation = effectiveElevation,
            shape = shape,
            clip = false,
            ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        ),
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp
    ) {
        Box(content = content)
    }
}

/**
 * Lightweight Material 3 surface optimized for scrollable lists.
 */
@Composable
fun WashCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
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
 * Tonal Material 3 bento action tile honoring Dynamic Color and AMOLED.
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
    val shape = RoundedCornerShape(22.dp)
    val rimColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (ext.isAmoled) 0.85f else 0.65f)
    val inkPrimary = MaterialTheme.colorScheme.onSurface
    val inkMuted = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 64.dp)
            .clip(shape)
            .nexSendPressable(onClick = onClick, pressedScale = 0.965f)
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(toneTop, toneBottom)))
            }
            .border(width = 1.dp, color = rimColor, shape = shape)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor.copy(alpha = if (ext.isDark) 0.18f else 0.12f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = 10.dp, y = (-4).dp)
                .size(56.dp)
                .rotate(-12f)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            if (ext.isDark) accentColor.copy(alpha = 0.20f)
                            else MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.82f)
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
                            .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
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
 * Semantic Material 3 capsule Snackbar host honoring Dynamic Color, AMOLED, and sheet overlays.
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
            val scheme = MaterialTheme.colorScheme
            val appear = remember(data) { Animatable(if (policy.reduceMotion) 1f else 0f) }

            LaunchedEffect(data, policy.reduceMotion) {
                if (policy.reduceMotion) {
                    appear.snapTo(1f)
                } else {
                    appear.animateTo(1f, NexSendMotion.fineFloatSpring())
                }
            }

            val capsuleShape = RoundedCornerShape(24.dp)
            val containerBg = if (ext.isAmoled) Color(0xFF141720) else scheme.inverseSurface
            val contentInk = if (ext.isAmoled) Color(0xFFF1F5F9) else scheme.inverseOnSurface

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier
                        .graphicsLayer {
                            val p = appear.value.coerceIn(0f, 1.05f)
                            translationY = (1f - p) * 18.dp.toPx()
                            alpha = p.coerceIn(0f, 1f)
                        }
                        .widthIn(max = 540.dp),
                    shape = capsuleShape,
                    color = containerBg,
                    tonalElevation = 6.dp,
                    shadowElevation = 10.dp,
                    border = if (ext.isAmoled) BorderStroke(1.dp, scheme.outlineVariant) else null
                ) {
                    Row(
                        modifier = Modifier.padding(
                            start = 12.dp,
                            end = if (data.visuals.actionLabel != null) 8.dp else 16.dp,
                            top = 10.dp,
                            bottom = 10.dp
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(scheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "N",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = scheme.onPrimary
                            )
                        }
                        Text(
                            text = data.visuals.message,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = contentInk,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        val actionLabel = data.visuals.actionLabel
                        if (!actionLabel.isNullOrBlank()) {
                            Spacer(Modifier.width(4.dp))
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = scheme.inversePrimary,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 36.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .nexSendPressable(onClick = { data.performAction() })
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = actionLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = scheme.onPrimaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    )
}
