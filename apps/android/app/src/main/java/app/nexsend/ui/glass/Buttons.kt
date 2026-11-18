package app.nexsend.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow

@Composable
fun Modifier.glassControl(
    onClick: () -> Unit,
    enabled: Boolean = true,
    feel: Feel = Feel.Tap,
    role: Role = Role.Button,
    surface: Color = Color.Unspecified,
    blur: Dp = 14.dp,
    elevation: Dp = 10.dp,
    backdrop: Backdrop = LocalBackdrop.current,
    onLongPress: (() -> Unit)? = null,
): Modifier {
    val c = clear
    val reduce = LocalMotionPolicy.current.reduceMotion
    val playFeel = rememberFeel()
    val scope = rememberCoroutineScope()
    val jelly = rememberJellyPress()
    val highlight = remember(scope) { InteractiveHighlight(scope) }
    val luminance = LocalGlassLuminance.current
    val style = GlassSettings.style
    val tintScale = (0.55f + style.tintOpacity * 1.1f).coerceIn(0.42f, 1.15f)
    val resolvedSurface = when {
        surface != Color.Unspecified -> if (enabled) surface else surface.copy(alpha = 0.42f)
        c.isAmoled -> Color(0xFF1A1D2E).copy(alpha = if (enabled) (0.78f * tintScale).coerceIn(0.28f, 0.90f) else 0.48f)
        c.isDark -> Color(0xFF262A4C).copy(alpha = if (enabled) (0.50f * tintScale).coerceIn(0.18f, 0.76f) else 0.30f)
        else -> Color.White.copy(alpha = if (enabled) (0.50f * tintScale).coerceIn(0.18f, 0.76f) else 0.34f)
    }

    val useBackdropShader = backdrop != emptyBackdrop() &&
        glassShaderAvailable &&
        (style.blur > 0.dp || style.refraction > 0.dp)
    val rimAlpha = style.specular.coerceIn(0.4f, 1.25f)

    val base = if (!useBackdropShader) {
        this
            .clip(CircleShape)
            .background(resolvedSurface, CircleShape)
            .border(
                1.dp,
                if (c.isDark) Color.White.copy(alpha = if (enabled) (0.24f * rimAlpha).coerceAtMost(0.5f) else 0.14f)
                else Color.White.copy(alpha = if (enabled) (0.76f * rimAlpha).coerceAtMost(0.95f) else 0.48f),
                CircleShape,
            )
    } else {
        this.drawBackdrop(
            backdrop = backdrop,
            shape = { CircleShape },
            effects = {
                val effectiveBlur = style.blur.coerceAtMost(blur)
                adaptiveGlassEffects(style, luminance, effectiveBlur)
            },
            highlight = {
                Highlight(
                    width = 1.dp,
                    alpha = ((if (c.isDark) 0.42f else 0.72f) * rimAlpha).coerceAtMost(0.9f),
                    style = HighlightStyle.Default(
                        color = Color.White.copy(alpha = 0.85f),
                        blendMode = if (c.isDark) BlendMode.Plus else BlendMode.SrcOver,
                    ),
                )
            },
            shadow = { Shadow(radius = elevation, color = Color.Black.copy(alpha = if (c.isDark) 0.24f else 0.08f)) },
            onDrawSurface = { drawRect(resolvedSurface) },
        )
    }

    return base
        .graphicsLayer {
            jellyGlassTransform(jelly, reduce)
        }
        .then(if (enabled && !reduce) highlight.modifier else Modifier)
        .then(if (enabled && !reduce) highlight.drawBehindModifier else Modifier)
        .semantics { this.role = role }
        .jellyGlassPress(
            jelly = jelly,
            scope = scope,
            enabled = enabled,
            onLongPress = onLongPress?.let { cb -> { playFeel(Feel.Nudge); cb() } },
            onClick = { playFeel(feel); onClick() },
        )
}

@Composable
fun rememberBeat(trigger: Any?): Float {
    val reduce = LocalMotionPolicy.current.reduceMotion
    val anim = remember { Animatable(1f) }
    var seq by remember { mutableIntStateOf(0) }
    LaunchedEffect(trigger) {
        if (seq++ == 0 || reduce) return@LaunchedEffect
        anim.snapTo(1f)
        anim.animateTo(1.16f, Fluid.pressIn())
        anim.animateTo(1f, Fluid.follow(bounceScale = 1.15f))
    }
    return anim.value
}

