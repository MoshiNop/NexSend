package app.nexsend.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

@Immutable
data class GlassTab(
    val icon: ImageVector,
    val label: String,
    val badge: String? = null,
    val tint: Color? = null,
)

/**
 * Floating draggable + tappable Liquid Glass bottom navigation capsule (`Tabs.kt`).
 * Features:
 * - Outer translucent glass rail refracting scrolled screen content beneath.
 * - Muted tab items strip on the base layer, plus a sharp tinted active lens pill refracting the
 *   icons underneath as you tap or scrub across the bar.
 */
@Composable
fun GlassTabs(
    tabs: List<GlassTab>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.isEmpty()) return
    val c = clear
    val lum = LocalGlassLuminance.current
    val backdrop = LocalBackdrop.current
    val reduce = LocalMotionPolicy.current.reduceMotion
    val playFeel = rememberFeel()
    val throttled = remember(playFeel) { ThrottledHaptics(playFeel, 48L) }
    val scope = rememberCoroutineScope()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    val safeIndex = selectedIndex.coerceIn(0, tabs.lastIndex)
    val count = tabs.size
    val visualPos = remember { Animatable(safeIndex.toFloat()) }
    val pressProgress = remember { Animatable(0f) }
    var lastHapticTab by remember { mutableIntStateOf(safeIndex) }
    val latestSafeIndex by rememberUpdatedState(safeIndex)
    val latestOnSelected by rememberUpdatedState(onSelected)

    LaunchedEffect(safeIndex, reduce) {
        if (reduce) visualPos.snapTo(safeIndex.toFloat())
        else visualPos.animateTo(safeIndex.toFloat(), GlassMotion.settle())
        lastHapticTab = safeIndex
    }

    val panelBackdrop = rememberLayerBackdrop()
    val glassStyle = GlassSettings.style
    val containerSurface = lum.glassTintColor(c, glassStyle)
    val rimColor = lum.rimColor()
    val capsulePadding = 5.dp
    val density = LocalDensity.current
    val padPx = with(density) { capsulePadding.toPx() }
    val cancelMarginPx = with(density) { 28.dp.toPx() }

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(68.dp)
            .glass(
                shape = CircleShape,
                surface = containerSurface,
                blur = glassStyle.blur,
                style = glassStyle,
                elevation = 14.dp,
                highlightColor = rimColor,
            )
            .pointerInput(count, isRtl, reduce) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val touchSlop = viewConfiguration.touchSlop
                    val innerWidth = (size.width - padPx * 2f).coerceAtLeast(1f)
                    val slotW = (innerWidth / count).coerceAtLeast(1f)

                    fun slotIndexAt(x: Float): Int {
                        val raw = floor(((x - padPx) / slotW)).toInt().coerceIn(0, count - 1)
                        return if (isRtl) (count - 1) - raw else raw
                    }

                    if (!reduce) {
                        scope.launch {
                            pressProgress.animateTo(1f, spring(dampingRatio = 0.65f, stiffness = 750f))
                        }
                    }

                    var dragStarted = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                                ?: break

                            if (!change.pressed) {
                                if (dragStarted) {
                                    val target = visualPos.value.roundToInt().coerceIn(0, count - 1)
                                    if (target != latestSafeIndex) {
                                        latestOnSelected(target)
                                    }
                                    scope.launch {
                                        visualPos.animateTo(
                                            target.toFloat(),
                                            if (reduce) snap() else GlassMotion.settle(),
                                        )
                                    }
                                } else {
                                    val inVerticalBounds =
                                        change.position.y >= -cancelMarginPx &&
                                            change.position.y <= size.height + cancelMarginPx
                                    if (inVerticalBounds) {
                                        val target = slotIndexAt(change.position.x)
                                        if (target != latestSafeIndex) {
                                            playFeel(Feel.Tap)
                                            latestOnSelected(target)
                                        }
                                        scope.launch {
                                            visualPos.animateTo(
                                                target.toFloat(),
                                                if (reduce) snap() else GlassMotion.settle(),
                                            )
                                        }
                                    }
                                }
                                change.consume()
                                break
                            }

                            val totalDx = change.position.x - down.position.x
                            val totalDy = change.position.y - down.position.y
                            if (!dragStarted && abs(totalDx) > touchSlop && abs(totalDx) >= abs(totalDy) * 0.7f) {
                                dragStarted = true
                            }

                            if (dragStarted) {
                                val deltaX = change.positionChange().x
                                change.consume()
                                val stepDelta = (deltaX / slotW) * if (isRtl) -1f else 1f
                                val next = (visualPos.value + stepDelta).coerceIn(0f, (count - 1).toFloat())
                                scope.launch { visualPos.snapTo(next) }
                                val nearest = next.roundToInt().coerceIn(0, count - 1)
                                if (nearest != lastHapticTab) {
                                    lastHapticTab = nearest
                                    throttled.maybe(Feel.Slide)
                                    if (nearest != latestSafeIndex) {
                                        latestOnSelected(nearest)
                                    }
                                }
                            }
                        }
                    } finally {
                        scope.launch {
                            pressProgress.animateTo(0f, spring(dampingRatio = 0.62f, stiffness = 460f))
                        }
                    }
                }
            }
            .padding(capsulePadding),
    ) {
        val slotWidth = maxWidth / count
        val slotWidthPx = with(density) { slotWidth.toPx() }
        val activeTint = tabs.getOrNull(safeIndex)?.tint ?: lum.activeIconColor(c)

        // Base strip captured for lens magnification inside the active pill.
        Row(
            Modifier
                .fillMaxSize()
                .layerBackdrop(panelBackdrop),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { idx, tab ->
                val isSelected = idx == safeIndex
                val mutedFg = lum.inactiveIconColor(c)
                TabItemSlot(
                    tab = tab,
                    foreground = mutedFg,
                    badgeBg = Candy.Sky,
                    selected = isSelected,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics {
                            role = Role.Tab
                            selected = isSelected
                            onClick {
                                if (idx != latestSafeIndex) {
                                    playFeel(Feel.Tap)
                                    latestOnSelected(idx)
                                }
                                true
                            }
                        },
                )
            }
        }

        // Floating liquid lens pill that slides smoothly over the selected item.
        val displaySlot = if (isRtl) (count - 1) - visualPos.value else visualPos.value
        val pillX = (displaySlot * slotWidthPx).roundToInt()
        val pressSwell = if (reduce) 1f else lerp(1f, 1.07f, pressProgress.value)

        val pillShape = CircleShape
        val pillModifier = Modifier
            .offset { IntOffset(pillX, 0) }
            .width(slotWidth)
            .fillMaxHeight()
            .graphicsLayer {
                scaleX = pressSwell
                scaleY = pressSwell
            }
            .then(
                if (backdrop != emptyBackdrop() && glassShaderAvailable && (glassStyle.blur > 0.dp || glassStyle.refraction > 0.dp)) {
                    Modifier.drawBackdrop(
                        backdrop = panelBackdrop,
                        shape = { pillShape },
                        effects = {
                            if (glassStyle.vibrancy) vibrancy()
                            val pillBlur = (glassStyle.blur * 0.35f).toPx()
                            if (pillBlur > 0.5f) blur(pillBlur)
                            if (glassStyle.refraction > 0.dp && glassStyle.lensHeight > 0.dp) {
                                lens(
                                    refractionHeight = (glassStyle.lensHeight * 0.72f).toPx(),
                                    refractionAmount = (glassStyle.refraction * 0.78f).toPx(),
                                    chromaticAberration = glassStyle.dispersion,
                                )
                            }
                        },
                        highlight = {
                            Highlight(
                                width = 1.dp,
                                alpha = ((if (c.isDark) 0.42f else 0.85f) * glassStyle.specular).coerceAtMost(0.95f),
                                style = HighlightStyle.Default(
                                    color = Color.White,
                                    blendMode = if (c.isDark) BlendMode.Plus else BlendMode.SrcOver,
                                ),
                            )
                        },
                        shadow = {
                            Shadow(
                                radius = 8.dp,
                                color = Color.Black.copy(alpha = if (c.isDark) 0.24f else 0.08f),
                            )
                        },
                        onDrawSurface = {
                            drawRect(lum.pillColor(c))
                            drawRect(activeTint.copy(alpha = if (c.isAmoled) 0.30f else if (c.isDark) 0.22f else 0.10f))
                        },
                    )
                } else {
                    Modifier
                        .clip(pillShape)
                        .background(lum.pillColor(c), pillShape)
                        .background(
                            activeTint.copy(alpha = if (c.isAmoled) 0.34f else if (c.isDark) 0.22f else 0.12f),
                            pillShape,
                        )
                        .border(
                            width = 1.dp,
                            color = if (c.isDark) Color.White.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.72f),
                            shape = pillShape,
                        )
                },
            )

        Box(pillModifier, contentAlignment = Alignment.Center) {
            val activeTab = tabs[visualPos.value.roundToInt().coerceIn(0, tabs.lastIndex)]
            val targetFg = if (c.isDark) Color.White else activeTint
            val activeFg by animateColorAsState(targetFg, Fluid.fade(), label = "tabFg")
            TabItemSlot(
                tab = activeTab,
                foreground = activeFg,
                badgeBg = activeTint,
                selected = true,
                bold = true,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun TabItemSlot(
    tab: GlassTab,
    foreground: Color,
    badgeBg: Color,
    selected: Boolean,
    bold: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .semantics { this.selected = selected }
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                imageVector = tab.icon,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier.size(21.dp),
            )
            if (!tab.badge.isNullOrEmpty()) {
                Box(
                    Modifier
                        .offset(x = 8.dp, y = (-3).dp)
                        .background(badgeBg, CircleShape)
                        .padding(horizontal = 4.dp, vertical = 0.5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.badge,
                        style = ClearType.fine.copy(fontWeight = FontWeight.Bold, fontSize = 9.sp),
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = tab.label,
            style = ClearType.hint.copy(
                fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
                fontSize = 11.sp,
            ),
            color = foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
