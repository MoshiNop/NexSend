package app.nexsend.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.ui.glass.Aurora
import app.nexsend.ui.glass.AuroraMoods
import app.nexsend.ui.glass.Feel
import app.nexsend.ui.glass.Fluid
import app.nexsend.ui.glass.pressable
import app.nexsend.ui.glass.glass
import app.nexsend.ui.glass.wash
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
import app.nexsend.ui.glass.AuroraMood as GlassAuroraMood

val LocalNexSendSnackbarHostState = staticCompositionLocalOf<SnackbarHostState?> { null }

enum class AuroraMood {
    Home, Files, Transfer, Connect, Settings;

    fun toGlassMood(): GlassAuroraMood = when (this) {
        Home -> AuroraMoods.Home
        Files -> AuroraMoods.Files
        Transfer -> AuroraMoods.Transfer
        Connect -> AuroraMoods.Connect
        Settings -> AuroraMoods.Settings
    }
}

@Immutable
data class ConnectedRadii(
    val outer: Dp = 22.dp,
    val inner: Dp = 8.dp,
)

fun connectedTileShape(
    index: Int,
    count: Int,
    radii: ConnectedRadii = ConnectedRadii(),
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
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
            bottomEnd = startBottom,
        )
    } else {
        RoundedCornerShape(
            topStart = startTop,
            topEnd = endTop,
            bottomStart = startBottom,
            bottomEnd = endBottom,
        )
    }
}

@Composable
fun NexSendAuroraBackdrop(
    mood: AuroraMood,
    modifier: Modifier = Modifier,
    isAmoled: Boolean = false,
) {
    Aurora(mood = mood.toGlassMood(), modifier = modifier)
}

@Composable
fun Modifier.nexSendPressable(
    onClick: () -> Unit,
    pressedScale: Float = 0.968f,
    enableHaptics: Boolean = true,
    enabled: Boolean = true,
    role: Role? = null,
): Modifier = pressable(
    onClick = onClick,
    enabled = enabled,
    scale = pressedScale,
    feel = if (enableHaptics) Feel.Tap else Feel.Tap,
    role = role,
)

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    containerColor: Color = Color.Unspecified,
    borderColor: Color = Color.Unspecified,
    elevation: Dp = 10.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = clear
    val useGlass = containerColor == Color.Unspecified
    if (useGlass) {
        Box(
            modifier = modifier.glass(
                shape = shape,
                elevation = elevation,
                highlightColor = if (borderColor == Color.Unspecified) null else borderColor,
            ),
            content = content,
        )
    } else {
        val rim = if (borderColor == Color.Unspecified) c.rim else borderColor
        Box(
            modifier = modifier
                .shadow(if (c.isAmoled) 0.dp else elevation, shape, clip = false)
                .clip(shape)
                .background(containerColor, shape)
                .border(
                    1.dp,
                    Brush.verticalGradient(listOf(rim, rim.copy(alpha = rim.alpha * 0.3f))),
                    shape,
                ),
            content = content,
        )
    }
}

@Composable
fun WashCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    containerColor: Color = Color.Unspecified,
    borderColor: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = clear
    if (containerColor == Color.Unspecified && borderColor == Color.Unspecified) {
        Box(modifier = modifier.wash(shape = shape), content = content)
    } else {
        val bg = if (containerColor == Color.Unspecified) c.frost else containerColor
        val rim = if (borderColor == Color.Unspecified) c.hair else borderColor
        Box(
            modifier = modifier
                .clip(shape)
                .background(bg, shape)
                .border(1.dp, rim, shape),
            content = content,
        )
    }
}

@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified,
    borderColor: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = clear
    val bg = if (containerColor == Color.Unspecified) c.glass else containerColor
    val rim = if (borderColor == Color.Unspecified) c.rim else borderColor
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg, CircleShape)
            .border(1.dp, rim, CircleShape),
        content = content,
    )
}

@Composable
fun GlassCircle(
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified,
    borderColor: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = clear
    val bg = if (containerColor == Color.Unspecified) c.glass else containerColor
    val rim = if (borderColor == Color.Unspecified) c.rim else borderColor
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg, CircleShape)
            .border(1.dp, rim, CircleShape),
        content = content,
    )
}

@Composable
fun rememberConnectedTileShape(index: Int, count: Int, radii: ConnectedRadii = ConnectedRadii()): Shape {
    val dir = LocalLayoutDirection.current
    return remember(index, count, radii, dir) {
        connectedTileShape(index, count, radii, dir)
    }
}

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
    isActive: Boolean = false,
) {
    val c = clear
    val shape = RoundedCornerShape(26.dp)
    val rimEdge = if (c.isDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.78f)

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 68.dp)
            .clip(shape)
            .nexSendPressable(onClick = onClick, pressedScale = 0.965f)
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(toneTop, toneBottom)))
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accentColor.copy(alpha = 0.16f), Color.Transparent),
                        center = Offset(size.width * 0.88f, size.height * 0.88f),
                        radius = size.maxDimension * 0.7f,
                    ),
                )
            }
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(rimEdge, rimEdge.copy(alpha = rimEdge.alpha * 0.25f))),
                shape = shape,
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor.copy(alpha = if (c.isDark) 0.16f else 0.11f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = 10.dp, y = (-4).dp)
                .size(56.dp)
                .rotate(-12f),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (c.isDark) accentColor.copy(alpha = 0.22f)
                            else Color.White.copy(alpha = 0.82f),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(Candy.Lime)
                            .border(1.5.dp, Color.White, CircleShape),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = ClearType.item.copy(fontWeight = FontWeight.Bold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = ClearType.sub.copy(fontSize = 12.sp),
                    color = c.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun NexSendSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(
        hostState = hostState,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        snackbar = { data: SnackbarData ->
            val c = clear
            val policy = LocalMotionPolicy.current
            val appear = remember(data) { Animatable(if (policy.reduceMotion) 1f else 0f) }

            LaunchedEffect(data, policy.reduceMotion) {
                if (policy.reduceMotion) appear.snapTo(1f)
                else appear.animateTo(1f, Fluid.follow(bounceScale = 1.05f))
            }

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .graphicsLayer {
                            val p = appear.value.coerceIn(0f, 1.05f)
                            translationY = (1f - p) * 18.dp.toPx()
                            alpha = p.coerceIn(0f, 1f)
                        }
                        .widthIn(max = 520.dp)
                        .shadow(14.dp, CircleShape)
                        .clip(CircleShape)
                        .background(c.frost, CircleShape)
                        .border(1.dp, c.rim, CircleShape)
                        .padding(
                            start = 12.dp,
                            end = if (data.visuals.actionLabel != null) 8.dp else 18.dp,
                            top = 10.dp,
                            bottom = 10.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Candy.Sky),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "N",
                            style = ClearType.label.copy(fontWeight = FontWeight.ExtraBold),
                            color = Color.White,
                        )
                    }
                    Text(
                        text = data.visuals.message,
                        style = ClearType.chip.copy(fontWeight = FontWeight.Medium),
                        color = c.ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    val actionLabel = data.visuals.actionLabel
                    if (!actionLabel.isNullOrBlank()) {
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(CircleShape)
                                .background(Candy.Sky)
                                .nexSendPressable(onClick = { data.performAction() })
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = actionLabel,
                                style = ClearType.label,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
    )
}