@Composable
fun GlassBar(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .glass(shape = CircleShape, elevation = 12.dp)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

@Composable
fun GlassCircle(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    enabled: Boolean = true,
    surface: Color = Color.Unspecified,
    tint: Color? = null,
    feel: Feel = Feel.Tap,
    onLongPress: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = clear
    val fg = tint ?: c.ink
    Box(
        modifier
            .size(size)
            .glassControl(
                onClick = onClick,
                enabled = enabled,
                feel = feel,
                surface = surface,
                onLongPress = onLongPress,
            ),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            content()
        }
    }
}

@Composable
fun GlassPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    horizontalPadding: Dp = 14.dp,
    maxLines: Int = 2,
    feel: Feel = Feel.Tap,
) {
    val c = clear
    val surfaceColor = if (accent != null) accent else Color.Unspecified
    val contentColor = when {
        accent != null -> if (enabled) Color.White else Color.White.copy(alpha = 0.72f)
        else -> if (enabled) c.ink else c.ink.copy(alpha = 0.56f)
    }

    Row(
        modifier
            .defaultMinSize(minHeight = 46.dp)
            .glassControl(
                onClick = onClick,
                enabled = enabled,
                feel = feel,
                surface = surfaceColor,
            )
            .padding(horizontal = horizontalPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(7.dp))
            }
            Text(
                text = label,
                style = ClearType.chip,
                color = contentColor,
                textAlign = TextAlign.Center,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailing != null) {
                Spacer(Modifier.width(7.dp))
                trailing()
            }
        }
    }
}

@Composable
fun GlassChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    accent: Color = Candy.Chip,
    horizontalPadding: Dp = 14.dp,
    maxLines: Int = 2,
) {
    val c = clear
    val bg by animateColorAsState(
        targetValue = when {
            selected && accent == Candy.Chip -> Candy.Chip
            selected -> accent
            c.isAmoled -> Color(0xFF1D2032)
            c.isDark -> Color.White.copy(alpha = 0.14f)
            else -> Color.White.copy(alpha = 0.64f)
        },
        animationSpec = Fluid.fade(),
        label = "chipBg",
    )
    val fg = when {
        selected && accent == Candy.Chip -> Color(0xFF172033)
        selected -> Color.White
        else -> c.ink
    }
    val edge = when {
        selected -> Color.Transparent
        c.isDark -> Color.White.copy(alpha = 0.20f)
        else -> Color.White.copy(alpha = 0.76f)
    }

    Row(
        modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .border(1.dp, edge, CircleShape)
            .pressable(onClick = onClick, feel = Feel.Toggle, scale = 0.96f, role = Role.Tab)
            .padding(horizontal = horizontalPadding, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            leading?.invoke()
            Text(
                text = label,
                style = ClearType.chip,
                color = fg,
                textAlign = TextAlign.Center,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun BackArrow(color: Color = LocalContentColor.current, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier) {
        val stroke = 2.dp.toPx()
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.62f, h * 0.18f)
            lineTo(w * 0.28f, h * 0.50f)
            lineTo(w * 0.62f, h * 0.82f)
        }
        drawPath(path, color = color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun GlassBackButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    GlassCircle(onClick = onClick, modifier = modifier, size = 44.dp) {
        BackArrow()
    }
}

@Composable
fun PlusGlyph(color: Color = LocalContentColor.current, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier) {
        val stroke = 2.1.dp.toPx()
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = size.minDimension * 0.34f
        drawLine(color, Offset(cx - r, cy), Offset(cx + r, cy), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(cx, cy - r), Offset(cx, cy + r), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
fun FourDots(color: Color = LocalContentColor.current, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier) {
        val r = size.minDimension * 0.12f
        val offset = size.minDimension * 0.24f
        val cx = size.width / 2f
        val cy = size.height / 2f
        drawCircle(color, r, Offset(cx - offset, cy - offset))
        drawCircle(color, r, Offset(cx + offset, cy - offset))
        drawCircle(color, r, Offset(cx - offset, cy + offset))
        drawCircle(color, r, Offset(cx + offset, cy + offset))
    }
}
