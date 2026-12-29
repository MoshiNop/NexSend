package app.nexsend.ui.soft

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.art.DialLandscape
import app.nexsend.ui.art.DialPlane
import app.nexsend.ui.art.FlightTo
import app.nexsend.ui.art.PaperBurst
import app.nexsend.ui.art.landing
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.theme.LocalSoftMotion
import app.nexsend.ui.theme.LocalSoftWindowLayout
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.SoftWindowWidthClass
import app.nexsend.ui.theme.soft
import kotlinx.coroutines.delay

/** The icon that stands for a device of the given platform. */
fun softPlatformIcon(platform: String?): ImageVector {
    val p = platform.orEmpty().lowercase()
    return when {
        p.contains("android") || p.contains("ios") || p.contains("iphone") || p.contains("phone") -> LucideIcons.Smartphone
        p.contains("mac") || p.contains("linux") || p.contains("laptop") -> LucideIcons.Laptop
        p.contains("windows") || p.contains("desktop") || p.contains("tv") -> LucideIcons.Monitor
        p.contains("browser") || p.contains("web") -> LucideIcons.Globe
        else -> LucideIcons.Smartphone
    }
}

/** A tone and its ink, picked from a name so the same device keeps its color everywhere. */
@Composable
@ReadOnlyComposable
fun softSeedTone(seed: String): Pair<Color, Color> {
    val s = soft
    var h = 0
    for (ch in seed) h = h * 31 + ch.code
    return when ((if (h < 0) -h else h) % 6) {
        0 -> s.lavender to s.lavenderInk
        1 -> s.sky to s.skyInk
        2 -> s.mint to s.mintInk
        3 -> s.peach to s.peachInk
        4 -> s.pink to s.pinkInk
        else -> s.butter to s.butterInk
    }
}

/**
 * A round avatar: an icon on a tinted disc with a faint ring. Devices pass their platform
 * icon; a person or this device passes a monogram instead.
 */
@Composable
fun SoftAvatar(
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector = LucideIcons.Smartphone,
    iconTint: Color = soft.ink,
    monogram: String? = null,
    size: Dp = 40.dp,
) {
    Box(
        modifier = modifier
            .size(size)
            .softSurface(backgroundColor, CircleShape, iconTint.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center,
    ) {
        if (monogram != null) {
            Text(
                text = monogram,
                style = SoftType.itemTitle.copy(fontSize = (size.value * 0.40f).sp, lineHeight = (size.value * 0.5f).sp),
                color = iconTint,
                maxLines = 1,
            )
        } else {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(size * 0.46f))
        }
    }
}

/** The first letter of a name, for a monogram avatar. */
fun softMonogram(name: String): String =
    name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "N"

/**
 * The line that opens every main screen: this device and who can find it, then search and
 * settings as round buttons. Tapping the name opens the choice of who can find it.
 */
@Composable
fun SoftHeader(
    alias: String,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    status: String = "",
    live: Boolean = true,
    onOpenStatus: () -> Unit = {},
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(16.dp))
                .softPressable(pressedScale = 0.98f, onClick = onOpenStatus)
                .testTag("header_visibility")
                .semantics(mergeDescendants = true) {
                    contentDescription = "$alias. $status. Change who can find this device"
                }
                .padding(vertical = 6.dp),
        ) {
            Text(
                text = alias,
                style = SoftType.itemTitle,
                color = s.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SoftLiveDot(color = if (live) s.ok else s.ink3)
                Text(
                    text = status,
                    style = SoftType.meta,
                    color = s.ink2,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = LucideIcons.ChevronDown,
                    contentDescription = null,
                    tint = s.ink2,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        SoftCircleButton(
            icon = LucideIcons.Search,
            contentDescription = "Search files and nearby devices",
            onClick = onOpenSearch,
            size = 42.dp,
            iconSize = 18.dp,
            modifier = Modifier.testTag("header_search_button"),
        )
        SoftCircleButton(
            icon = LucideIcons.SlidersHorizontal,
            contentDescription = "Settings",
            onClick = onOpenSettings,
            size = 42.dp,
            iconSize = 18.dp,
            modifier = Modifier.testTag("header_settings_avatar"),
        )
    }
}

/**
 * The top of a pushed screen (Settings, Network): a back button, an optional action, and the
 * screen's title set large beneath them.
 */
@Composable
fun SoftSubScreenTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector? = null,
    trailingContentDescription: String? = null,
    onTrailingClick: (() -> Unit)? = null,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SoftCircleButton(
                icon = LucideIcons.ChevronLeft,
                contentDescription = "Back",
                onClick = onBack,
                size = 42.dp,
                iconSize = 18.dp,
                modifier = Modifier.testTag("subscreen_back_button"),
            )
            if (trailingIcon != null && onTrailingClick != null) {
                SoftCircleButton(
                    icon = trailingIcon,
                    contentDescription = trailingContentDescription ?: "More options",
                    onClick = onTrailingClick,
                    size = 42.dp,
                    iconSize = 18.dp,
                )
            }
        }
        SoftScreenTitle(title = title)
    }
}

data class SoftNavTabItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val badge: String? = null,
)

/** How the dock is measured. The two halves are equally wide, so the plus is always in the middle. */
private object Dock {
    val height = 62.dp
    val pad = 6.dp
    val tab = 62.dp
    val plus = 48.dp
    /** The room the plus keeps on each side. */
    val plusGap = 7.dp
    val mark = 24.dp
}

/**
 * The dock: a floating pill with the four destinations and the Send action exactly in its middle.
 * Every destination shows its name, and a line of the accent slides to the chosen one. On a screen
 * too narrow for the names, the dock keeps to icons.
 */
