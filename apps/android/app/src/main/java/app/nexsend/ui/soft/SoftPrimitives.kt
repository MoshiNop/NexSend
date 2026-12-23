package app.nexsend.ui.soft

import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.ripple
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    pressedScale: Float = 0.97f,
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

/**
 * Subtle staggered vertical rise-in entrance for screen sections, disabled when Reduce Motion is on.
 */
@Composable
fun SoftRiseIn(
    index: Int = 0,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reduced = LocalSoftMotion.current.reduced
    if (reduced) {
        Box(modifier = modifier) { content() }
        return
    }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        val delayMs = (index * 40L).coerceAtMost(320L)
        if (delayMs > 0L) delay(delayMs)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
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
    // Primary and Ink are both the filled main action; Soft is the tonal secondary one.
    val bg = when (variant) {
        SoftButtonVariant.Primary -> s.accent
        SoftButtonVariant.Ink -> s.accent
        SoftButtonVariant.Soft -> s.accentSoft
        SoftButtonVariant.Yellow -> s.warnSoft
        SoftButtonVariant.Glass -> Color.White.copy(alpha = 0.16f)
        SoftButtonVariant.Danger -> s.badSoft
        SoftButtonVariant.OnPastelInk -> s.accent
        SoftButtonVariant.OnPastelWhite -> s.card
    }
    val fg = when (variant) {
        SoftButtonVariant.Primary -> s.onAccent
        SoftButtonVariant.Ink -> s.onAccent
        SoftButtonVariant.Soft -> s.onAccentSoft
        SoftButtonVariant.Yellow -> s.warn
        SoftButtonVariant.Glass -> Color.White
        SoftButtonVariant.Danger -> s.bad
        SoftButtonVariant.OnPastelInk -> s.onAccent
        SoftButtonVariant.OnPastelWhite -> s.ink
    }
    val height = if (large) 56.dp else 44.dp
    val shape = CircleShape
    val shadowMod = Modifier

    Row(
        modifier = modifier
            .then(shadowMod)
            .defaultMinSize(minHeight = height)
            .clip(shape)
            .background(bg, shape)
            .softPressable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (large) 24.dp else 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(if (large) 19.dp else 17.dp),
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
                modifier = Modifier.size(if (large) 18.dp else 16.dp),
            )
        }
    }
}

enum class SoftPillTone { Ink, Ghost, Canvas, Ok, SoftOrange, Bad }

