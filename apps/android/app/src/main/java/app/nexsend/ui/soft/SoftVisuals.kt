package app.nexsend.ui.soft

import androidx.compose.ui.layout.Layout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.theme.LocalSoftMotion
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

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
 * A round avatar: an icon on a tinted disc. Devices pass their platform icon; a person or this
 * device passes a monogram instead.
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
            .clip(CircleShape)
            .background(backgroundColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (monogram != null) {
            Text(
                text = monogram,
                style = SoftType.itemTitle.copy(fontSize = (size.value * 0.42f).sp, lineHeight = (size.value * 0.5f).sp),
                color = iconTint,
                maxLines = 1,
            )
        } else {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(size * 0.48f))
        }
    }
}

/** The first letter of a name, for a monogram avatar. */
fun softMonogram(name: String): String =
    name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "N"

/**
 * Top app header: the NexSend mark and name at the start, search and this device's avatar
 * (which opens Settings) at the end.
 */
@Composable
fun SoftHeader(
    alias: String,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(s.accent, RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LucideIcons.Send,
                contentDescription = null,
                tint = s.onAccent,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = "NexSend",
            style = SoftType.tileTitle.copy(fontWeight = FontWeight.ExtraBold, fontSize = 20.sp),
            color = s.ink,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.weight(1f),
        )
        SoftCircleButton(
            icon = LucideIcons.Search,
            contentDescription = "Search files and nearby devices",
            onClick = onOpenSearch,
            size = 44.dp,
            modifier = Modifier.testTag("header_search_button"),
        )
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .softPressable(onClick = onOpenSettings)
                .testTag("header_settings_avatar")
                .semantics {
                    role = Role.Button
                    contentDescription = "Settings and device profile for $alias"
                },
            contentAlignment = Alignment.Center,
        ) {
            SoftAvatar(
                backgroundColor = s.accentSoft,
                iconTint = s.onAccentSoft,
                monogram = softMonogram(alias),
                size = 44.dp,
            )
        }
    }
}

/**
 * Sub-screen top bar used on Settings and Network screens.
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
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SoftCircleButton(
            icon = LucideIcons.ChevronLeft,
            contentDescription = "Back",
            onClick = onBack,
            size = 44.dp,
            modifier = Modifier.testTag("subscreen_back_button"),
        )
        Text(
            text = title,
            style = SoftType.sheetTitle.copy(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold),
            color = s.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        if (trailingIcon != null && onTrailingClick != null) {
            SoftCircleButton(
                icon = trailingIcon,
                contentDescription = trailingContentDescription ?: "More options",
                onClick = onTrailingClick,
                size = 44.dp,
            )
        }
    }
}

data class SoftNavTabItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val badge: String? = null,
)

/**
 * Material 3 navigation bar: four destinations with a pill indicator behind the chosen icon, and
 * the Send action as a floating button in the middle.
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
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(s.card)
            .navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .height(76.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leftTabs.forEach { tab ->
                SoftNavTabButton(
                    tab = tab,
                    selected = tab.id == selectedTabId,
                    onClick = { onSelectTab(tab.id) },
                    modifier = Modifier.weight(1f),
                )
            }

            Box(
                modifier = Modifier.width(72.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .shadow(
                            elevation = 6.dp,
                            shape = RoundedCornerShape(18.dp),
                            ambientColor = s.accent.copy(alpha = 0.40f),
                            spotColor = s.accent.copy(alpha = 0.40f),
                        )
                        .clip(RoundedCornerShape(18.dp))
                        .background(s.accent, RoundedCornerShape(18.dp))
                        .softPressable(pressedScale = 0.93f, onClick = onSendFabClick)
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
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            rightTabs.forEach { tab ->
                SoftNavTabButton(
                    tab = tab,
                    selected = tab.id == selectedTabId,
                    onClick = { onSelectTab(tab.id) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SoftNavTabButton(
    tab: SoftNavTabItem,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    // The indicator grows out from the icon when its destination is chosen.
    val indicator by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.8f),
        label = "nav_indicator",
    )
    val iconTint by animateColorAsState(
        targetValue = if (selected) s.onAccentSoft else s.ink2,
        animationSpec = tween(200),
        label = "nav_icon",
    )
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 64.dp)
            .clip(RoundedCornerShape(16.dp))
            .softPressable(onClick = onClick, role = Role.Tab, pressedScale = 0.96f)
            .testTag("nav_tab_${tab.id.lowercase()}")
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = selected
                contentDescription = if (tab.badge != null) "${tab.label}, ${tab.badge}" else tab.label
            }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Box(
                modifier = Modifier.size(width = 64.dp, height = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = indicator
                            scaleX = 0.5f + 0.5f * indicator
                        }
                        .clip(CircleShape)
                        .background(s.accentSoft, CircleShape),
                )
                Icon(
                    imageVector = tab.icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(22.dp),
                )
            }
            if (tab.badge != null) {
                Box(
                    modifier = Modifier
                        .offset(x = (-6).dp, y = (-2).dp)
                        .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                        .clip(CircleShape)
                        .background(s.accent, CircleShape)
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.badge,
                        style = SoftType.micro.copy(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold),
                        color = s.onAccent,
                        maxLines = 1,
                    )
                }
            }
        }
        SoftFitText(
            text = tab.label,
            style = SoftType.tab.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold),
            color = if (selected) s.ink else s.ink2,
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
            .clip(RoundedCornerShape(24.dp))
            .background(s.card, RoundedCornerShape(24.dp))
            .then(if (compactHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(vertical = if (compactHeight) 10.dp else 16.dp, horizontal = 8.dp)

        Column(
            modifier = railColumnModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compactHeight) 8.dp else 12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(if (compactHeight) 34.dp else 38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(s.accentSoft, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(LucideIcons.Send, contentDescription = "NexSend", tint = s.onAccentSoft, modifier = Modifier.size(18.dp))
            }

            Box(
                modifier = Modifier
                    .size(if (compactHeight) 48.dp else 56.dp)
                    .shadow(6.dp, RoundedCornerShape(18.dp), ambientColor = s.accent.copy(alpha = 0.40f))
                    .clip(RoundedCornerShape(18.dp))
                    .background(s.accent, RoundedCornerShape(18.dp))
                    .softPressable(onClick = onSendFabClick)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Send files"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(LucideIcons.Plus, contentDescription = null, tint = s.onAccent, modifier = Modifier.size(24.dp))
            }

            tabs.forEach { tab ->
                SoftNavTabButton(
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

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .softPressable(onClick = onOpenSettings)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Settings for $alias"
                    },
                contentAlignment = Alignment.Center,
            ) {
                SoftAvatar(
                    backgroundColor = s.accentSoft,
                    iconTint = s.onAccentSoft,
                    monogram = softMonogram(alias),
                    size = 44.dp,
                )
            }
        }
    }
}

/**
 * A feature tile (Send, Receive, Hotspot, Room): a tinted surface with a title, a line of
 * status and an optional drawing. The tint follows the theme.
 */
