package app.nexsend.ui.glass

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.clear
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(24.dp),
    surface: Color = Color.Unspecified,
    blur: Dp = GlassSettings.style.blur,
    style: GlassStyle = GlassSettings.style,
    backdrop: Backdrop = LocalBackdrop.current,
    elevation: Dp = 10.dp,
    highlightColor: Color? = null,
    useRim: Boolean = true,
): Modifier {
    val c = clear
    val luminance = LocalGlassLuminance.current
    val resolvedSurface = if (surface == Color.Unspecified) {
        glassTint(style, c, Color.Unspecified)
    } else {
        surface
    }

    if (backdrop == emptyBackdrop() || (style.blur <= 0.dp && style.refraction <= 0.dp)) {
        return this
            .shadow(if (c.isDark) 0.dp else elevation, shape, clip = false)
            .clip(shape)
            .background(if (surface == Color.Unspecified) resolvedSurface else surface, shape)
            .then(
                if (useRim) {
                    val rimAlpha = style.specular.coerceIn(0.25f, 1f)
                    Modifier.border(
                        width = 1.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                (highlightColor ?: c.rim).let { it.copy(alpha = (it.alpha * rimAlpha).coerceIn(0f, 1f)) },
                                (highlightColor ?: c.rim).let { it.copy(alpha = (it.alpha * 0.25f * rimAlpha).coerceIn(0f, 1f)) },
                            ),
                        ),
                        shape = shape,
                    )
                } else Modifier,
            )
    }

    return this.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            if (glassShaderAvailable && (style.blur > 0.dp || style.refraction > 0.dp)) {
                adaptiveGlassEffects(style, luminance, blur)
            } else {
                glassEffects(style.copy(refraction = 0.dp, lensHeight = 0.dp), blur)
            }
        },
        highlight = if (!useRim) null else {
            {
                Highlight(
                    width = 1.dp,
                    alpha = (0.48f * style.specular).coerceAtMost(0.75f),
                    style = HighlightStyle.Default(
                        color = highlightColor ?: Color.White.copy(alpha = style.specular.coerceIn(0f, 1f)),
                        blendMode = luminance.blendMode(c),
                    ),
                )
            }
        },
        shadow = {
            if (c.isDark) {
                Shadow(radius = elevation, color = Color.Black.copy(alpha = 0.26f))
            } else {
                Shadow(radius = elevation, color = Color.Black.copy(alpha = 0.08f))
            }
        },
        onDrawSurface = {
            drawRect(resolvedSurface)
        },
    )
}

@Composable
fun GlassCard(
    shape: Shape = RoundedCornerShape(24.dp),
    modifier: Modifier = Modifier,
    surface: Color = Color.Unspecified,
    blur: Dp = GlassSettings.style.blur,
    style: GlassStyle = GlassSettings.style,
    elevation: Dp = 10.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = clear
    Box(
        modifier
            .glass(
                shape = shape,
                surface = surface,
                blur = blur,
                style = style,
                elevation = elevation,
            ),
    ) {
        CompositionLocalProvider(LocalContentColor provides c.ink) {
            content()
        }
    }
}

@Composable
fun GlassHost(
    modifier: Modifier = Modifier,
    underlay: @Composable BoxScope.() -> Unit,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val backdrop = rememberLayerBackdrop()
    Box(modifier) {
        Box(Modifier.layerBackdrop(backdrop)) { underlay() }
        CompositionLocalProvider(LocalBackdrop provides backdrop) {
            overlay()
        }
    }
}

@Composable
fun Modifier.wash(shape: Shape = RoundedCornerShape(24.dp), tint: Color = Color.Unspecified): Modifier {
    val c = clear
    val style = GlassSettings.style
    val clarityDelta = ((style.tintOpacity - 0.14f) * 0.72f).coerceIn(-0.22f, 0.22f)
    val bg = when {
        tint != Color.Unspecified -> tint
        c.isAmoled -> Color(0xFF10131E).copy(alpha = (0.86f + clarityDelta * 0.45f).coerceIn(0.66f, 0.96f))
        c.isDark -> Color(0xFF1E2244).copy(alpha = (0.58f + clarityDelta).coerceIn(0.32f, 0.86f))
        else -> Color.White.copy(alpha = (0.52f + clarityDelta).coerceIn(0.28f, 0.82f))
    }
    val edgeAlpha = if (c.isDark) 0.14f else 0.72f
    val edge = Color.White.copy(alpha = (edgeAlpha * style.specular.coerceIn(0.45f, 1.25f)).coerceIn(0.06f, 0.92f))
    return this
        .clip(shape)
        .background(bg, shape)
        .border(
            width = 1.dp,
            brush = Brush.verticalGradient(listOf(edge, edge.copy(alpha = edge.alpha * 0.28f))),
            shape = shape,
        )
}