@Composable
fun SoftBottomBar(
    leftTabs: List<SoftNavTabItem>,
    rightTabs: List<SoftNavTabItem>,
    selectedTabId: String,
    onSelectTab: (String) -> Unit,
    onSendFabClick: () -> Unit,
    sendLabel: String = "Send",
    modifier: Modifier = Modifier,
) {
    val s = soft
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val tabs = leftTabs + rightTabs
    val labels = tabs.map { it.label }
    val widest = remember(labels, density.density, density.fontScale) {
        with(density) {
            labels.maxOfOrNull { measurer.measure(it, SoftType.dockTab, maxLines = 1, softWrap = false).size.width }
                ?.toDp() ?: 0.dp
        }
    }
    val reduced = LocalSoftMotion.current.reduced
    // The plus turns a quarter each time it is used.
    var sends by remember { mutableIntStateOf(0) }
    val plusTurn by animateFloatAsState(
        targetValue = sends * 90f,
        animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.55f),
        label = "dock_plus",
    )
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            // The list behind the dock fades into the paper, so nothing is read through it.
            .background(Brush.verticalGradient(0f to s.canvas.copy(alpha = 0f), 0.45f to s.canvas.copy(alpha = 0.92f), 1f to s.canvas))
            .navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(start = 12.dp, end = 12.dp, top = 22.dp, bottom = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        val half = maxOf(leftTabs.size, rightTabs.size).coerceAtLeast(1)
        val plusRoom = Dock.plus + Dock.plusGap * 2
        val tabWidth = minOf(Dock.tab, (maxWidth - plusRoom - Dock.pad * 2) / (half * 2))
        // All names share one size. They step down a little before they are left out.
        val labelScale = if (widest > 0.dp) minOf(1f, (tabWidth - 7.dp) / widest) else 1f
        val showLabels = labelScale >= 0.72f

        val chosen = tabs.indexOfFirst { it.id == selectedTabId }
        val slot = if (chosen < leftTabs.size) chosen + (half - leftTabs.size) else half + (chosen - leftTabs.size)
        Box(
            modifier = Modifier
                .shadow(
                    elevation = 14.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.30f),
                    spotColor = Color.Black.copy(alpha = 0.30f),
                )
                .softSurface(s.card, CircleShape, s.ink.copy(alpha = 0.14f)),
        ) {
            SoftDockMark(
                slot = slot.coerceAtLeast(0),
                shown = chosen >= 0,
                half = half,
                tabWidth = tabWidth,
                modifier = Modifier.matchParentSize(),
            )
            Row(
                modifier = Modifier
                    .height(Dock.height)
                    .padding(horizontal = Dock.pad),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                @Composable
                fun side(items: List<SoftNavTabItem>, alignment: Alignment.Horizontal) = Row(
                    modifier = Modifier.width(tabWidth * half),
                    horizontalArrangement = Arrangement.aligned(alignment),
                ) {
                    items.forEach { tab ->
                        SoftDockTab(
                            tab = tab,
                            selected = tab.id == selectedTabId,
                            width = tabWidth,
                            labelScale = if (showLabels) labelScale else 0f,
                            onClick = { onSelectTab(tab.id) },
                        )
                    }
                }
                side(leftTabs, Alignment.End)
                Box(
                    modifier = Modifier
                        .padding(horizontal = Dock.plusGap)
                        .size(Dock.plus)
                        .clip(CircleShape)
                        .background(s.accent, CircleShape)
                        .softPressable(
                            pressedScale = 0.88f,
                            onClick = {
                                sends++
                                onSendFabClick()
                            },
                        )
                        .testTag("bottom_send_fab")
                        .semantics {
                            role = Role.Button
                            contentDescription = "$sendLabel files"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = LucideIcons.Plus,
                        contentDescription = null,
                        tint = s.onAccent,
                        modifier = Modifier
                            .size(23.dp)
                            .graphicsLayer { rotationZ = plusTurn },
                    )
                }
                side(rightTabs, Alignment.Start)
            }
        }
    }
}

/**
 * The line under the chosen destination. Its front end leaves first and its back end follows, so it
 * stretches on the way. Only its drawing changes while it slides.
 */
@Composable
private fun SoftDockMark(slot: Int, shown: Boolean, half: Int, tabWidth: Dp, modifier: Modifier = Modifier) {
    val reduced = LocalSoftMotion.current.reduced
    val color = soft.accent
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val place = tabWidth * slot + if (slot >= half) Dock.plus + Dock.plusGap * 2 else 0.dp
    val front by animateFloatAsState(
        targetValue = place.value,
        animationSpec = if (reduced) snap() else spring(stiffness = 620f, dampingRatio = 0.86f),
        label = "dock_mark_front",
    )
    val back by animateFloatAsState(
        targetValue = place.value,
        animationSpec = if (reduced) snap() else spring(stiffness = 260f, dampingRatio = 0.92f),
        label = "dock_mark_back",
    )
    val visible by animateFloatAsState(if (shown) 1f else 0f, tween(200), label = "dock_mark")
    Spacer(
        modifier.drawBehind {
            if (visible <= 0f) return@drawBehind
            val thick = 3.dp.toPx()
            val inset = (Dock.pad + (tabWidth - Dock.mark) / 2).toPx()
            val from = minOf(front, back).dp.toPx() + inset
            val to = maxOf(front, back).dp.toPx() + inset + Dock.mark.toPx()
            drawRoundRect(
                color = color,
                topLeft = Offset(if (rtl) size.width - to else from, size.height - 4.5.dp.toPx() - thick),
                size = Size(to - from, thick),
                cornerRadius = CornerRadius(thick / 2f),
                alpha = visible,
            )
        },
    )
}

/** The small count on a destination's icon. */
@Composable
private fun SoftNavBadge(text: String, modifier: Modifier = Modifier) {
    val s = soft
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
            .background(s.accent, CircleShape)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = SoftType.micro.copy(fontSize = 9.sp, lineHeight = 11.sp, letterSpacing = 0.sp),
            color = s.onAccent,
            maxLines = 1,
        )
    }
}

