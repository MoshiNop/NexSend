package app.nexsend.ui.soft

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.nexsend.ui.art.LocalScenery
import app.nexsend.ui.art.LocalSceneryPage
import app.nexsend.ui.art.PaperObject
import app.nexsend.ui.art.PaperObjectBanner
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.theme.LocalSoftMotion
import app.nexsend.ui.theme.LocalSoftWindowLayout
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Press feedback for every tappable surface: a Material state layer plus a slight press-in that
 * springs back. Apply it after `clip`, so the state layer takes the shape of the surface.
 */
fun Modifier.softPressable(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    haptic: Boolean = true,
    role: Role = Role.Button,
    onClick: () -> Unit,
): Modifier = composed {
    val reduced = LocalSoftMotion.current.reduced
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) pressedScale else 1f,
        animationSpec = if (pressed) tween(90) else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.78f),
        label = "soft_press_scale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            alpha = if (enabled) 1f else 0.42f
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = ripple(),
            role = role,
            onClick = {
                if (haptic) {
                    runCatching { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                }
                onClick()
            },
        )
}

/** Whether the page has finished arriving. What is scrolled into view later is simply there. */
@Stable
class PageArrival {
    var settled by mutableStateOf(false)
        internal set
}

val LocalPageArrival = staticCompositionLocalOf { PageArrival() }

/** Follows one visit of a page: its parts rise in during the first moments only. */
@Composable
fun rememberPageArrival(): PageArrival {
    val arrival = remember { PageArrival() }
    LaunchedEffect(arrival) {
        delay(700)
        arrival.settled = true
    }
    return arrival
}

/**
 * Subtle staggered vertical rise-in entrance for screen sections, disabled when Reduce Motion is on.
 */
@Composable
fun SoftRiseIn(
    index: Int = 0,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val arrival = LocalPageArrival.current
    val stands = LocalSoftMotion.current.reduced || remember { arrival.settled }
    if (stands) {
        Box(modifier = modifier) { content() }
        return
    }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        val delayMs = (index * 40L).coerceAtMost(320L)
        if (delayMs > 0L) delay(delayMs)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 600, easing = SoftEase),
        )
    }
    Box(
        modifier = modifier.graphicsLayer {
            alpha = progress.value
            translationY = (1f - progress.value) * 14.dp.toPx()
        },
    ) {
        content()
    }
}

/**
 * A lazy-list row that fades in when it is added, slides when the list reorders and fades out
 * when it goes. With Reduce Motion on, rows simply appear in place.
 */
@Composable
fun LazyItemScope.SoftAnimatedItem(content: @Composable () -> Unit) {
    val reduced = LocalSoftMotion.current.reduced
    Box(
        modifier = if (reduced) {
            Modifier
        } else {
            Modifier.animateItem(
                fadeInSpec = tween(durationMillis = 220, easing = LinearOutSlowInEasing),
                placementSpec = spring(
                    stiffness = Spring.StiffnessMediumLow,
                    dampingRatio = 0.9f,
                    visibilityThreshold = IntOffset.VisibilityThreshold,
                ),
                fadeOutSpec = tween(durationMillis = 140),
            )
        },
    ) {
        content()
    }
}

enum class SoftButtonVariant {
    Primary,
    Ink,
    Soft,
    Yellow,
    Glass,
    Danger,
    OnPastelInk,
    OnPastelWhite,
}