@Composable
fun washPanel(shape: Shape = RoundedCornerShape(22.dp), modifier: Modifier = Modifier): Modifier =
    modifier.wash(shape = shape)

@Composable
fun WashPanel(
    shape: Shape = RoundedCornerShape(22.dp),
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = clear
    Box(modifier.wash(shape = shape)) {
        CompositionLocalProvider(LocalContentColor provides c.ink) {
            content()
        }
    }
}

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    elevated: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    GlassCard(
        shape = shape,
        modifier = modifier,
        elevation = if (elevated) 10.dp else 4.dp,
        content = content,
    )
}

fun Modifier.pressable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    scale: Float = 0.97f,
    feel: Feel = Feel.Tap,
    role: Role? = null,
    onLongClick: (() -> Unit)? = null,
): Modifier = composed {
    val reduce = LocalMotionPolicy.current.reduceMotion
    val playFeel = rememberFeel()
    val scaleAnim = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val interactionSource = remember { MutableInteractionSource() }
    val highlight = remember(scope) { InteractiveHighlight(scope) }

    val targetScale = if (reduce) 1f else scale
    val interactionModifier = if (onLongClick != null) {
        Modifier
            .then(if (enabled && !reduce) highlight.modifier else Modifier)
            .pointerInput(enabled, onClick, onLongClick) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = { offset ->
                        val pressStart = SystemClock.uptimeMillis()
                        val press = PressInteraction.Press(offset)
                        interactionSource.emit(press)
                        if (!reduce) {
                            scope.launch { scaleAnim.animateTo(targetScale, Fluid.pressIn()) }
                        }
                        val released = tryAwaitRelease()
                        val held = SystemClock.uptimeMillis() - pressStart
                        val remain = (GlassMotion.MinPressMillis - held).coerceAtLeast(0L)
                        if (remain > 0L) delay(remain)
                        interactionSource.emit(
                            if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press),
                        )
                        if (!reduce) {
                            scope.launch { scaleAnim.animateTo(1f, Fluid.pressOut()) }
                        }
                    },
                    onLongPress = {
                        playFeel(Feel.Nudge)
                        onLongClick()
                    },
                    onTap = { pos ->
                        LastTouch.record(pos.x, pos.y)
                        playFeel(feel)
                        onClick()
                    },
                )
            }
    } else {
        Modifier
            .then(if (enabled && !reduce) highlight.modifier else Modifier)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitPointerEvent()
                        if (down.changes.any { it.pressed }) {
                            val t0 = SystemClock.uptimeMillis()
                            if (!reduce) scope.launch { scaleAnim.animateTo(targetScale, Fluid.pressIn()) }
                            while (true) {
                                val up = awaitPointerEvent()
                                if (up.changes.none { it.pressed }) break
                            }
                            val held = SystemClock.uptimeMillis() - t0
                            scope.launch {
                                val remain = (GlassMotion.MinPressMillis - held).coerceAtLeast(0L)
                                if (remain > 0L) delay(remain)
                                scaleAnim.animateTo(1f, Fluid.pressOut())
                            }
                        }
                    }
                }
            }
            .clickable(
                enabled = enabled,
                role = role,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    playFeel(feel)
                    onClick()
                },
            )
    }

    this
        .graphicsLayer {
            val s = scaleAnim.value
            scaleX = s
            scaleY = s
        }
        .then(if (enabled && !reduce) highlight.drawBehindModifier else Modifier)
        .then(interactionModifier)
}

@Composable
fun GlassIcon(
    tint: Color,
    size: Dp = 44.dp,
    shape: Shape = RoundedCornerShape(13.dp),
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(tint.copy(alpha = 0.24f), tint.copy(alpha = 0.12f)),
                    start = Offset.Zero,
                    end = Offset(80f, 80f),
                ),
            )
            .border(1.dp, tint.copy(alpha = 0.34f), shape),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides tint) {
            content()
        }
    }
}

@Composable
fun BentoRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(modifier, content = content)
}