@Composable
fun SoftPill(
    text: String,
    modifier: Modifier = Modifier,
    tone: SoftPillTone = SoftPillTone.Ink,
    onClick: (() -> Unit)? = null,
) {
    val s = soft
    val bg = when (tone) {
        SoftPillTone.Ink -> s.accent
        SoftPillTone.Ghost -> s.muted
        SoftPillTone.Canvas -> s.canvas
        SoftPillTone.Ok -> s.okSoft
        SoftPillTone.SoftOrange -> s.accentSoft
        SoftPillTone.Bad -> s.badSoft
    }
    val fg = when (tone) {
        SoftPillTone.Ink -> s.onAccent
        SoftPillTone.Ghost -> s.ink2
        SoftPillTone.Canvas -> s.ink2
        SoftPillTone.Ok -> s.ok
        SoftPillTone.SoftOrange -> s.onAccentSoft
        SoftPillTone.Bad -> s.bad
    }
    val baseMod = modifier
        .heightIn(min = if (onClick != null) 36.dp else 26.dp)
        .clip(CircleShape)
        .background(bg, CircleShape)
        .let { if (onClick != null) it.softPressable(onClick = onClick) else it }
        .padding(horizontal = if (onClick != null) 14.dp else 10.dp, vertical = 4.dp)

    Box(modifier = baseMod, contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = SoftType.pill.copy(fontSize = if (onClick != null) 13.sp else 12.sp, lineHeight = 16.sp),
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
    // An outlined chip reads on the canvas and on a card alike; the chosen one is filled.
    val bg by animateColorAsState(
        targetValue = if (selected) s.accentSoft else s.accentSoft.copy(alpha = 0f),
        animationSpec = tween(200),
        label = "chip_bg",
    )
    val border by animateColorAsState(
        targetValue = if (selected) s.accentSoft else s.outline,
        animationSpec = tween(200),
        label = "chip_border",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) s.onAccentSoft else s.ink2,
        animationSpec = tween(200),
        label = "chip_fg",
    )
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, border, shape)
            .softPressable(onClick = onClick, role = Role.Tab)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
        SoftFitText(
            text = label,
            style = SoftType.chip.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold),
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
        onPastel -> s.card.copy(alpha = if (s.isDark) 0.42f else 0.62f)
        onCanvas -> s.canvas
        else -> s.muted
    }
    val count = options.size.coerceAtLeast(1)
    val gap = 4.dp
    val trackShape = RoundedCornerShape(18.dp)
    val segmentShape = RoundedCornerShape(14.dp)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(trackBg, trackShape)
            .padding(4.dp),
    ) {
        val segmentWidth = (maxWidth - gap * (count - 1)) / count
        val target = (segmentWidth + gap) * selectedIndex.coerceIn(0, count - 1)
        // The chosen segment is one surface that slides to its new place.
        val indicatorX by animateDpAsState(
            targetValue = target,
            animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.82f),
            label = "segment_indicator",
        )
        if (selectedIndex in 0 until count) {
            Box(
                modifier = Modifier
                    .offset(x = indicatorX)
                    .size(width = segmentWidth, height = 40.dp)
                    .clip(segmentShape)
                    .background(if (onPastel) s.accent else s.card, segmentShape),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            options.forEachIndexed { idx, label ->
                val active = idx == selectedIndex
                val pillFg by animateColorAsState(
                    targetValue = when {
                        active && onPastel -> s.onAccent
                        active -> s.accentText
                        else -> s.ink2
                    },
                    animationSpec = tween(200),
                    label = "segment_fg",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(segmentShape)
                        .softPressable(onClick = { onSelect(idx) }, pressedScale = 0.98f, role = Role.Tab)
                        .semantics { this.selected = active }
                        .padding(horizontal = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SoftFitText(
                        text = label,
                        style = SoftType.body.copy(
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                        ),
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
    // Material 3 switch: the thumb grows as it travels to the "on" side.
    val width = if (compact) 46.dp else 52.dp
    val height = if (compact) 28.dp else 32.dp
    val inset = 4.dp
    val thumbOn = height - inset * 2
    val thumbOff = thumbOn * 0.68f
    val motion = if (reduced) snap<Dp>() else spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.72f)
    val thumbSize by animateDpAsState(if (checked) thumbOn else thumbOff, motion, label = "switch_thumb_size")
    val thumbCenter by animateDpAsState(
        targetValue = if (checked) width - inset - thumbOn / 2 else inset + thumbOn / 2,
        animationSpec = motion,
        label = "switch_thumb",
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) s.accent else s.muted,
        animationSpec = tween(200),
        label = "switch_track",
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) s.accent else s.outline,
        animationSpec = tween(200),
        label = "switch_border",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) s.onAccent else s.ink3,
        animationSpec = tween(200),
        label = "switch_thumb_color",
    )
    val haptics = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = width, minHeight = 40.dp)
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
                .border(2.dp, borderColor, CircleShape),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbCenter - thumbSize / 2)
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(thumbColor, CircleShape),
            )
        }
    }
}

@Composable
fun SoftCard(
    modifier: Modifier = Modifier,
    backgroundColor: Color = soft.card,
    shape: Shape = RoundedCornerShape(24.dp),
    contentPadding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(backgroundColor, shape)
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
    val s = soft
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = SoftType.sectionTitle.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.ExtraBold),
            color = s.ink,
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
    Text(
        text = title,
        style = SoftType.groupLabel,
        color = soft.accentText,
        modifier = modifier
            .padding(start = 16.dp, top = 8.dp, bottom = 2.dp)
            .semantics { heading() },
    )
}