@Composable
fun SoftButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: SoftButtonVariant = SoftButtonVariant.Ink,
    large: Boolean = false,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    val s = soft
    // Primary and Ink are the filled main action; Soft is the outlined secondary one.
    val filled = variant == SoftButtonVariant.Primary ||
        variant == SoftButtonVariant.Ink ||
        variant == SoftButtonVariant.OnPastelInk
    val bg = when {
        filled -> s.accent
        variant == SoftButtonVariant.Glass -> Color.White.copy(alpha = 0.16f)
        else -> s.card
    }
    val fg = when (variant) {
        SoftButtonVariant.Primary, SoftButtonVariant.Ink, SoftButtonVariant.OnPastelInk -> s.onAccent
        SoftButtonVariant.Soft, SoftButtonVariant.OnPastelWhite -> s.ink
        SoftButtonVariant.Yellow -> s.warn
        SoftButtonVariant.Glass -> Color.White
        SoftButtonVariant.Danger -> s.bad
    }
    val edge = if (filled || variant == SoftButtonVariant.Glass) Color.Transparent else s.line
    val height = if (large) 52.dp else 46.dp
    val shape = CircleShape

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = height)
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, edge, shape)
            .softPressable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (large) 22.dp else 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(17.dp),
            )
        }
        // A label that does not fit its button shrinks a little, then wraps: it is never cut.
        SoftFitText(
            text = label,
            style = if (large) SoftType.buttonLarge else SoftType.button,
            color = fg,
            minScale = 0.86f,
            fallbackLines = 2,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

enum class SoftPillTone { Ink, Ghost, Canvas, Ok, SoftOrange, Bad }

/**
 * A pill. Without `onClick` it is a status tag: small capitals in a hairline outline. With
 * `onClick` it is a small button, and keeps the case of its label.
 */
@Composable
fun SoftPill(
    text: String,
    modifier: Modifier = Modifier,
    tone: SoftPillTone = SoftPillTone.Ink,
    onClick: (() -> Unit)? = null,
) {
    val s = soft
    val isButton = onClick != null
    val bg = if (tone == SoftPillTone.Ink) s.accent else s.card
    val fg = when (tone) {
        SoftPillTone.Ink -> s.onAccent
        SoftPillTone.Ghost, SoftPillTone.Canvas -> if (isButton) s.ink else s.ink2
        SoftPillTone.Ok -> s.ok
        SoftPillTone.SoftOrange -> if (isButton) s.ink else s.accentText
        SoftPillTone.Bad -> s.bad
    }
    val edge = when (tone) {
        SoftPillTone.Ink -> Color.Transparent
        SoftPillTone.Ok -> if (isButton) s.line else s.ok.copy(alpha = 0.5f)
        SoftPillTone.Bad -> if (isButton) s.line else s.bad.copy(alpha = 0.5f)
        SoftPillTone.SoftOrange -> if (isButton) s.line else s.accentLine
        else -> if (isButton) s.line else s.outline
    }
    val baseMod = modifier
        .heightIn(min = if (isButton) 36.dp else 24.dp)
        .clip(CircleShape)
        .background(bg, CircleShape)
        .border(1.dp, edge, CircleShape)
        .let { if (onClick != null) it.softPressable(onClick = onClick) else it }
        .padding(horizontal = if (isButton) 14.dp else 9.dp, vertical = 4.dp)

    Box(modifier = baseMod, contentAlignment = Alignment.Center) {
        Text(
            text = if (isButton) text else text.uppercase(),
            style = if (isButton) SoftType.chip else SoftType.pill,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SoftChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
) {
    val s = soft
    // A chip is a hairline pill; the chosen one turns into the black block.
    val bg by animateColorAsState(
        targetValue = if (selected) s.inverse else s.card,
        animationSpec = tween(220),
        label = "chip_bg",
    )
    val border by animateColorAsState(
        targetValue = if (selected) s.inverse else s.line,
        animationSpec = tween(220),
        label = "chip_border",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) s.onInverse else s.ink2,
        animationSpec = tween(220),
        label = "chip_fg",
    )
    val shape = CircleShape
    Row(
        modifier = modifier
            .heightIn(min = 38.dp)
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, border, shape)
            .softPressable(onClick = onClick, role = Role.Tab)
            .semantics { this.selected = selected }
            .padding(horizontal = 15.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
        SoftFitText(
            text = label,
            style = SoftType.chip,
            color = fg,
            minScale = 0.86f,
            fallbackLines = 2,
        )
    }
}

@Composable
fun SoftSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onPastel: Boolean = false,
    onCanvas: Boolean = false,
) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    val trackBg = when {
        onPastel -> s.ink.copy(alpha = if (s.isDark) 0.14f else 0.07f)
        onCanvas -> s.muted
        else -> s.muted
    }
    val count = options.size.coerceAtLeast(1)
    val gap = 2.dp
    val segmentHeight = 38.dp
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(trackBg, CircleShape)
            .border(1.dp, s.line, CircleShape)
            .padding(4.dp),
    ) {
        val segmentWidth = (maxWidth - gap * (count - 1)) / count
        val stepPx = with(LocalDensity.current) { (segmentWidth + gap).toPx() }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        // The chosen segment is one sheet that slides to its new place. It moves by
        // translation, so the slide never lays the row out again.
        val position by animateFloatAsState(
            targetValue = selectedIndex.coerceIn(0, count - 1).toFloat(),
            animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.8f),
            label = "segment_indicator",
        )
        if (selectedIndex in 0 until count) {
            Box(
                modifier = Modifier
                    .graphicsLayer { translationX = position * stepPx * (if (rtl) -1f else 1f) }
                    .size(width = segmentWidth, height = segmentHeight)
                    .clip(CircleShape)
                    .background(s.card, CircleShape)
                    .border(1.dp, s.line, CircleShape),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            options.forEachIndexed { idx, label ->
                val active = idx == selectedIndex
                val pillFg by animateColorAsState(
                    targetValue = if (active) s.ink else s.ink2,
                    animationSpec = tween(220),
                    label = "segment_fg",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(segmentHeight)
                        .clip(CircleShape)
                        .softPressable(onClick = { onSelect(idx) }, pressedScale = 0.97f, role = Role.Tab)
                        .semantics { this.selected = active }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SoftFitText(
                        text = label,
                        style = SoftType.chip,
                        color = pillFg,
                        minScale = 0.7f,
                    )
                }
            }
        }
    }
}