/** One destination of the dock: its icon, and its name beneath unless [labelScale] is 0. */
@Composable
private fun SoftDockTab(
    tab: SoftNavTabItem,
    selected: Boolean,
    width: Dp,
    labelScale: Float,
    onClick: () -> Unit,
) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    val fg by animateColorAsState(
        targetValue = if (selected) s.ink else s.ink2,
        animationSpec = tween(240),
        label = "dock_fg",
    )
    // The icon hops as its destination opens.
    val hop = remember { Animatable(0f) }
    val before = remember { booleanArrayOf(selected) }
    LaunchedEffect(selected) {
        val opened = selected && !before[0]
        before[0] = selected
        if (opened && !reduced) {
            hop.snapTo(0f)
            hop.animateTo(1f, tween(420, easing = LinearOutSlowInEasing))
        }
    }
    Column(
        modifier = Modifier
            .size(width = width, height = Dock.height - 6.dp)
            .clip(RoundedCornerShape(20.dp))
            .softPressable(onClick = onClick, role = Role.Tab, pressedScale = 0.92f)
            .testTag("nav_tab_${tab.id.lowercase()}")
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = selected
                contentDescription = if (tab.badge != null) "${tab.label}, ${tab.badge}" else tab.label
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                imageVector = tab.icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer {
                        val lift = kotlin.math.sin(hop.value * Math.PI).toFloat()
                        translationY = -5.dp.toPx() * lift
                        rotationZ = -10f * lift
                    },
            )
            if (tab.badge != null) {
                SoftNavBadge(tab.badge, modifier = Modifier.offset(x = 9.dp, y = (-6).dp))
            }
        }
        if (labelScale > 0f) {
            Text(
                text = tab.label,
                style = SoftType.dockTab.copy(
                    fontSize = SoftType.dockTab.fontSize * labelScale,
                    lineHeight = SoftType.dockTab.lineHeight * labelScale,
                ),
                color = fg,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** A destination on the tablet rail: its icon in a round well, its name beneath. */
@Composable
private fun SoftRailTab(
    tab: SoftNavTabItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val s = soft
    val well by animateColorAsState(
        targetValue = if (selected) s.muted else s.muted.copy(alpha = 0f),
        animationSpec = tween(240),
        label = "rail_well",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) s.ink else s.ink.copy(alpha = 0.55f),
        animationSpec = tween(240),
        label = "rail_fg",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .softPressable(onClick = onClick, role = Role.Tab, pressedScale = 0.95f)
            .testTag("nav_tab_${tab.id.lowercase()}")
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = selected
                contentDescription = if (tab.badge != null) "${tab.label}, ${tab.badge}" else tab.label
            }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(well, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(tab.icon, contentDescription = null, tint = fg, modifier = Modifier.size(22.dp))
            }
            if (tab.badge != null) SoftNavBadge(tab.badge)
        }
        SoftFitText(
            text = tab.label,
            style = SoftType.tab.copy(fontSize = 11.5.sp, lineHeight = 14.sp),
            color = fg,
        )
    }
}

/**
 * Tablet-adapted vertical Soft Navigation Rail.
 */
@Composable
fun SoftNavRail(
    tabs: List<SoftNavTabItem>,
    selectedTabId: String,
    alias: String,
    onSelectTab: (String) -> Unit,
    onSendFabClick: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .width(92.dp)
            .padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
    ) {
        val compactHeight = maxHeight < 460.dp
        val railColumnModifier = Modifier
            .fillMaxSize()
            .softSurface(s.card, RoundedCornerShape(28.dp), s.line)
            .then(if (compactHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(vertical = if (compactHeight) 10.dp else 16.dp, horizontal = 8.dp)

        Column(
            modifier = railColumnModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compactHeight) 8.dp else 12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(if (compactHeight) 46.dp else 52.dp)
                    .clip(CircleShape)
                    .background(s.accent, CircleShape)
                    .softPressable(pressedScale = 0.92f, onClick = onSendFabClick)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Send files"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(LucideIcons.Plus, contentDescription = null, tint = s.onAccent, modifier = Modifier.size(22.dp))
            }

            tabs.forEach { tab ->
                SoftRailTab(
                    tab = tab,
                    selected = tab.id == selectedTabId,
                    onClick = { onSelectTab(tab.id) },
                )
            }

            if (!compactHeight) {
                Spacer(Modifier.weight(1f))
            } else {
                Spacer(Modifier.height(4.dp))
            }

            SoftCircleButton(
                icon = LucideIcons.SlidersHorizontal,
                contentDescription = "Settings for $alias",
                onClick = onOpenSettings,
                size = 44.dp,
                iconSize = 18.dp,
            )
        }
    }
}

/**
 * A feature tile (Send, Receive, Hotspot, Room, Vault, Trash): its name in small capitals with
 * an arrow at the top, and at the bottom a figure with a line of status beneath it. A tile on
 * the accent container shows its figure in the accent.
 *
 * With a [picture] the tile shows it instead of the arrow. [pictureWidth] is the room it takes at
 * the end of the tile, which the text keeps clear of; without it the picture is a small one that
 * sits in the arrow's place.
 */
@Composable
fun SoftPastelTile(
    title: String,
    subtitle: String,
    backgroundColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 150.dp,
    value: String? = null,
    arrow: ImageVector = LucideIcons.ArrowUpRight,
    pictureWidth: Dp = 0.dp,
    picture: (@Composable () -> Unit)? = null,
) {
    val s = soft
    val shape = RoundedCornerShape(28.dp)
    val onAccent = backgroundColor == s.accentSoft
    val beside = picture != null && pictureWidth > 0.dp
    Box(
        modifier = modifier
            .softSurface(backgroundColor, shape, if (onAccent) s.accentLine else s.line)
            .softPressable(pressedScale = 0.96f, onClick = onClick),
    ) {
    if (beside) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 8.dp),
        ) { picture?.invoke() }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = height)
            .padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SoftLabel(text = title, modifier = Modifier.weight(1f), maxLines = 2)
            if (picture != null) {
                Box(modifier = Modifier.height(if (beside) 18.dp else 38.dp), contentAlignment = Alignment.Center) {
                    if (!beside) picture()
                }
            } else Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(if (onAccent) s.accent.copy(alpha = 0.14f) else s.muted, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = arrow,
                    contentDescription = null,
                    tint = if (onAccent) s.accentText else s.ink,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Column(modifier = Modifier.padding(top = 14.dp, end = if (beside) pictureWidth - 2.dp else 0.dp)) {
            if (value != null) {
                SoftFitText(
                    text = value,
                    style = SoftType.tileNumber,
                    color = if (onAccent) s.accentText else s.ink,
                    minScale = 0.6f,
                    textAlign = TextAlign.Start,
                )
            }
            Text(
                text = subtitle,
                style = if (value != null) SoftType.meta else SoftType.itemTitle,
                color = if (value != null) s.ink2 else s.ink,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = if (value != null) 2.dp else 0.dp),
            )
        }
    }
    }
}

