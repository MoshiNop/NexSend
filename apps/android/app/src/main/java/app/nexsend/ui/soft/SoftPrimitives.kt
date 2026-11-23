package app.nexsend.ui.soft

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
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
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tactile press-in modifier matching NexSend Soft's 0.96 scale + crisp spring release.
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
            alpha = if (enabled) 1f else 0.48f
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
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
    val bg = when (variant) {
        SoftButtonVariant.Primary -> s.orange
        SoftButtonVariant.Ink -> s.fill
        SoftButtonVariant.Soft -> s.card
        SoftButtonVariant.Yellow -> s.yellow
        SoftButtonVariant.Glass -> Color.White.copy(alpha = 0.16f)
        SoftButtonVariant.Danger -> s.badSoft
        SoftButtonVariant.OnPastelInk -> SoftPalette.OnPastelInk
        SoftButtonVariant.OnPastelWhite -> Color.White
    }
    val fg = when (variant) {
        SoftButtonVariant.Primary -> Color.White
        SoftButtonVariant.Ink -> s.onFill
        SoftButtonVariant.Soft -> s.ink
        SoftButtonVariant.Yellow -> SoftPalette.OnPastelInk
        SoftButtonVariant.Glass -> Color.White
        SoftButtonVariant.Danger -> s.bad
        SoftButtonVariant.OnPastelInk -> Color.White
        SoftButtonVariant.OnPastelWhite -> SoftPalette.OnPastelInk
    }
    val height = if (large) 56.dp else 44.dp
    val radius = if (large) 28.dp else 22.dp
    val shape = RoundedCornerShape(radius)
    val shadowMod = if (variant == SoftButtonVariant.Primary && enabled) {
        Modifier.shadow(
            elevation = 10.dp,
            shape = shape,
            ambientColor = s.orange.copy(alpha = 0.45f),
            spotColor = s.orange.copy(alpha = 0.45f),
        )
    } else {
        Modifier
    }

    Row(
        modifier = modifier
            .then(shadowMod)
            .defaultMinSize(minHeight = height)
            .clip(shape)
            .background(bg, shape)
            .softPressable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (large) 22.dp else 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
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
        Text(
            text = label,
            style = if (large) SoftType.buttonLarge else SoftType.button,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
        SoftPillTone.Ink -> s.fill
        SoftPillTone.Ghost -> s.card
        SoftPillTone.Canvas -> s.canvas
        SoftPillTone.Ok -> s.okSoft
        SoftPillTone.SoftOrange -> s.orangeSoft
        SoftPillTone.Bad -> s.badSoft
    }
    val fg = when (tone) {
        SoftPillTone.Ink -> s.onFill
        SoftPillTone.Ghost -> s.ink2
        SoftPillTone.Canvas -> s.ink2
        SoftPillTone.Ok -> s.ok
        SoftPillTone.SoftOrange -> s.orange
        SoftPillTone.Bad -> s.bad
    }
    val baseMod = modifier
        .heightIn(min = 26.dp)
        .clip(RoundedCornerShape(13.dp))
        .background(bg, RoundedCornerShape(13.dp))
        .let { if (onClick != null) it.softPressable(onClick = onClick) else it }
        .padding(horizontal = 11.dp, vertical = 4.dp)

    Box(modifier = baseMod, contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = SoftType.pill,
            color = fg,
            maxLines = 1,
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
    val bg by animateColorAsState(
        targetValue = if (selected) s.fill else s.card,
        animationSpec = tween(180),
        label = "chip_bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) s.onFill else s.ink,
        animationSpec = tween(180),
        label = "chip_fg",
    )
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(bg, shape)
            .then(if (!selected) Modifier.border(1.dp, s.line, shape) else Modifier)
            .softPressable(onClick = onClick, role = Role.Tab)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
        Text(
            text = label,
            style = SoftType.chip,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
    val trackBg = when {
        onPastel -> Color.White.copy(alpha = 0.60f)
        onCanvas -> s.canvas
        else -> s.card
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(trackBg, RoundedCornerShape(18.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { idx, label ->
            val active = idx == selectedIndex
            val pillBg = when {
                active && onPastel -> SoftPalette.OnPastelInk
                active -> s.fill
                else -> Color.Transparent
            }
            val pillFg = when {
                active && onPastel -> Color.White
                active -> s.onFill
                onPastel -> Color(0xFF5B544E)
                else -> s.ink2
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(pillBg, RoundedCornerShape(14.dp))
                    .softPressable(onClick = { onSelect(idx) }, pressedScale = 0.97f, role = Role.Tab)
                    .semantics { this.selected = active }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = SoftType.body.copy(
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                    ),
                    color = pillFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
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
    val width = if (compact) 44.dp else 52.dp
    val height = if (compact) 26.dp else 30.dp
    val thumbSize = if (compact) 20.dp else 24.dp
    val travel = width - thumbSize - 6.dp
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) travel else 0.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.8f),
        label = "switch_thumb",
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) s.orange else s.muted,
        animationSpec = tween(180),
        label = "switch_track",
    )
    val haptics = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = width, minHeight = 40.dp)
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
                .then(if (!checked) Modifier.border(1.dp, s.line, CircleShape) else Modifier)
                .padding(3.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(thumbSize)
                    .shadow(2.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Color.White, CircleShape),
            )
        }
    }
}