/**
 * One line of text that never loses its end: when the label is wider than its slot the type is
 * stepped down (to `minScale` of its size at most). If it is still too wide it wraps onto up to
 * `fallbackLines` lines, and only then is an ellipsis allowed.
 */
@Composable
fun SoftFitText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    minScale: Float = 0.78f,
    textAlign: TextAlign = TextAlign.Center,
    fallbackLines: Int = 1,
) {
    var scale by remember(text, style) { mutableStateOf(1f) }
    var wrap by remember(text, style) { mutableStateOf(false) }
    var settled by remember(text, style) { mutableStateOf(false) }
    Text(
        text = text,
        style = style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight * scale),
        color = color,
        maxLines = if (wrap) fallbackLines else 1,
        softWrap = wrap,
        textAlign = textAlign,
        overflow = if (settled) TextOverflow.Ellipsis else TextOverflow.Clip,
        onTextLayout = { result ->
            if (!settled) {
                if (result.didOverflowWidth && scale > minScale) {
                    scale = (scale - 0.06f).coerceAtLeast(minScale)
                } else {
                    if (result.didOverflowWidth && fallbackLines > 1) wrap = true
                    settled = true
                }
            } else if (
                result.lineCount > 0 &&
                result.isLineEllipsized(result.lineCount - 1) &&
                (scale > minScale || (!wrap && fallbackLines > 1))
            ) {
                // The slot got narrower after the label had settled: fit it again.
                settled = false
            }
        },
        modifier = modifier.drawWithContent { if (settled) drawContent() },
    )
}

@Composable
fun SoftSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    enabled: Boolean = true,
    contentDesc: String? = null,
) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    // A pill track and a round thumb that springs across with a little overshoot.
    val width = 46.dp
    val height = 28.dp
    val inset = 3.dp
    val thumb = height - inset * 2
    val travelPx = with(LocalDensity.current) { (width - inset * 2 - thumb).toPx() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val position by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.62f),
        label = "switch_thumb",
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) s.accent else s.track,
        animationSpec = tween(240),
        label = "switch_track",
    )
    val thumbColor = if (s.isDark) Color(0xFFF6F4EE) else Color.White
    val haptics = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = width, minHeight = if (compact) 36.dp else 40.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.42f }
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onValueChange = { next ->
                    runCatching { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                    onCheckedChange(next)
                },
            )
            .semantics {
                if (contentDesc != null) contentDescription = contentDesc
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = width, height = height)
                .clip(CircleShape)
                .background(trackColor, CircleShape)
                .padding(inset),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .graphicsLayer { translationX = position * travelPx * (if (rtl) -1f else 1f) }
                    .size(thumb)
                    .shadow(1.dp, CircleShape)
                    .background(thumbColor, CircleShape),
            )
        }
    }
}