@Composable
fun SoftSettingGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(soft.card, RoundedCornerShape(20.dp)),
        content = content,
    )
}

/** The gap between two rows of a grouped list: the canvas showing through. */
@Composable
fun SoftSettingDivider() {
    HorizontalDivider(color = soft.canvas, thickness = 2.dp)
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
    trailing: @Composable () -> Unit = {
        Icon(
            imageVector = LucideIcons.ChevronRight,
            contentDescription = null,
            tint = soft.ink3,
            modifier = Modifier.size(18.dp),
        )
    },
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .let { if (onClick != null) it.softPressable(pressedScale = 0.99f, onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(iconBg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
        }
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
                    style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp),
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
                style = SoftType.body.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = soft.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = LucideIcons.ChevronRight,
            contentDescription = null,
            tint = soft.ink2,
            modifier = Modifier.size(16.dp),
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
    shape: Shape = RoundedCornerShape(16.dp),
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(shape)
            .background(backgroundColor, shape)
            .border(1.dp, s.outline, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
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
                    .clip(RoundedCornerShape(16.dp))
                    .background(s.card, RoundedCornerShape(16.dp)),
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
    Row(
        modifier = modifier
            .shadow(8.dp, RoundedCornerShape(16.dp), ambientColor = Color.Black.copy(alpha = 0.20f))
            .clip(RoundedCornerShape(16.dp))
            .background(s.inverse, RoundedCornerShape(16.dp))
            .softPressable(onClick = onDismiss)
            .padding(start = 10.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(s.accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LucideIcons.Check,
                contentDescription = null,
                tint = s.onAccent,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = message,
            style = SoftType.body.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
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
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = s.canvas,
        contentColor = s.ink,
        tonalElevation = 0.dp,
        scrimColor = Color(0x7312111A),
        contentWindowInsets = { BottomSheetDefaults.windowInsets },
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = dismissOnScrim,
        ),
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(s.outline, CircleShape),
                )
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
                                modifier = Modifier.padding(top = 4.dp),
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
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(s.card, CircleShape),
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
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(backgroundColor, CircleShape)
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
        targetValue = if (checked) s.accent else s.accent.copy(alpha = 0f),
        animationSpec = tween(160),
        label = "check_fill",
    )
    val ring by animateColorAsState(
        targetValue = if (checked) s.accent else s.outline,
        animationSpec = tween(160),
        label = "check_ring",
    )
    val tick by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.6f),
        label = "check_tick",
    )
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(fill, CircleShape)
            .border(2.dp, ring, CircleShape),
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
    color: Color = soft.accent,
    trackColor: Color = soft.muted,
    height: Dp = 8.dp,
) {
    val reduced = LocalSoftMotion.current.reduced
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val clamped = progress.coerceIn(0f, 1f)
    val shown by animateFloatAsState(
        targetValue = clamped,
        animationSpec = if (reduced) snap() else tween(durationMillis = 420, easing = FastOutSlowInEasing),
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

@Composable
fun SoftEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    iconBg: Color = soft.lavender,
    iconTint: Color = soft.lavenderInk,
    action: (@Composable () -> Unit)? = null,
) {
    val s = soft
    SoftCard(modifier = modifier, contentPadding = PaddingValues(22.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(iconBg, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(26.dp))
            }
            Text(
                text = title,
                style = SoftType.sectionTitle,
                color = s.ink,
                textAlign = TextAlign.Center,
            )
            Text(
                text = subtitle,
                style = SoftType.meta.copy(fontSize = 13.sp),
                color = s.ink2,
                textAlign = TextAlign.Center,
            )
            if (action != null) {
                Spacer(Modifier.height(4.dp))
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
                .shadow(12.dp, shape, clip = false)
                .clip(shape)
                .background(s.canvas, shape),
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
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(resolvedIconBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title,
                            style = SoftType.sectionTitle.copy(fontWeight = FontWeight.ExtraBold),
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
