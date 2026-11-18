package app.nexsend.ui.glass

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Immutable
data class HostWindowInsets(
    val statusTop: Dp = 0.dp,
    val navBottom: Dp = 0.dp,
    val navStart: Dp = 0.dp,
    val navEnd: Dp = 0.dp,
)

val LocalHostWindowInsets = staticCompositionLocalOf { HostWindowInsets() }

@Immutable
private data class ResolvedOverlayInsets(
    val top: Dp,
    val navBottom: Dp,
    val imeBottom: Dp,
    val bottom: Dp,
    val start: Dp,
    val end: Dp,
)

@Composable
private fun rememberOverlaySafeInsets(): ResolvedOverlayInsets {
    val host = LocalHostWindowInsets.current
    val layoutDir = LocalLayoutDirection.current
    val navPad = WindowInsets.navigationBars.asPaddingValues()
    val statusPad = WindowInsets.statusBars.asPaddingValues()
    val cutoutPad = WindowInsets.displayCutout.asPaddingValues()
    val imePad = WindowInsets.ime.asPaddingValues()

    val navBottom = maxOf(host.navBottom, navPad.calculateBottomPadding(), cutoutPad.calculateBottomPadding())
    val imeBottom = imePad.calculateBottomPadding()
    return ResolvedOverlayInsets(
        top = maxOf(host.statusTop, statusPad.calculateTopPadding(), cutoutPad.calculateTopPadding()),
        navBottom = navBottom,
        imeBottom = imeBottom,
        bottom = maxOf(navBottom, imeBottom),
        start = maxOf(host.navStart, navPad.calculateStartPadding(layoutDir), cutoutPad.calculateStartPadding(layoutDir)),
        end = maxOf(host.navEnd, navPad.calculateEndPadding(layoutDir), cutoutPad.calculateEndPadding(layoutDir)),
    )
}

private val SheetEnterSpec = spring<Float>(
    dampingRatio = 0.76f,
    stiffness = 380f,
    visibilityThreshold = 0.001f,
)

private val SheetExitSpec = tween<Float>(
    durationMillis = 230,
    easing = Fluid.Leave,
)

/**
 * Centered floating Liquid Glass dialog (`GlassDialog`).
 * Animates smoothly in and out via [GlassOverlay] and keeps hardware back/outside-tap guard control (`dismissible`).
 */
@Composable
fun GlassDialog(
    onDismiss: () -> Unit,
    width: Dp = 360.dp,
    dismissible: Boolean = true,
    scrollable: Boolean = true,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = clear
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    GlassOverlay(animatesOut = true) {
        val leaving = LocalOverlayPresence.current?.leaving == true
        val appear = rememberOverlayAppear(
            enter = Fluid.follow(bounceScale = 1.04f),
            exit = Fluid.dismiss(),
        )
        BackHandler(enabled = !leaving) {
            if (dismissible) latestOnDismiss()
        }

        val safeInsets = rememberOverlaySafeInsets()
        val p = appear.value.coerceIn(0f, 1.15f)
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .semantics { isTraversalGroup = true }
                .background(Color.Black.copy(alpha = (if (c.isDark) 0.62f else 0.44f) * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !leaving,
                    onClick = { if (dismissible) latestOnDismiss() },
                )
                .padding(
                    start = 18.dp + safeInsets.start,
                    end = 18.dp + safeInsets.end,
                    top = 18.dp + safeInsets.top,
                    bottom = 18.dp + safeInsets.bottom,
                ),
            contentAlignment = Alignment.Center,
        ) {
            val maxDialogHeight = maxHeight.coerceAtLeast(200.dp)
            val shape = RoundedCornerShape(28.dp)
            Column(
                Modifier
                    .widthIn(max = width)
                    .fillMaxWidth()
                    .heightIn(max = maxDialogHeight)
                    .graphicsLayer {
                        val s = lerp(0.90f, 1f, appear.value).coerceAtLeast(0.82f)
                        scaleX = s
                        scaleY = s
                        alpha = appear.value.coerceIn(0f, 1f)
                    }
                    .shadow(if (c.isDark) 18.dp else 22.dp, shape)
                    .clip(shape)
                    .background(c.frost, shape)
                    .border(
                        1.dp,
                        Brush.verticalGradient(
                            listOf(
                                c.rim,
                                c.rim.copy(alpha = 0.18f),
                            ),
                        ),
                        shape,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                CompositionLocalProvider(LocalContentColor provides c.ink) {
                    if (footer != null) {
                        Column(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            content = content,
                        )
                        Spacer(Modifier.height(14.dp))
                        footer()
                    } else if (scrollable) {
                        Column(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            content = content,
                        )
                    } else {
                        content()
                    }
                }
            }
        }
    }
}

/**
 * Floating translucent bottom sheet (`GlassSheet`) that animates smoothly in and out across
 * close buttons, Back navigation, outside tap, and swipe-down gestures, while respecting system
 * navigation bar and IME clearances.
 */
@Composable
fun GlassSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissible: Boolean = true,
    maxWidth: Dp = 560.dp,
    footerOverlay: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = clear
    val reduce = LocalMotionPolicy.current.reduceMotion
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    GlassOverlay(animatesOut = true) {
        val leaving = LocalOverlayPresence.current?.leaving == true
        val scope = rememberCoroutineScope()
        val appear = rememberOverlayAppear(
            enter = SheetEnterSpec,
            exit = SheetExitSpec,
        )
        val drag = remember { Animatable(0f) }
        var sheetHeightPx by remember { mutableFloatStateOf(0f) }

        BackHandler(enabled = !leaving) {
            if (dismissible) latestOnDismiss()
        }

        val density = LocalDensity.current
        val safeInsets = rememberOverlaySafeInsets()
        val enterAlpha = appear.value.coerceIn(0f, 1f)

        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .semantics { isTraversalGroup = true }
                .background(Color.Black.copy(alpha = (if (c.isDark) 0.56f else 0.36f) * enterAlpha))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !leaving,
                    onClick = { if (dismissible) latestOnDismiss() },
                )
                .padding(
                    start = safeInsets.start + 10.dp,
                    end = safeInsets.end + 10.dp,
                    top = safeInsets.top + 12.dp,
                    bottom = safeInsets.bottom + 10.dp,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val maxSheetHeight = maxHeight.coerceAtLeast(220.dp)
            val shape = RoundedCornerShape(30.dp)
            Column(
                modifier
                    .widthIn(max = maxWidth)
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .onSizeChanged { sheetHeightPx = it.height.toFloat() }
                    .graphicsLayer {
                        val travel = (if (sheetHeightPx > 0f) sheetHeightPx else size.height) + 48.dp.toPx()
                        translationY = (1f - appear.value) * travel + drag.value
                        val pullUp = (-drag.value).coerceAtLeast(0f)
                        if (pullUp > 0f && size.height > 0f) {
                            scaleY = 1f + (pullUp / size.height * 0.25f).coerceAtMost(0.06f)
                            transformOrigin = TransformOrigin(0.5f, 1f)
                        }
                    }
                    .shadow(if (c.isDark) 16.dp else 20.dp, shape)
                    .clip(shape)
                    .background(c.frost, shape)
                    .border(
                        1.dp,
                        Brush.verticalGradient(listOf(c.rim, c.rim.copy(alpha = 0.14f))),
                        shape,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .draggable(
                        state = rememberDraggableState { delta ->
                            val cur = drag.value
                            val next = if (cur + delta < 0f) cur + delta * 0.25f else cur + delta
                            scope.launch {
                                drag.snapTo(next.coerceAtLeast(-with(density) { 28.dp.toPx() }))
                            }
                        },
                        orientation = Orientation.Vertical,
                        enabled = dismissible && !leaving,
                        onDragStopped = { velocity ->
                            val threshold = maxOf(sheetHeightPx * 0.28f, with(density) { 100.dp.toPx() })
                            if (drag.value > threshold || velocity > 1100f) {
                                val travel = sheetHeightPx + with(density) { 48.dp.toPx() }
                                val from = 1f - (drag.value / travel.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                scope.launch {
                                    drag.snapTo(0f)
                                    appear.snapTo(from)
                                    latestOnDismiss()
                                }
                            } else {
                                scope.launch {
                                    if (reduce) drag.snapTo(0f)
                                    else drag.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 500f), velocity)
                                }
                            }
                        },
                    ),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(width = 38.dp, height = 4.5.dp)
                            .clip(CircleShape)
                            .background(c.ink.copy(alpha = 0.26f)),
                    )
                }
                CompositionLocalProvider(LocalContentColor provides c.ink) {
                    content()
                }
            }
            if (footerOverlay != null) {
                footerOverlay()
            }
        }
    }
}