/** A surface with the hairline edge that every card and control shares. */
fun Modifier.softSurface(color: Color, shape: Shape, edge: Color): Modifier =
    this
        .clip(shape)
        .background(color, shape)
        .border(1.dp, edge, shape)

/**
 * The small capital label: a section heading or a caption under a figure. Capitals are for a
 * few words only. A phrase, a question or the name of a field is written with `caps` off, in
 * normal letters. Screen readers get the text as it was given.
 */
@Composable
fun SoftLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = soft.ink2,
    caps: Boolean = true,
    maxLines: Int = 3,
    textAlign: TextAlign? = null,
) {
    Text(
        text = if (caps) text.uppercase() else text,
        style = if (caps) SoftType.label else SoftType.meta.copy(fontWeight = FontWeight.Medium),
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = if (caps) modifier.semantics { contentDescription = text } else modifier,
    )
}

/** A small capital label with a status tag at the end of its line. */
@Composable
fun SoftTextWithPill(
    label: String,
    pill: String,
    modifier: Modifier = Modifier,
    tone: SoftPillTone = SoftPillTone.Ghost,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SoftLabel(text = label, modifier = Modifier.weight(1f), maxLines = 2)
        SoftPill(text = pill, tone = tone)
    }
}

/**
 * The title of a screen, set large and light. `muted` continues it on the next line in the
 * quiet ink, as in "Share / anything."
 */
@Composable
fun SoftScreenTitle(
    title: String,
    modifier: Modifier = Modifier,
    muted: String? = null,
    large: Boolean = false,
) {
    val s = soft
    val style = if (large) SoftType.display else SoftType.screenTitle
    // One block of text, so the two lines sit as close as the type asks.
    val text = buildAnnotatedString {
        append(title)
        if (muted != null) {
            append("\n")
            withStyle(SpanStyle(color = s.ink2)) { append(muted) }
        }
    }
    var scale by remember(title, muted) { mutableStateOf(1f) }
    val scenery = LocalScenery.current
    val page = LocalSceneryPage.current
    Text(
        text = text,
        style = style.copy(
            fontSize = style.fontSize * scale,
            lineHeight = style.lineHeight * scale,
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.None,
            ),
        ),
        color = s.ink,
        // A title too wide for a narrow screen or large type steps down until it fits.
        onTextLayout = { result ->
            val lines = if (muted != null) 2 else 1
            if (result.lineCount > lines && scale > 0.6f) {
                scale = (scale - 0.08f).coerceAtLeast(0.6f)
            } else {
                scenery?.titleEndsAt(page, (0 until result.lineCount).maxOf { result.getLineRight(it) })
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 8.dp)
            .semantics { heading() },
    )
}

/**
 * The line that opens a screen: a short status in small capitals at the start, with an
 * optional live dot, and the screen's round buttons at the end.
 */
@Composable
fun SoftStatusBar(
    status: String,
    modifier: Modifier = Modifier,
    live: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (live) SoftLiveDot()
            SoftLabel(text = status, maxLines = 2)
        }
        actions()
    }
}

/** A small green dot with a soft halo: this device, or a link, is live. */
@Composable
fun SoftLiveDot(modifier: Modifier = Modifier, color: Color = soft.ok) {
    Box(
        modifier = modifier
            .size(12.dp)
            .background(color.copy(alpha = 0.22f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(color, CircleShape),
        )
    }
}

@Composable
fun SoftCard(
    modifier: Modifier = Modifier,
    backgroundColor: Color = soft.card,
    shape: Shape = RoundedCornerShape(26.dp),
    contentPadding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val s = soft
    val edge = if (backgroundColor == s.accentSoft) s.accentLine else s.line
    Column(
        modifier = modifier
            .fillMaxWidth()
            .softSurface(backgroundColor, shape, edge)
            .padding(contentPadding),
        content = content,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoftSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SoftLabel(
            text = title,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .padding(end = 8.dp)
                .semantics { heading() },
        )
        if (trailing != null) {
            Box(modifier = Modifier.align(Alignment.CenterVertically)) { trailing() }
        }
    }
}

@Composable
fun SoftGroupHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    SoftLabel(
        text = title,
        modifier = modifier
            .padding(start = 4.dp, top = 16.dp, bottom = 2.dp)
            .semantics { heading() },
    )
}