/**
 * A small action tile: an icon on the tone of its kind, with its label beneath.
 *
 * On its own the label fits itself to the tile. In a [SoftQuickTileRow] the row passes one
 * [labelScale] and [labelLines] for all its tiles, so they share a type size and a height.
 */
@Composable
fun SoftQuickTile(
    label: String,
    icon: ImageVector,
    iconBg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTint: Color = soft.ink,
    labelScale: Float? = null,
    labelLines: Int = 1,
    /** Puts the picture and the label in the middle of the tile instead of at its start. */
    centered: Boolean = false,
    picture: (@Composable () -> Unit)? = null,
) {
    val s = soft
    Column(
        modifier = modifier
            .softSurface(s.card, RoundedCornerShape(18.dp), s.line)
            .softPressable(pressedScale = 0.95f, onClick = onClick)
            .padding(horizontal = QuickTilePadding, vertical = 12.dp),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (picture != null) picture() else SoftIconBox(icon = icon, background = iconBg, tint = iconTint, size = 36.dp)
        if (labelScale == null) {
            SoftFitText(
                text = label,
                style = SoftType.chip,
                color = s.ink,
                minScale = 0.86f,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                fallbackLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            val style = SoftType.chip
            Text(
                text = label,
                style = style.copy(fontSize = style.fontSize * labelScale, lineHeight = style.lineHeight * labelScale),
                color = s.ink,
                maxLines = labelLines,
                softWrap = labelLines > 1,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private val QuickTilePadding = 8.dp

/** The smallest a quick-tile label may be drawn on one line, as a share of its normal size. */
private const val QUICK_TILE_MIN_SCALE = 0.84f

/** The smallest it may be drawn on two lines, where the aim is to keep each word whole. */
private const val QUICK_TILE_MIN_WRAPPED_SCALE = 0.7f

/** One tile of a [SoftQuickTileRow]. */
data class SoftQuickAction(
    val label: String,
    val icon: ImageVector,
    val iconBg: Color,
    val iconTint: Color,
    val testTag: String?,
    val onClick: () -> Unit,
    /** Shown in place of the icon. */
    val picture: (@Composable () -> Unit)? = null,
)

/**
 * The type size and line count that let every label of a row of tiles fit: [scale] is the share
 * of the normal size, [lines] is 1 when the widest label fits on a line at [minScale] or more and
 * 2 otherwise, in which case the scale is the one that keeps the widest single word on a line,
 * down to [minWrappedScale], so a word is not broken in two.
 */
internal data class QuickTileLabelFit(val scale: Float, val lines: Int)

internal fun quickTileLabelFit(
    widestLabelPx: Float,
    widestWordPx: Float,
    availablePx: Float,
    minScale: Float = QUICK_TILE_MIN_SCALE,
    minWrappedScale: Float = QUICK_TILE_MIN_WRAPPED_SCALE,
): QuickTileLabelFit {
    if (availablePx <= 0f || widestLabelPx <= 0f) return QuickTileLabelFit(1f, 1)
    val oneLine = availablePx / widestLabelPx
    if (oneLine >= minScale) return QuickTileLabelFit(oneLine.coerceAtMost(1f), 1)
    val perWord = if (widestWordPx <= 0f) 1f else availablePx / widestWordPx
    return QuickTileLabelFit(perWord.coerceIn(minWrappedScale, 1f), 2)
}

/**
 * A row of equal action tiles. The labels are measured together, so every tile uses the same
 * type size and the same number of lines, and all tiles are as tall as the tallest.
 */
@Composable
fun SoftQuickTileRow(
    actions: List<SoftQuickAction>,
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    centered: Boolean = false,
) {
    if (actions.isEmpty()) return
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val tileWidth = (maxWidth - spacing * (actions.size - 1)) / actions.size
        val availablePx = with(density) { (tileWidth - QuickTilePadding * 2).toPx() }
        val style = SoftType.chip
        val fit = remember(actions.map { it.label }, availablePx, density.fontScale) {
            fun width(text: String) =
                measurer.measure(text = text, style = style, maxLines = 1, softWrap = false).size.width.toFloat()
            quickTileLabelFit(
                widestLabelPx = actions.maxOf { width(it.label) },
                widestWordPx = actions.maxOf { action -> action.label.split(' ').maxOf { width(it) } },
                availablePx = availablePx,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            actions.forEach { action ->
                SoftQuickTile(
                    label = action.label,
                    icon = action.icon,
                    iconBg = action.iconBg,
                    iconTint = action.iconTint,
                    onClick = action.onClick,
                    labelScale = fit.scale,
                    labelLines = fit.lines,
                    centered = centered,
                    picture = action.picture,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier),
                )
            }
        }
    }
}

/**
 * Text with a control at its end. The control sits beside the text while it leaves the text
 * most of the width and does not make it wrap; otherwise it drops beneath instead, so the text
 * is never squeezed into a sliver.
 */
@Composable
private fun SoftTextWithTrailing(
    centerTrailing: Boolean,
    trailing: (@Composable () -> Unit)?,
    text: @Composable () -> Unit,
) {
    Layout(
        content = {
            Box { text() }
            if (trailing != null) Box { trailing() }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        if (measurables.size < 2) {
            val only = measurables[0].measure(loose)
            return@Layout layout(constraints.maxWidth, only.height) { only.placeRelative(0, 0) }
        }
        val gap = 10.dp.roundToPx()
        val end = measurables[1].measure(loose)
        val besideWidth = constraints.maxWidth - end.width - gap
        // Beside only while that costs the text no extra line: a name that would wrap, or break
        // inside a word, to make room keeps the full width and the control drops beneath it.
        val beside = end.width + gap <= constraints.maxWidth * 0.4f &&
            measurables[0].minIntrinsicHeight(besideWidth) <= measurables[0].minIntrinsicHeight(constraints.maxWidth)
        if (beside) {
            val body = measurables[0].measure(loose.copy(maxWidth = besideWidth))
            val height = maxOf(body.height, end.height)
            layout(constraints.maxWidth, height) {
                body.placeRelative(0, if (centerTrailing) (height - body.height) / 2 else 0)
                end.placeRelative(
                    constraints.maxWidth - end.width,
                    if (centerTrailing) (height - end.height) / 2 else 0,
                )
            }
        } else {
            val body = measurables[0].measure(loose)
            val below = 8.dp.roundToPx()
            layout(constraints.maxWidth, body.height + below + end.height) {
                body.placeRelative(0, 0)
                end.placeRelative(0, body.height + below)
            }
        }
    }
}

/**
 * A list row: leading icon or thumbnail, a title that may take two lines, a line of details
 * and an optional trailing control.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoftFileRow(
    title: String,
    meta: String,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    /**
     * Actions for this row, laid out under the text and wrapping when they need to. Use this
     * instead of `trailing` for more than one control, so the title keeps the row's width.
     */
    actions: (@Composable () -> Unit)? = null,
    /** A small control, such as a menu button, that stays at the end of the row whatever the title's length. */
    end: (@Composable () -> Unit)? = null,
) {
    val s = soft
    val shape = RoundedCornerShape(22.dp)
    val bg by animateColorAsState(
        targetValue = if (selected) s.accentSoft else s.card,
        animationSpec = tween(220),
        label = "row_bg",
    )
    val edge by animateColorAsState(
        targetValue = if (selected) s.accentLine else s.line,
        animationSpec = tween(220),
        label = "row_edge",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 66.dp)
            .softSurface(bg, shape, edge)
            .let { if (onClick != null) it.softPressable(pressedScale = 0.985f, onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = if (actions != null) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        leading()
        // With actions, `trailing` shares only the title's line: the actions beneath keep the
        // full width of the text column.
        Column(modifier = Modifier.weight(1f)) {
            SoftTextWithTrailing(
                centerTrailing = actions == null,
                trailing = trailing,
            ) {
                Column {
                    Text(
                        text = title,
                        style = SoftType.itemTitle,
                        color = s.ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            style = SoftType.meta,
                            color = s.ink2,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            if (actions != null) {
                FlowRow(
                    modifier = Modifier.padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    actions()
                }
            }
        }
        end?.invoke()
    }
}

data class SoftStorageBarItem(
    val label: String,
    val percent: Int,
    val fillColor: Color,
    val textColor: Color,
)

/**
 * Storage use as one thin bar split by kind, with a legend beneath. Each legend entry is a
 * button that filters the list to that kind.
 */
@Composable
fun SoftStorageBars(
    items: List<SoftStorageBarItem>,
    onBarClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // The bar fills from the start once, by scaling: the segments keep their proportions.
    val grown by animateFloatAsState(
        targetValue = 1f,
        animationSpec = if (reduced) snap() else tween(durationMillis = 700, easing = SoftEase),
        label = "storage_bar",
    )
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(CircleShape)
                .background(s.track, CircleShape),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = grown
                        transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                    },
            ) {
                items.forEach { item ->
                    val share = item.percent.coerceIn(0, 100) / 100f
                    if (share > 0.004f) {
                        Box(
                            modifier = Modifier
                                .weight(share)
                                .fillMaxHeight()
                                .background(item.fillColor),
                        )
                    }
                }
                val rest = 1f - items.sumOf { it.percent.coerceIn(0, 100) } / 100f
                if (rest > 0.004f) {
                    Spacer(Modifier.weight(rest))
                }
            }
        }
        items.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pair.forEach { item ->
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .softPressable(pressedScale = 0.97f, onClick = { onBarClick(item.label) })
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(item.fillColor, RoundedCornerShape(2.dp)),
                        )
                        SoftFitText(
                            text = item.label.uppercase(),
                            style = SoftType.label,
                            color = s.ink2,
                            minScale = 0.8f,
                            textAlign = TextAlign.Start,
                            fallbackLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${item.percent.coerceIn(0, 100)}%",
                            style = SoftType.label,
                            color = s.ink,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** The easing every entrance and slide shares: quick to leave, long to settle. */
val SoftEase = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/**
 * Progress as a dial: seventy-two ticks that light up in turn around a small landscape, and the
 * paper plane that flies the ring. When everything has arrived the ring fills with the accent, the
 * sun rises to the exact middle with a check mark, and scraps of paper fly. Only drawing and layers
 * change as progress moves; nothing is laid out again.
 */
@Composable
fun SoftProgressDial(
    progress: Float,
    modifier: Modifier = Modifier,
    live: Boolean = true,
    done: Boolean = false,
    maxSize: Dp = 300.dp,
    content: @Composable () -> Unit,
) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    val clamped = progress.coerceIn(0f, 1f)
    // Progress arrives a few times a second; the spring makes one steady movement of it.
    val shown by animateFloatAsState(
        targetValue = clamped,
        animationSpec = if (reduced) snap() else spring(stiffness = 45f, dampingRatio = 1f, visibilityThreshold = 0.0004f),
        label = "dial_progress",
    )
    val filled by animateFloatAsState(
        targetValue = if (done) 1f else 0f,
        animationSpec = if (reduced) snap() else tween(durationMillis = 900, easing = SoftEase),
        label = "dial_filled",
    )
    val off = s.track
    val on = s.ink
    val head = s.accent
    Box(
        modifier = modifier
            .sizeIn(maxWidth = maxSize, maxHeight = maxSize)
            .fillMaxWidth()
            .aspectRatio(1f)
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f)
            },
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    val ticks = 72
                    val lit = (shown * ticks + 0.5f).toInt()
                    val radius = size.minDimension / 2f
                    val inner = radius * (126f / 150f)
                    val outer = radius * (141f / 150f)
                    val stroke = 2.2.dp.toPx()
                    for (i in 0 until ticks) {
                        val angle = (i.toDouble() / ticks) * 2.0 * Math.PI - Math.PI / 2.0
                        val cos = Math.cos(angle).toFloat()
                        val sin = Math.sin(angle).toFloat()
                        val leads = i == lit - 1 && live && !done
                        val won = i < filled * ticks
                        // A wave runs along the ring as it fills.
                        val swell = if (filled > 0f && filled < 1f) {
                            (1f - kotlin.math.abs(i - filled * ticks) / 7f).coerceAtLeast(0f)
                        } else {
                            0f
                        }
                        drawLine(
                            color = if (leads || won) head else if (i < lit) on else off,
                            start = Offset(center.x + cos * inner, center.y + sin * inner),
                            end = Offset(
                                center.x + cos * (outer + swell * radius * 0.05f),
                                center.y + sin * (outer + swell * radius * 0.05f),
                            ),
                            strokeWidth = if (leads) stroke * 1.4f else stroke,
                            cap = StrokeCap.Round,
                        )
                    }
                },
        )
        DialLandscape(
            progress = { shown },
            done = done,
            live = live,
            modifier = Modifier.fillMaxSize(230f / 300f),
        )
        content()
        DialPlane(progress = { shown }, live = live, visible = !done && live)
        PaperBurst(play = done, modifier = Modifier.fillMaxSize())
    }
}

/** One figure with its caption, for a row of statistics. */
@Composable
private fun SoftStatCell(value: String, caption: String, modifier: Modifier = Modifier) {
    val s = soft
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SoftFitText(
            text = value,
            style = SoftType.statNumber,
            color = s.ink,
            minScale = 0.62f,
            textAlign = TextAlign.Start,
            fallbackLines = 2,
        )
        SoftLabel(text = caption, maxLines = 2)
    }
}

/**
 * The transfer in focus: the device it is with, the dial showing how far it is, how fast and how
 * long, and the two actions that apply to it.
 */
@Composable
fun SoftTransferHeroCard(
    title: String,
    subtitle: String,
    percent: Int,
    speedText: String,
    etaText: String,
    isPaused: Boolean,
    isTerminal: Boolean,
    onPauseOrResume: () -> Unit,
    /** Stops a transfer that runs, and takes one that has ended off the page. */
    onCancelOrDismiss: () -> Unit,
    /** Set when a transfer that failed or was cancelled can be sent again. */
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    stateLabel: String? = if (isPaused) "Paused" else null,
    /** The device at the other end, drawn beside the title. */
    peerName: String = "",
    peerPlatform: String? = null,
    /** Set once everything has arrived: the line that says so, shown in the dial. */
    doneText: String? = null,
    /** The code both devices show while the other one has not accepted yet. */
    codeToCompare: String? = null,
) {
    val s = soft
    val clamped = percent.coerceIn(0, 100)
    val window = LocalSoftWindowLayout.current

    val header: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (peerName.isNotEmpty()) {
                DevicePicture(peerPlatform, peerName, modifier = Modifier.landing(), size = 50.dp)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = SoftType.tileTitle,
                    color = s.ink,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                SoftLabel(text = subtitle, maxLines = 3)
            }
        }
    }

    // Speed and time left mean nothing once a transfer has ended, or before it starts.
    val figures: (@Composable () -> Unit)? = if (isTerminal || doneText != null || codeToCompare != null) null else ({
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .softSurface(s.card, RoundedCornerShape(24.dp), s.line),
        ) {
            SoftStatCell(value = speedText, caption = "Speed", modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(1.dp)
                    .background(s.line),
            )
            SoftStatCell(value = etaText, caption = "Time", modifier = Modifier.weight(1f))
        }
    })

    val actions: @Composable () -> Unit = {
        SoftButtonRow(
            modifier = Modifier.fillMaxWidth(),
            spacing = 10.dp,
        ) {
            SoftButton(
                label = if (isTerminal) "Dismiss" else "Cancel",
                variant = SoftButtonVariant.Soft,
                large = true,
                onClick = onCancelOrDismiss,
                modifier = Modifier.testTag("transfer_cancel_or_dismiss_btn"),
            )
            if (isTerminal && onRetry != null) {
                SoftButton(
                    label = "Retry",
                    leadingIcon = LucideIcons.RotateCw,
                    variant = SoftButtonVariant.Primary,
                    large = true,
                    onClick = onRetry,
                    modifier = Modifier.testTag("transfer_retry_btn"),
                )
            }
            if (!isTerminal) {
                SoftButton(
                    label = if (isPaused) "Resume" else "Pause",
                    leadingIcon = if (isPaused) LucideIcons.Play else LucideIcons.Pause,
                    variant = SoftButtonVariant.Primary,
                    large = true,
                    onClick = onPauseOrResume,
                )
            }
        }
    }

    // Small enough that the figures and the buttons are on the screen with it.
    val dialSize = when {
        window.isCompactHeight -> 190.dp
        window.widthClass == SoftWindowWidthClass.Compact -> 212.dp
        else -> 236.dp
    }
    val dial: @Composable () -> Unit = {
        SoftProgressDial(
            progress = clamped / 100f,
            live = !isTerminal && !isPaused,
            done = doneText != null,
            maxSize = dialSize,
        ) {
            val number = SoftType.dialNumber.scaled(dialSize / 300.dp)
            if (doneText != null) {
                SoftFitText(
                    text = doneText,
                    style = SoftType.sectionTitle,
                    color = s.ink,
                    minScale = 0.66f,
                    modifier = Modifier
                        .fillMaxWidth(0.6f)
                        // Below the sun, which carries the check mark in the exact middle.
                        .offset(y = dialSize * 0.205f),
                )
            } else {
                // Nothing moves before the other device accepts, so the code takes the dial.
                if (codeToCompare != null) {
                    SoftFitText(
                        text = codeToCompare,
                        style = number,
                        color = s.ink,
                        minScale = 0.5f,
                        modifier = Modifier.fillMaxWidth(0.56f),
                    )
                } else Row(verticalAlignment = Alignment.Top) {
                    Text(
                        text = clamped.toString(),
                        style = number,
                        color = s.ink,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = "%",
                        style = SoftType.heroNumberUnit,
                        color = s.ink,
                        modifier = Modifier.padding(start = 3.dp, top = 8.dp),
                    )
                }
                val below = if (codeToCompare != null) "Code" else stateLabel
                if (below != null) {
                    SoftLabel(
                        text = below,
                        color = s.ink,
                        maxLines = 1,
                        modifier = Modifier.offset(y = dialSize * 0.2f),
                    )
                }
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        if (maxWidth >= 540.dp) {
            // Room for the dial beside what belongs to it.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Box(Modifier.width(dialSize)) { dial() }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    header()
                    figures?.invoke()
                    actions()
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                header()
                dial()
                figures?.invoke()
                actions()
            }
        }
    }
}