@Composable
fun SoftCard(
    modifier: Modifier = Modifier,
    backgroundColor: Color = soft.card,
    shape: Shape = RoundedCornerShape(28.dp),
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

@Composable
fun SoftSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = SoftType.sectionTitle,
            color = s.ink,
            modifier = Modifier.semantics { heading() },
        )
        if (trailing != null) {
            trailing()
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
        color = soft.ink2,
        modifier = modifier
            .padding(start = 4.dp, top = 8.dp, bottom = 2.dp)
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
            .clip(RoundedCornerShape(26.dp))
            .background(soft.card, RoundedCornerShape(26.dp)),
        content = content,
    )
}

@Composable
fun SoftSettingDivider() {
    HorizontalDivider(color = soft.line, thickness = 1.dp)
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
            .defaultMinSize(minHeight = 62.dp)
            .let { if (onClick != null) it.softPressable(pressedScale = 0.985f, onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(iconBg, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = SoftType.itemTitle,
                color = s.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = SoftType.meta,
                    color = s.ink2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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
    shape: Shape = RoundedCornerShape(22.dp),
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clip(shape)
            .background(backgroundColor, shape)
            .border(1.dp, s.line, shape)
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
                Text(
                    text = placeholder,
                    style = SoftType.body,
                    color = s.ink3,
                    maxLines = if (singleLine) 1 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                minLines = minLines,
                textStyle = SoftType.body.copy(color = s.ink),
                cursorBrush = SolidColor(s.orange),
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
            .shadow(14.dp, RoundedCornerShape(22.dp), ambientColor = Color.Black.copy(alpha = 0.25f))
            .clip(RoundedCornerShape(22.dp))
            .background(s.fill, RoundedCornerShape(22.dp))
            .softPressable(onClick = onDismiss)
            .padding(start = 10.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(s.orange, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LucideIcons.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = message,
            style = SoftType.body.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
            color = s.onFill,
            maxLines = 2,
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
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        containerColor = s.canvas,
        contentColor = s.ink,
        tonalElevation = 0.dp,
        scrimColor = Color(0x731E1B1A),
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
                        .size(width = 44.dp, height = 5.dp)
                        .clip(CircleShape)
                        .background(s.ink3.copy(alpha = 0.50f), CircleShape),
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
                        .padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = SoftType.sheetTitle,
                            color = s.ink,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = SoftType.meta,
                                color = s.ink2,
                                modifier = Modifier.padding(top = 3.dp),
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

@Composable
fun SoftEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    iconBg: Color = SoftPalette.Lavender,
    iconTint: Color = SoftPalette.Indigo,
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
                    .size(54.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(iconBg, RoundedCornerShape(18.dp)),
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
    iconTint: Color = SoftPalette.Orange,
    iconBackground: Color = Color.Unspecified,
    dismissible: Boolean = true,
    onDismiss: () -> Unit,
    maxWidth: Dp = 420.dp,
    headerExtra: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val s = soft
    val resolvedIconBg = if (iconBackground == Color.Unspecified) s.orangeSoft else iconBackground
    val configuration = LocalConfiguration.current
    val maxDialogHeight = (configuration.screenHeightDp * 0.86f).dp
    val shape = RoundedCornerShape(30.dp)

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
                .shadow(20.dp, shape, clip = false)
                .clip(shape)
                .background(s.canvas, shape)
                .border(1.dp, s.line, shape),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 16.dp, top = 18.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (icon != null) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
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
                            style = SoftType.sectionTitle,
                            color = s.ink,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = SoftType.meta,
                                color = s.ink2,
                            )
                        }
                    }
                    if (headerExtra != null) {
                        headerExtra()
                    }
                    if (dismissible) {
                        SoftCircleButton(
                            icon = LucideIcons.Close,
                            contentDescription = "Close dialog",
                            onClick = onDismiss,
                            size = 34.dp,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(s.line),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 14.dp),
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