@Composable
fun SoftSettingGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .softSurface(soft.card, shape, soft.line),
        content = content,
    )
}

/** The rule between two rows of a grouped list: a hairline, inset at the start. */
@Composable
fun SoftSettingDivider() {
    HorizontalDivider(
        color = soft.line,
        thickness = 1.dp,
        modifier = Modifier.padding(start = 16.dp),
    )
}

/** An icon on the tone of its kind: a rounded square with a faint ring of the same hue. */
@Composable
fun SoftIconBox(
    icon: ImageVector,
    background: Color,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
) {
    val shape = RoundedCornerShape(size * 0.31f)
    Box(
        modifier = modifier
            .size(size)
            .softSurface(background, shape, tint.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.48f))
    }
}

@Composable
fun SoftSettingRow(
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    /** A picture in place of the icon, such as the device the row is about. */
    picture: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit = {
        Icon(
            imageVector = LucideIcons.ChevronRight,
            contentDescription = null,
            tint = soft.ink3,
            modifier = Modifier.size(17.dp),
        )
    },
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .let { if (onClick != null) it.softPressable(pressedScale = 0.99f, onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        if (picture != null) picture() else SoftIconBox(icon = icon, background = iconBg, tint = iconTint, size = 38.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = SoftType.itemTitle,
                color = s.ink,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = SoftType.meta,
                    color = s.ink2,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        trailing()
    }
}

@Composable
fun SoftSettingValueChevron(value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (value.isNotEmpty()) {
            Text(
                text = value,
                style = SoftType.label,
                color = soft.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = LucideIcons.ChevronRight,
            contentDescription = null,
            tint = soft.ink3,
            modifier = Modifier.size(17.dp),
        )
    }
}

@Composable
fun SoftTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    backgroundColor: Color = soft.card,
    shape: Shape = RoundedCornerShape(26.dp),
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .softSurface(backgroundColor, shape, s.line)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = s.ink3,
                modifier = Modifier.size(18.dp),
            )
        }
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                // The hint shrinks before it is cut, so it reads whole on a narrow field.
                SoftFitText(
                    text = placeholder,
                    style = SoftType.body,
                    color = s.ink3,
                    minScale = 0.74f,
                    textAlign = TextAlign.Start,
                    fallbackLines = if (singleLine) 1 else 3,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                minLines = minLines,
                textStyle = SoftType.body.copy(color = s.ink),
                cursorBrush = SolidColor(s.accent),
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
fun SoftCodeBoxes(
    code: String,
    modifier: Modifier = Modifier,
) {
    val s = soft
    val chars = code.filter { it.isLetterOrDigit() }.take(8).toList()
    val gap = if (chars.size > 4) 6.dp else 8.dp
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chars.forEach { ch ->
            Box(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .widthIn(min = 32.dp, max = if (chars.size > 4) 44.dp else 52.dp)
                    .height(54.dp)
                    .softSurface(s.card, RoundedCornerShape(16.dp), s.line),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = ch.toString(),
                    style = SoftType.codeDigit,
                    color = s.ink,
                )
            }
        }
    }
}