@Composable
fun GlassRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sub: String? = null,
    accent: Color? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = clear
    val labelColor = accent ?: c.ink
    Row(
        modifier
            .fillMaxWidth()
            .pressable(onClick = onClick, role = Role.Button, scale = 0.985f)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (leading != null) {
            CompositionLocalProvider(LocalContentColor provides labelColor) {
                leading()
            }
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = ClearType.item, color = labelColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrBlank()) {
                Text(sub, style = ClearType.sub, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke()
    }
}

/**
 * Translucent glass input field (`GlassTextField`).
 */
@Composable
fun GlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 6,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    focusRequester: FocusRequester? = null,
    accent: Color = Candy.Sky,
) {
    val c = clear
    val shape = RoundedCornerShape(18.dp)
    val bg = if (c.isDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.62f)
    val edge = if (c.isDark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.78f)

    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, edge, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leading != null) {
            CompositionLocalProvider(LocalContentColor provides c.muted) {
                leading()
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(placeholder, style = ClearType.body, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = ClearType.body.copy(color = c.ink),
                singleLine = singleLine,
                maxLines = maxLines,
                cursorBrush = SolidColor(accent),
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
            )
        }
        trailing?.invoke()
    }
}

/**
 * Floating translucent capsule toast (`GlassToast`) sliding down from top chrome or up from dock.
 */
@Composable
fun GlassToast(
    message: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = clear
    val reduce = LocalMotionPolicy.current.reduceMotion
    val anim = remember { Animatable(0f) }

    LaunchedEffect(message, reduce) {
        if (message != null) {
            if (reduce) anim.snapTo(1f)
            else anim.animateTo(1f, Fluid.follow(bounceScale = 1.05f))
            delay(3600L)
            if (!reduce) anim.animateTo(0f, Fluid.dismiss())
            onDismiss()
        } else {
            anim.snapTo(0f)
        }
    }

    if (message.isNullOrBlank() && anim.value <= 0.01f) return

    Row(
        modifier
            .graphicsLayer {
                alpha = anim.value.coerceIn(0f, 1f)
                val s = 0.92f + 0.08f * anim.value
                scaleX = s
                scaleY = s
                translationY = (1f - anim.value) * 24f
            }
            .shadow(12.dp, CircleShape)
            .clip(CircleShape)
            .background(c.frost, CircleShape)
            .border(1.dp, c.rim, CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(Candy.Sky),
        )
        Text(
            text = message.orEmpty(),
            style = ClearType.chip.copy(fontWeight = FontWeight.Medium),
            color = c.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