@Composable
fun SoftPastelTile(
    title: String,
    subtitle: String,
    backgroundColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 168.dp,
    illustration: (@Composable BoxScope.() -> Unit)? = null,
) {
    val s = soft
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = height)
            .clip(shape)
            .background(backgroundColor, shape)
            .softPressable(onClick = onClick),
    ) {
        if (illustration != null) {
            illustration()
        }
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 18.dp, top = 18.dp, end = 18.dp, bottom = 64.dp),
        ) {
            Text(
                text = title,
                style = SoftType.tileTitle.copy(fontWeight = FontWeight.ExtraBold),
                color = s.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 17.sp),
                color = s.ink2,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }

        if (illustration == null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(14.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(s.card.copy(alpha = if (s.isDark) 0.55f else 0.78f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = LucideIcons.ArrowUpRight,
                    contentDescription = null,
                    tint = s.ink,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Drawing for the Send tile: two stacked sheets and a paper plane in the primary color.
 */
@Composable
fun SoftSendIllustration(modifier: Modifier = Modifier) {
    val s = soft
    val sheet = s.card
    val sheetBack = s.card.copy(alpha = if (s.isDark) 0.40f else 0.55f)
    val rule = s.lavenderInk.copy(alpha = 0.28f)
    val plane = s.accent
    val fold = s.onAccent.copy(alpha = 0.55f)
    Canvas(modifier = modifier.size(width = 150.dp, height = 96.dp)) {
        val sx = size.width / 165f
        val sy = size.height / 104f

        rotate(degrees = -12f, pivot = Offset(26f * sx, 30f * sy)) {
            drawRoundRect(
                color = sheetBack,
                topLeft = Offset(26f * sx, 30f * sy),
                size = Size(56f * sx, 68f * sy),
                cornerRadius = CornerRadius(12f * sx, 12f * sy),
            )
        }
        rotate(degrees = 5f, pivot = Offset(52f * sx, 22f * sy)) {
            drawRoundRect(
                color = sheet,
                topLeft = Offset(52f * sx, 22f * sy),
                size = Size(56f * sx, 68f * sy),
                cornerRadius = CornerRadius(12f * sx, 12f * sy),
            )
            drawRoundRect(
                color = rule,
                topLeft = Offset(63f * sx, 36f * sy),
                size = Size(34f * sx, 6f * sy),
                cornerRadius = CornerRadius(3f * sx, 3f * sy),
            )
            drawRoundRect(
                color = rule,
                topLeft = Offset(63f * sx, 48f * sy),
                size = Size(22f * sx, 6f * sy),
                cornerRadius = CornerRadius(3f * sx, 3f * sy),
            )
        }
        val planePath = Path().apply {
            moveTo(92f * sx, 56f * sy)
            lineTo(140f * sx, 26f * sy)
            lineTo(122f * sx, 84f * sy)
            lineTo(110f * sx, 64f * sy)
            close()
        }
        drawPath(planePath, color = plane)
        drawLine(
            color = fold,
            start = Offset(110f * sx, 64f * sy),
            end = Offset(140f * sx, 26f * sy),
            strokeWidth = 2.5f * sx,
            cap = StrokeCap.Round,
        )
    }
}

/**
 * Drawing for the Receive tile: rings that breathe around a download mark.
 */
@Composable
fun SoftReceiveIllustration(modifier: Modifier = Modifier) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    val transition = rememberInfiniteTransition(label = "recv_breathe")
    val pulse by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "recv_scale",
    )
    val ring = s.mintInk
    val disc = s.mintInk
    val mark = if (s.isDark) s.canvas else Color.White

    Canvas(modifier = modifier.size(width = 150.dp, height = 100.dp)) {
        val factor = if (reduced) 1f else pulse
        val sx = size.width / 165f
        val sy = size.height / 110f
        val center = Offset(64f * sx, 82f * sy)

        listOf(22f, 42f, 62f).forEachIndexed { i, r ->
            drawCircle(
                color = ring.copy(alpha = 0.26f - i * 0.07f),
                radius = r * sx * factor,
                center = center,
                style = Stroke(width = 2f * sx),
            )
        }
        drawCircle(color = disc, radius = 20f * sx, center = center)
        drawLine(
            color = mark,
            start = Offset(64f * sx, 74f * sy),
            end = Offset(64f * sx, 88f * sy),
            strokeWidth = 3f * sx,
            cap = StrokeCap.Round,
        )
        val arrow = Path().apply {
            moveTo(58f * sx, 82f * sy)
            lineTo(64f * sx, 88f * sy)
            lineTo(70f * sx, 82f * sy)
        }
        drawPath(
            path = arrow,
            color = mark,
            style = Stroke(width = 3f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * A small action tile: an icon on a tinted disc with its label beneath.
 */
@Composable
fun SoftQuickTile(
    label: String,
    icon: ImageVector,
    iconBg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(s.card, RoundedCornerShape(20.dp))
            .softPressable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(iconBg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = s.ink,
                modifier = Modifier.size(21.dp),
            )
        }
        SoftFitText(
            text = label,
            style = SoftType.pill.copy(fontSize = 12.5.sp, lineHeight = 16.sp),
            color = s.ink,
            minScale = 0.86f,
            fallbackLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Text with a control at its end. The control sits beside the text while it leaves the text
 * most of the width; on a narrow row or with large type it drops beneath instead, so the text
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
        val beside = end.width + gap <= constraints.maxWidth * 0.4f
        if (beside) {
            val body = measurables[0].measure(loose.copy(maxWidth = constraints.maxWidth - end.width - gap))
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
) {
    val s = soft
    val shape = RoundedCornerShape(20.dp)
    val bg by animateColorAsState(
        targetValue = if (selected) s.accentSoft else s.card,
        animationSpec = tween(200),
        label = "row_bg",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .clip(shape)
            .background(bg, shape)
            .let { if (onClick != null) it.softPressable(pressedScale = 0.99f, onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = if (actions != null) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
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
                        color = if (selected) s.onAccentSoft else s.ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            style = SoftType.meta.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                            color = s.ink2,
                            maxLines = 3,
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
    }
}

/**
 * The icon for a file, on the tone of its kind. Takes a category or a file name.
 */
@Composable
fun SoftFileIconBox(
    categoryOrName: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
) {
    val s = soft
    val lower = categoryOrName.lowercase()
    val isImage = lower.contains("photo") || lower.contains("image") ||
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")
    val isVideo = lower.contains("video") || lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".mov")
    val isAudio = lower.contains("audio") || lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".flac")
    val isApp = lower.contains("app") || lower.endsWith(".apk") || lower.endsWith(".apks")
    val isArchive = lower.contains("archive") || lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z")
    val isText = lower.endsWith(".txt") || lower.contains("note")

    val shape = RoundedCornerShape(14.dp)
    val icon = when {
        isImage -> LucideIcons.Image
        isVideo -> LucideIcons.Film
        isAudio -> LucideIcons.Headphones
        isApp -> LucideIcons.LayoutGrid
        isArchive -> LucideIcons.FileArchive
        else -> LucideIcons.FileText
    }
    val (bg, fg) = when {
        isImage -> s.pink to s.pinkInk
        isVideo -> s.sky to s.skyInk
        isAudio -> s.butter to s.butterInk
        isApp -> s.mint to s.mintInk
        isArchive -> s.peach to s.peachInk
        isText -> s.blush to s.blushInk
        else -> s.lavender to s.lavenderInk
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(bg, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(size * 0.48f))
    }
}

data class SoftStorageBarItem(
    val label: String,
    val percent: Int,
    val fillColor: Color,
    val textColor: Color,
)

/**
 * Storage use as one bar split by kind, with a legend beneath. Each legend entry is a button
 * that filters the list to that kind.
 */
@Composable
fun SoftStorageBars(
    items: List<SoftStorageBarItem>,
    onBarClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(CircleShape)
                .background(s.muted, CircleShape),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items.forEach { item ->
                val target = item.percent.coerceIn(0, 100) / 100f
                val grown by animateFloatAsState(
                    targetValue = target,
                    animationSpec = if (reduced) snap() else tween(durationMillis = 700, easing = FastOutSlowInEasing),
                    label = "storage_segment",
                )
                if (grown > 0.004f) {
                    Box(
                        modifier = Modifier
                            .weight(grown)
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
        items.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pair.forEach { item ->
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(s.canvas, RoundedCornerShape(12.dp))
                            .softPressable(pressedScale = 0.98f, onClick = { onBarClick(item.label) })
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(item.fillColor, CircleShape),
                        )
                        SoftFitText(
                            text = item.label,
                            style = SoftType.body.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold),
                            color = s.ink,
                            minScale = 0.8f,
                            textAlign = TextAlign.Start,
                            fallbackLines = 2,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${item.percent.coerceIn(0, 100)}%",
                            style = SoftType.pill,
                            color = s.ink2,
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

/**
 * The transfer in focus: who it is with, how far it is, how fast, and the two actions that
 * apply to it. Drawn on the primary container so it leads the screen.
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
    onCancelOrRetry: () -> Unit,
    cancelLabel: String = "Cancel",
    modifier: Modifier = Modifier,
) {
    val s = soft
    val reduced = LocalSoftMotion.current.reduced
    val clamped = percent.coerceIn(0, 100)
    val progress by animateFloatAsState(
        targetValue = clamped / 100f,
        animationSpec = if (reduced) snap() else tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "hero_progress",
    )
    val shape = RoundedCornerShape(28.dp)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(s.accentSoft, shape)
            .padding(20.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(s.card.copy(alpha = if (s.isDark) 0.40f else 0.72f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = LucideIcons.Send,
                    contentDescription = null,
                    tint = s.onAccentSoft,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = SoftType.itemTitle.copy(fontSize = 16.sp, lineHeight = 21.sp),
                    color = s.onAccentSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = s.onAccentSoft.copy(alpha = 0.74f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = clamped.toString(),
                    style = SoftType.heroNumber,
                    color = s.onAccentSoft,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = "%",
                    style = SoftType.heroNumberUnit,
                    color = s.onAccentSoft.copy(alpha = 0.74f),
                    modifier = Modifier.padding(start = 3.dp, bottom = 7.dp),
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 8.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    text = speedText,
                    style = SoftType.sectionTitle.copy(fontSize = 18.sp, fontFeatureSettings = "tnum"),
                    color = s.onAccentSoft,
                    textAlign = TextAlign.End,
                    maxLines = 2,
                )
                Text(
                    text = etaText,
                    style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    color = s.onAccentSoft.copy(alpha = 0.74f),
                    textAlign = TextAlign.End,
                    maxLines = 2,
                )
            }
        }

        // The bar grows by scaling, so progress never forces a new layout pass.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .height(10.dp)
                .clip(CircleShape)
                .background(s.onAccentSoft.copy(alpha = 0.14f), CircleShape),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = progress
                        transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                    }
                    .background(s.accent, CircleShape),
            )
        }

        Spacer(Modifier.height(18.dp))

        SoftButtonRow(
            modifier = Modifier.fillMaxWidth(),
            spacing = 10.dp,
        ) {
            if (!isTerminal) {
                SoftButton(
                    label = if (isPaused) "Resume" else "Pause",
                    leadingIcon = if (isPaused) LucideIcons.Play else LucideIcons.Pause,
                    variant = SoftButtonVariant.OnPastelInk,
                    onClick = onPauseOrResume,
                )
            }
            SoftButton(
                label = cancelLabel,
                variant = SoftButtonVariant.OnPastelWhite,
                onClick = onCancelOrRetry,
            )
        }
    }
}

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

/**
 * Nearby devices as a radar: this device in the middle, the others around it. With nobody in
 * range it shows a quiet scanning state instead.
 */
@Composable
fun SoftNearbyArea(
    peers: List<PeerUiModel>,
    selectedPeerId: String?,
    isScanning: Boolean,
    onPeerTap: (PeerUiModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    val shape = RoundedCornerShape(28.dp)
    val reduced = LocalSoftMotion.current.reduced
    val ringColor = s.accent
    val transition = rememberInfiniteTransition(label = "soft_radar_ping")
    val ping by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2800, easing = LinearEasing)),
        label = "ring",
    )
    val visiblePeers = peers.take(6)
    val selectedPeer = visiblePeers.firstOrNull { it.deviceId == selectedPeerId }
    val areaHeight = if (peers.isEmpty()) 220.dp else 304.dp
    // Labels hang below their discs, so the radar sits a little above the middle of its area.
    val lift = if (peers.isEmpty()) 0.dp else 14.dp

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(s.card, shape),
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

            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f - lift.toPx())
                val outer = minOf(size.width, size.height - 2 * lift.toPx()) * 0.48f
                listOf(0.38f, 0.69f, 1f).forEach { f ->
                    drawCircle(color = ringColor.copy(alpha = 0.05f), radius = outer * f, center = center)
                    drawCircle(
                        color = ringColor.copy(alpha = 0.10f),
                        radius = outer * f,
                        center = center,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
                // One ring travels outwards while the app is looking for devices.
                if (isScanning || peers.isEmpty()) {
                    val f = if (reduced) 0.69f else ping
                    drawCircle(
                        color = ringColor.copy(alpha = (1f - f) * 0.42f),
                        radius = outer * f,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .offset(y = -lift)
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(s.accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (peers.isEmpty()) {
                    Icon(LucideIcons.Wifi, contentDescription = null, tint = s.onAccent, modifier = Modifier.size(24.dp))
                } else {
                    Text(
                        text = "You",
                        style = SoftType.pill.copy(fontSize = 13.sp),
                        color = s.onAccent,
                        maxLines = 1,
                    )
                }
            }

            visiblePeers.forEachIndexed { idx, peer ->
                val (fx, fy) = softRadarSlot(idx, visiblePeers.size)
                val isSelected = peer.deviceId == selectedPeerId
                val (toneBg, toneInk) = softSeedTone(peer.displayName)
                val discBg by animateColorAsState(
                    targetValue = if (isSelected) s.accent else toneBg,
                    animationSpec = tween(220),
                    label = "radar_disc",
                )
                val grow by animateFloatAsState(
                    targetValue = if (isSelected) 1.1f else 1f,
                    animationSpec = if (reduced) snap() else spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.7f),
                    label = "radar_lift",
                )
                Column(
                    modifier = Modifier
                        // The label hangs below the disc, so the disc itself sits on the ring.
                        .offset(x = radiusX * fx, y = radiusY * fy + 15.dp - lift)
                        .width(nodeWidth)
                        .clip(RoundedCornerShape(16.dp))
                        .softPressable(onClick = { onPeerTap(peer) })
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            selected = isSelected
                            contentDescription = "Send to ${peer.displayName}, ${peer.platform}"
                        }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = grow
                                scaleY = grow
                            }
                            .size(46.dp)
                            .border(2.dp, s.card, CircleShape)
                            .clip(CircleShape)
                            .background(discBg, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = softPlatformIcon(peer.platform),
                            contentDescription = null,
                            tint = if (isSelected) s.onAccent else toneInk,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Text(
                        text = peer.displayName,
                        style = SoftType.micro.copy(
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                        ),
                        color = if (isSelected) s.accentText else s.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        Text(
            text = when {
                peers.isEmpty() && isScanning -> "Looking for devices on your Wi-Fi..."
                peers.isEmpty() -> "Listening for nearby devices..."
                selectedPeer != null -> "Ready to send to ${selectedPeer.displayName}"
                peers.size > visiblePeers.size -> "Tap a device to send · +${peers.size - visiblePeers.size} more below"
                else -> "Tap a device to send"
            },
            style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
            color = s.ink2,
            textAlign = TextAlign.Center,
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
                        color = s.ink3,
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
                    .then(if (!done) Modifier.border(2.dp, s.ink3, CircleShape) else Modifier),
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