@Composable
fun SoftToastBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    // The black pill above the dock, with a dot of the accent.
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier = modifier
            .shadow(10.dp, shape, ambientColor = Color.Black.copy(alpha = 0.22f), spotColor = Color.Black.copy(alpha = 0.22f))
            .clip(shape)
            .background(s.inverse, shape)
            .softPressable(onClick = onDismiss)
            .padding(start = 14.dp, end = 18.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(s.accent, CircleShape),
        )
        Text(
            text = message,
            style = SoftType.body.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
            color = s.onInverse,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Material 3 ModalBottomSheet styled with NexSend Soft's warm-paper surface, 32dp top radius,
 * full expansion (`skipPartiallyExpanded = true`), edge-to-edge scrim, and safe system insets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SoftSheetContainer(
    onDismiss: () -> Unit,
    title: String? = null,
    subtitle: String? = null,
    headerSlot: (@Composable () -> Unit)? = null,
    dismissOnScrim: Boolean = true,
    /** A picture across the top of the sheet, behind its handle. */
    banner: (@Composable () -> Unit)? = null,
    /** What stays in reach under the content, however long that is. */
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val s = soft
    val windowLayout = LocalSoftWindowLayout.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> dismissOnScrim || target != SheetValue.Hidden },
    )
    val sheetInnerPadding = windowLayout.horizontalMargin.coerceIn(16.dp, 24.dp)

    val dismissWithAnimation: () -> Unit = {
        scope.launch {
            runCatching { sheetState.hide() }
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (dismissOnScrim) onDismiss() },
        sheetState = sheetState,
        sheetMaxWidth = windowLayout.sheetMaxWidth,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        containerColor = s.canvas,
        contentColor = s.ink,
        tonalElevation = 0.dp,
        scrimColor = Color(0x800A0A09),
        contentWindowInsets = { BottomSheetDefaults.windowInsets },
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = dismissOnScrim,
        ),
        dragHandle = {
            Box(contentAlignment = Alignment.TopCenter) {
                banner?.invoke()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 36.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(if (banner != null) s.ink.copy(alpha = 0.34f) else s.track, CircleShape),
                    )
                }
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = sheetInnerPadding,
                    end = sheetInnerPadding,
                    bottom = 24.dp,
                ),
        ) {
            if (headerSlot != null) {
                headerSlot()
            } else if (title != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = 6.dp),
                    ) {
                        Text(
                            text = title,
                            style = SoftType.sheetTitle,
                            color = s.ink,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp),
                                color = s.ink2,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                    if (dismissOnScrim) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .softPressable(onClick = dismissWithAnimation)
                                .semantics { contentDescription = "Close sheet" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .softSurface(s.card, CircleShape, s.line),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = LucideIcons.Close,
                                    contentDescription = null,
                                    tint = s.ink,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
            if (footer != null) {
                Box(modifier = Modifier.padding(top = 12.dp)) { footer() }
            }
        }
    }
}

@Composable
fun SoftCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    backgroundColor: Color = soft.card,
    iconTint: Color = soft.ink,
    iconSize: Dp = 20.dp,
) {
    // On the card color the button carries the hairline edge; a filled one needs none.
    val edge = if (backgroundColor == soft.card) soft.line else Color.Transparent
    Box(
        modifier = modifier
            .size(size)
            .softSurface(backgroundColor, CircleShape, edge)
            .softPressable(onClick = onClick)
            .semantics {
                this.role = Role.Button
                this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * A round check mark for rows that can be chosen. It fills in and its tick scales up when the
 * row is checked. The row carries the checkbox semantics; this is only the drawing.
 */
@Composable
fun SoftCheckMark(checked: Boolean, modifier: Modifier = Modifier) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    val fill by animateColorAsState(
        targetValue = if (checked) s.accent else s.card,
        animationSpec = tween(200),
        label = "check_fill",
    )
    val ring by animateColorAsState(
        targetValue = if (checked) s.accent else s.ink.copy(alpha = 0.36f),
        animationSpec = tween(200),
        label = "check_ring",
    )
    // The tick lands with a little overshoot.
    val tick by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.5f),
        label = "check_tick",
    )
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(fill, CircleShape)
            .border(1.5.dp, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = LucideIcons.Check,
            contentDescription = null,
            tint = s.onAccent,
            modifier = Modifier
                .size(14.dp)
                .graphicsLayer {
                    scaleX = tick
                    scaleY = tick
                    alpha = tick
                },
        )
    }
}

/**
 * Buttons that share a row: side by side at equal widths when every label fits, otherwise
 * stacked at full width. Either way no label is squeezed or cut.
 */