/** The same style at another size. */
private fun TextStyle.scaled(by: Float): TextStyle = copy(fontSize = fontSize * by, lineHeight = lineHeight * by)

/**
 * Where a peer sits around this device on the radar: evenly spaced on an ellipse, starting at
 * the top. Offsets are from the center, as fractions of the two radii.
 */
fun softRadarSlot(index: Int, count: Int): Pair<Float, Float> {
    val n = count.coerceAtLeast(1)
    // Two or four peers sit beside this device rather than above and below it, where labels
    // have the least room.
    val start = if (n == 2 || n == 4) -Math.PI else -Math.PI / 2
    val angle = start + 2 * Math.PI * index / n
    return Math.cos(angle).toFloat() to Math.sin(angle).toFloat()
}

/** How many devices the radar has room for. */
const val SoftRadarCapacity = 6

/**
 * The name under a device on the radar, on two lines at most. A longer one is shortened in the
 * middle, because names often differ at their end ("Living room TV 2"). [whole] shows all of it.
 */
@Composable
private fun SoftRadarName(name: String, whole: Boolean, chosen: Boolean) {
    val s = soft
    val style = SoftType.meta.copy(fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(contentAlignment = Alignment.TopCenter) {
        val room = constraints.maxWidth - with(LocalDensity.current) { 8.dp.roundToPx() }
        val shown = remember(name, whole, room, measurer) {
            if (whole) {
                name
            } else {
                shortenInMiddle(name) { text ->
                    !measurer.measure(
                        text,
                        style.copy(textAlign = TextAlign.Center),
                        maxLines = 2,
                        constraints = Constraints(maxWidth = room.coerceAtLeast(1)),
                    ).hasVisualOverflow
                }
            }
        }
        Text(
            text = shown,
            style = style,
            color = if (chosen) s.accentText else s.ink,
            maxLines = if (whole) 5 else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .background(s.card, RoundedCornerShape(6.dp))
                .padding(horizontal = 4.dp),
        )
    }
}

/** The longest form of [name] that [fits]: whole, or with an ellipsis in place of its middle. */
internal fun shortenInMiddle(name: String, fits: (String) -> Boolean): String {
    if (fits(name)) return name
    fun cut(keep: Int): String {
        var head = (keep + 1) / 2
        var tail = name.length - keep / 2
        // Never between the two halves of one character.
        if (head in 1 until name.length && name[head].isLowSurrogate()) head--
        if (tail in 1 until name.length && name[tail].isLowSurrogate()) tail++
        return name.take(head).trimEnd() + "…" + name.drop(tail).trimStart()
    }
    var low = 2
    var high = name.length - 1
    while (low < high) {
        val middle = (low + high + 1) / 2
        if (fits(cut(middle))) low = middle else high = middle - 1
    }
    return cut(low.coerceAtMost(name.length))
}

/**
 * Nearby devices as a radar: this device is the dot in the middle and the others sit around
 * it. The app never stops looking for devices, so a sweep always turns and a ring travels
 * outwards, also when devices have been found. The sweep and the ring move by rotation and scale
 * only, so they cost no layout and no redraw of the radar.
 */
@Composable
fun SoftNearbyArea(
    peers: List<PeerUiModel>,
    selectedPeerId: String?,
    onPeerTap: (PeerUiModel) -> Unit,
    modifier: Modifier = Modifier,
    tapHint: String = "Tap a device to send",
) {
    val s = soft
    val shape = RoundedCornerShape(28.dp)
    val reduced = LocalSoftMotion.current.reduced
    val visiblePeers = peers.take(SoftRadarCapacity)
    var tapped by remember { mutableStateOf<String?>(null) }
    val selectedPeer = visiblePeers.firstOrNull { it.deviceId == selectedPeerId }
    val areaHeight = if (peers.isEmpty()) 220.dp else 304.dp
    // Labels hang below their discs, so the radar sits a little above the middle of its area.
    val lift = if (peers.isEmpty()) 0.dp else 14.dp
    val ringColor = s.ink.copy(alpha = if (s.isDark) 0.20f else 0.16f)
    val wellColor = s.canvas.copy(alpha = 0.55f)
    val accent = s.accent

    Column(
        modifier = modifier
            .fillMaxWidth()
            .softSurface(s.card, shape, s.line),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(areaHeight),
            contentAlignment = Alignment.Center,
        ) {
            val nodeWidth = if (visiblePeers.size <= 4) 104.dp else 84.dp
            val radiusX = ((maxWidth - nodeWidth) / 2 - 6.dp).coerceIn(60.dp, 150.dp)
            val radiusY = 96.dp
            val outer = minOf(maxWidth, areaHeight - lift * 2) * 0.48f

            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f - lift.toPx())
                val r = outer.toPx()
                drawCircle(color = wellColor, radius = r * 0.36f, center = center)
                listOf(0.36f, 0.68f, 1f).forEach { f ->
                    drawCircle(
                        color = ringColor,
                        radius = r * f,
                        center = center,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }

            if (!reduced) {
                val transition = rememberInfiniteTransition(label = "soft_radar")
                val turn by transition.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(tween(8000, easing = LinearEasing)),
                    label = "sweep",
                )
                val ping by transition.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(2800, easing = LinearOutSlowInEasing)),
                    label = "ping",
                )
                // The sweep: a fading wedge that turns about the middle.
                Canvas(
                    modifier = Modifier
                        .offset(y = -lift)
                        .size(outer * 2)
                        .testTag("radar_sweep")
                        .graphicsLayer { rotationZ = turn },
                ) {
                    drawCircle(
                        brush = Brush.sweepGradient(
                            0f to Color.Transparent,
                            0.70f to Color.Transparent,
                            1f to accent.copy(alpha = 0.24f),
                        ),
                    )
                }
                // The ping: one ring that grows from the middle and fades.
                Box(
                    modifier = Modifier
                        .offset(y = -lift)
                        .size(outer * 2)
                        .graphicsLayer {
                            val scale = 0.05f + 0.95f * ping
                            scaleX = scale
                            scaleY = scale
                            alpha = 1f - ping
                        }
                        .border(1.dp, accent, CircleShape),
                )
            }

            // This device.
            Box(
                modifier = Modifier
                    .offset(y = -lift)
                    .size(26.dp)
                    .background(accent.copy(alpha = 0.20f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .background(accent, CircleShape),
                )
            }

            visiblePeers.forEachIndexed { idx, peer ->
                val (fx, fy) = softRadarSlot(idx, visiblePeers.size)
                val isSelected = peer.deviceId == selectedPeerId
                val named = isSelected || peer.deviceId == tapped
                val glow by animateFloatAsState(
                    targetValue = if (isSelected) 1f else 0f,
                    animationSpec = tween(300),
                    label = "radar_glow",
                )
                val grow by animateFloatAsState(
                    targetValue = if (isSelected) 1.12f else 1f,
                    animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.7f),
                    label = "radar_lift",
                )
                // Each device pops in when it is found, a beat after the one before it.
                val arrive = remember(peer.deviceId) { Animatable(if (reduced) 1f else 0f) }
                LaunchedEffect(peer.deviceId) {
                    if (arrive.value < 1f) {
                        delay(idx * 70L)
                        arrive.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = Spring.StiffnessMediumLow))
                    }
                }
                Column(
                    modifier = Modifier
                        // The one that was tapped shows its whole name, over its neighbours.
                        .zIndex(if (named) 1f else 0f)
                        // The label hangs below the disc, so the disc itself sits on the ring.
                        .offset(x = radiusX * fx, y = radiusY * fy + 15.dp - lift)
                        .width(nodeWidth)
                        .graphicsLayer {
                            val a = arrive.value
                            alpha = a.coerceIn(0f, 1f)
                            scaleX = 0.4f + 0.6f * a
                            scaleY = 0.4f + 0.6f * a
                        }
                        // The whole name may pass the edge of its place.
                        .then(if (named) Modifier else Modifier.clip(RoundedCornerShape(16.dp)))
                        .softPressable(onClick = {
                            tapped = peer.deviceId
                            onPeerTap(peer)
                        })
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            selected = isSelected
                            contentDescription = "Send to ${peer.displayName}, ${peer.platform}"
                        }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = grow
                                scaleY = grow
                            }
                            .size(54.dp)
                            .drawBehind {
                                if (glow > 0f) {
                                    drawCircle(accent, size.minDimension * 0.5f, alpha = 0.10f * glow)
                                    drawCircle(accent, size.minDimension * 0.4f, alpha = 0.12f * glow)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        DevicePicture(peer.platform, peer.displayName, size = 54.dp, form = peer.formFactor)
                    }
                    // Two lines high whatever the name, so the disc never moves.
                    Box(
                        modifier = Modifier
                            // Twice one line: large text sizes do not grow in step with small ones.
                            .height(with(LocalDensity.current) { 15.sp.toDp() } * 2)
                            .wrapContentHeight(Alignment.Top, unbounded = true),
                    ) {
                        SoftRadarName(peer.displayName, whole = named, chosen = isSelected)
                    }
                }
            }

            // Choosing a device sends the plane from this phone to it.
            val chosen = visiblePeers.indexOfFirst { it.deviceId == selectedPeerId }
            FlightTo(
                target = selectedPeerId.takeIf { chosen >= 0 },
                to = if (chosen >= 0) {
                    val (fx, fy) = softRadarSlot(chosen, visiblePeers.size)
                    radiusX * fx to radiusY * fy
                } else {
                    null
                },
                modifier = Modifier.offset(y = -lift),
            )
        }

        Text(
            text = when {
                peers.isEmpty() -> "Looking for devices. Open NexSend on the other device, on the same Wi-Fi."
                selectedPeer != null -> "Ready to send to ${selectedPeer.displayName}"
                else -> tapHint
            },
            style = SoftType.meta,
            color = s.ink2,
            textAlign = TextAlign.Center,
            maxLines = 4,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
        )
    }
}

/**
 * Timeline step wrapper with circular status dot & dotted vertical connector used on Transfers screen.
 */
@Composable
fun SoftTimelineStep(
    done: Boolean,
    showConnectorBelow: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val s = soft
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (showConnectorBelow) {
                Canvas(
                    modifier = Modifier
                        .width(2.dp)
                        .height(54.dp)
                        .offset(y = 26.dp),
                ) {
                    drawLine(
                        color = s.outline,
                        start = Offset(size.width / 2f, 0f),
                        end = Offset(size.width / 2f, size.height),
                        strokeWidth = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (done) s.accent else s.canvas, CircleShape)
                    .then(if (!done) Modifier.border(1.5.dp, s.ink.copy(alpha = 0.36f), CircleShape) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (done) {
                    Icon(
                        imageVector = LucideIcons.Check,
                        contentDescription = null,
                        tint = s.onAccent,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Box(modifier = Modifier.weight(1f)) {
            content()
        }
    }
}