@Composable
fun SoftButtonRow(
    modifier: Modifier = Modifier,
    spacing: Dp = 10.dp,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val count = measurables.size
        if (count == 0) return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        val gap = spacing.roundToPx()
        val width = constraints.maxWidth
        val share = (width - gap * (count - 1)) / count
        val sideBySide = count == 1 ||
            measurables.all { it.maxIntrinsicWidth(constraints.maxHeight) <= share }
        if (sideBySide) {
            val tallest = measurables.maxOf { it.minIntrinsicHeight(share) }
            val placeables = measurables.map {
                it.measure(Constraints.fixed(share.coerceAtLeast(0), tallest))
            }
            layout(width, tallest) {
                var x = 0
                placeables.forEach { p ->
                    p.placeRelative(x, 0)
                    x += share + gap
                }
            }
        } else {
            val placeables = measurables.map {
                it.measure(Constraints(minWidth = width, maxWidth = width))
            }
            val height = placeables.sumOf { it.height } + gap * (count - 1)
            layout(width, height) {
                var y = 0
                placeables.forEach { p ->
                    p.placeRelative(0, y)
                    y += p.height + gap
                }
            }
        }
    }
}

/**
 * A progress bar that grows by scaling a full-width fill, so a change in progress redraws the
 * bar without a new layout pass. `progress` is 0 to 1.
 */
@Composable
fun SoftProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = soft.ink,
    trackColor: Color = soft.track,
    height: Dp = 4.dp,
) {
    val reduced = LocalSoftMotion.current.reduced
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val clamped = progress.coerceIn(0f, 1f)
    val shown by animateFloatAsState(
        targetValue = clamped,
        // A soft spring, so progress that arrives in steps is seen as one steady movement.
        animationSpec = if (reduced) snap() else spring(stiffness = 60f, dampingRatio = 1f, visibilityThreshold = 0.0005f),
        label = "progress_bar",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(trackColor, CircleShape)
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f)
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = shown
                    transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                }
                .background(color, CircleShape),
        )
    }
}

/**
 * A page or a list with nothing in it yet: the paper object of that page, and under it what
 * belongs here and how to begin.
 */
@Composable
fun SoftEmptyState(
    picture: PaperObject,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    sceneHeight: Dp = 162.dp,
    action: (@Composable () -> Unit)? = null,
) {
    val s = soft
    SoftCard(modifier = modifier, shape = RoundedCornerShape(28.dp), contentPadding = PaddingValues(0.dp)) {
        PaperObjectBanner(picture, height = sceneHeight)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(text = title, style = SoftType.tileTitle, color = s.ink)
            Text(
                text = subtitle,
                style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 19.sp),
                color = s.ink2,
            )
            if (action != null) {
                Spacer(Modifier.height(8.dp))
                action()
            }
        }
    }
}

@Composable
fun SoftFloatingDialog(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = soft.accentText,
    iconBackground: Color = Color.Unspecified,
    dismissible: Boolean = true,
    onDismiss: () -> Unit,
    maxWidth: Dp = 420.dp,
    headerExtra: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val s = soft
    val resolvedIconBg = if (iconBackground == Color.Unspecified) s.accentSoft else iconBackground
    val configuration = LocalConfiguration.current
    val maxDialogHeight = (configuration.screenHeightDp * 0.86f).dp
    val shape = RoundedCornerShape(28.dp)

    Dialog(
        onDismissRequest = {
            if (dismissible) onDismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = dismissible,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .widthIn(max = maxWidth)
                .heightIn(max = maxDialogHeight)
                .imePadding()
                .shadow(16.dp, shape, clip = false)
                .softSurface(s.canvas, shape, s.line),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 14.dp, top = 18.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (icon != null) {
                        SoftIconBox(icon = icon, background = resolvedIconBg, tint = iconTint, size = 40.dp)
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title,
                            style = SoftType.tileTitle,
                            color = s.ink,
                            modifier = Modifier
                                .padding(top = if (icon != null) 6.dp else 4.dp)
                                .semantics { heading() },
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp),
                                color = s.ink2,
                            )
                        }
                        // Status for the dialog sits under its title, where it never squeezes it.
                        if (headerExtra != null) {
                            Box(modifier = Modifier.padding(top = 6.dp)) { headerExtra() }
                        }
                    }
                    if (dismissible) {
                        SoftCircleButton(
                            icon = LucideIcons.Close,
                            contentDescription = "Close dialog",
                            onClick = onDismiss,
                            size = 40.dp,
                            iconSize = 18.dp,
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    content()
                }
                if (footer != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(s.line),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        footer()
                    }
                }
            }
        }
    }
}
