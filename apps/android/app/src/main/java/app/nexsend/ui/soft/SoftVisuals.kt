package app.nexsend.ui.soft

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.theme.LocalSoftMotion
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

enum class FaceMood { Smile, Wink, Grin, Calm }

/**
 * Friendly circular geometric face avatar directly inspired by the NexSend Soft reference.
 */
@Composable
fun SoftFaceAvatar(
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    mood: FaceMood = FaceMood.Smile,
    size: Dp = 40.dp,
) {
    Canvas(
        modifier = modifier
            .size(size)
            .clip(CircleShape),
    ) {
        val w = this.size.width
        val h = this.size.height
        val s = w / 40f
        drawCircle(color = backgroundColor, radius = w / 2f)

        val ink = SoftPalette.OnPastelInk
        when (mood) {
            FaceMood.Wink -> {
                drawLine(
                    color = ink,
                    start = Offset(11f * s, 17f * s),
                    end = Offset(17f * s, 17f * s),
                    strokeWidth = 2.2f * s,
                    cap = StrokeCap.Round,
                )
                drawCircle(color = ink, radius = 2.3f * s, center = Offset(27f * s, 17f * s))
            }
            else -> {
                drawCircle(color = ink, radius = 2.3f * s, center = Offset(13.5f * s, 17f * s))
                drawCircle(color = ink, radius = 2.3f * s, center = Offset(26.5f * s, 17f * s))
            }
        }

        when (mood) {
            FaceMood.Calm -> {
                drawLine(
                    color = ink,
                    start = Offset(14f * s, 26f * s),
                    end = Offset(26f * s, 26f * s),
                    strokeWidth = 2.2f * s,
                    cap = StrokeCap.Round,
                )
            }
            FaceMood.Grin -> {
                val p = Path().apply {
                    moveTo(12f * s, 24f * s)
                    quadraticTo(20f * s, 33f * s, 28f * s, 24f * s)
                    close()
                }
                drawPath(path = p, color = ink)
            }
            else -> {
                val p = Path().apply {
                    moveTo(13f * s, 25f * s)
                    quadraticTo(20f * s, 31f * s, 27f * s, 25f * s)
                }
                drawPath(
                    path = p,
                    color = ink,
                    style = Stroke(width = 2.2f * s, cap = StrokeCap.Round),
                )
            }
        }
    }
}

/**
 * Top app header: dark rounded logo mark on left, search circle + friendly avatar (Settings) on right.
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
            .height(48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(s.fill, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LucideIcons.Send,
                contentDescription = "NexSend",
                tint = s.onFill,
                modifier = Modifier.size(20.dp),
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SoftCircleButton(
                icon = LucideIcons.Search,
                contentDescription = "Search files and nearby devices",
                onClick = onOpenSearch,
                modifier = Modifier.testTag("header_search_button"),
            )
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .softPressable(onClick = onOpenSettings)
                    .testTag("header_settings_avatar")
                    .semantics {
                        role = Role.Button
                        contentDescription = "Settings and device profile for $alias"
                    },
                contentAlignment = Alignment.Center,
            ) {
                SoftFaceAvatar(
                    backgroundColor = SoftPalette.Butter,
                    mood = FaceMood.Smile,
                    size = 40.dp,
                )
            }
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
            .height(48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SoftCircleButton(
            icon = LucideIcons.ChevronLeft,
            contentDescription = "Back",
            onClick = onBack,
            modifier = Modifier.testTag("subscreen_back_button"),
        )
        Text(
            text = title,
            style = SoftType.sectionTitle,
            color = s.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailingIcon != null && onTrailingClick != null) {
            SoftCircleButton(
                icon = trailingIcon,
                contentDescription = trailingContentDescription ?: "More options",
                onClick = onTrailingClick,
            )
        } else {
            Spacer(Modifier.size(40.dp))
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
 * Docked warm-card bottom bar with 32dp rounded top corners and a protruding 60dp orange Send FAB.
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
    val barShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // Docked card surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = 16.dp,
                    shape = barShape,
                    ambientColor = Color.Black.copy(alpha = 0.08f),
                    spotColor = Color.Black.copy(alpha = 0.08f),
                )
                .clip(barShape)
                .background(s.card, barShape)
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                leftTabs.forEach { tab ->
                    SoftNavTabButton(
                        tab = tab,
                        selected = tab.id == selectedTabId,
                        onClick = { onSelectTab(tab.id) },
                        modifier = Modifier.weight(1f),
                    )
                }

                // Center gap holding the "Send" label beneath the protruding orange FAB
                Column(
                    modifier = Modifier
                        .width(72.dp)
                        .padding(top = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = sendLabel,
                        style = SoftType.tab,
                        color = s.ink2,
                        maxLines = 1,
                    )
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

        // Protruding center orange + FAB with 5dp canvas halo
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = (-26).dp)
                .size(70.dp)
                .clip(CircleShape)
                .background(s.canvas, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(60.dp)
                    .shadow(
                        elevation = 12.dp,
                        shape = CircleShape,
                        ambientColor = s.orange.copy(alpha = 0.50f),
                        spotColor = s.orange.copy(alpha = 0.50f),
                    )
                    .clip(CircleShape)
                    .background(s.orange, CircleShape)
                    .softPressable(pressedScale = 0.93f, onClick = onSendFabClick)
                    .testTag("bottom_send_fab")
                    .semantics {
                        role = Role.Button
                        contentDescription = "Send files"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = LucideIcons.Plus,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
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
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 52.dp)
            .softPressable(onClick = onClick, role = Role.Tab)
            .testTag("nav_tab_${tab.id.lowercase()}")
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = selected
                contentDescription = if (tab.badge != null) "${tab.label}, ${tab.badge}" else tab.label
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Box(
                modifier = Modifier
                    .size(width = 56.dp, height = 32.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) s.fill else Color.Transparent, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = tab.icon,
                    contentDescription = null,
                    tint = if (selected) s.onFill else s.ink2,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (tab.badge != null) {
                Box(
                    modifier = Modifier
                        .offset(x = 4.dp, y = (-3).dp)
                        .clip(CircleShape)
                        .background(s.orange, CircleShape)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = tab.badge,
                        style = SoftType.micro.copy(fontSize = 9.5.sp),
                        color = Color.White,
                    )
                }
            }
        }
        Text(
            text = tab.label,
            style = SoftType.tab.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
            color = if (selected) s.ink else s.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
            .clip(RoundedCornerShape(30.dp))
            .background(s.card, RoundedCornerShape(30.dp))
            .then(if (compactHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(vertical = if (compactHeight) 10.dp else 16.dp, horizontal = 8.dp)

        Column(
            modifier = railColumnModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compactHeight) 8.dp else 12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(if (compactHeight) 36.dp else 42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(s.fill, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(LucideIcons.Send, contentDescription = "NexSend", tint = s.onFill, modifier = Modifier.size(18.dp))
            }

            Box(
                modifier = Modifier
                    .size(if (compactHeight) 46.dp else 54.dp)
                    .shadow(10.dp, CircleShape, ambientColor = s.orange.copy(alpha = 0.45f))
                    .clip(CircleShape)
                    .background(s.orange, CircleShape)
                    .softPressable(onClick = onSendFabClick)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Send files"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(LucideIcons.Plus, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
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
                SoftFaceAvatar(backgroundColor = SoftPalette.Butter, mood = FaceMood.Smile, size = 44.dp)
            }
        }
    }
}

/**
 * Solid pastel feature tile (e.g. Send Lavender, Receive Butter, Hotspot Butter, Room Mint).
 * Always uses crisp #1E1B1A ink even in dark mode, matching NexSend Soft.
 */
@Composable
fun SoftPastelTile(
    title: String,
    subtitle: String,
    backgroundColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 178.dp,
    illustration: (@Composable BoxScope.() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier = modifier
            .height(height)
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
                .padding(16.dp),
        ) {
            Text(
                text = title,
                style = SoftType.tileTitle,
                color = SoftPalette.OnPastelInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = SoftType.meta,
                color = SoftPalette.OnPastelSub,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp)
                .size(if (height < 150.dp) 36.dp else 40.dp)
                .clip(CircleShape)
                .background(SoftPalette.OnPastelInk.copy(alpha = 0.12f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = LucideIcons.ArrowUpRight,
                contentDescription = null,
                tint = SoftPalette.OnPastelInk,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Custom Canvas illustration for the Send lavender tile (stacked docs + dark paper plane).
 */
@Composable
fun SoftSendIllustration(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(width = 165.dp, height = 104.dp)) {
        val sx = size.width / 165f
        val sy = size.height / 104f
        val ink = SoftPalette.OnPastelInk
        val lav = SoftPalette.Lavender

        rotate(degrees = -12f, pivot = Offset(26f * sx, 30f * sy)) {
            drawRoundRect(
                color = Color.White.copy(alpha = 0.50f),
                topLeft = Offset(26f * sx, 30f * sy),
                size = Size(56f * sx, 68f * sy),
                cornerRadius = CornerRadius(12f * sx, 12f * sy),
            )
        }
        rotate(degrees = 5f, pivot = Offset(52f * sx, 22f * sy)) {
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(52f * sx, 22f * sy),
                size = Size(56f * sx, 68f * sy),
                cornerRadius = CornerRadius(12f * sx, 12f * sy),
            )
            drawRoundRect(
                color = lav,
                topLeft = Offset(63f * sx, 36f * sy),
                size = Size(34f * sx, 6f * sy),
                cornerRadius = CornerRadius(3f * sx, 3f * sy),
            )
            drawRoundRect(
                color = lav,
                topLeft = Offset(63f * sx, 48f * sy),
                size = Size(22f * sx, 6f * sy),
                cornerRadius = CornerRadius(3f * sx, 3f * sy),
            )
            drawCircle(
                color = ink,
                radius = 8f * sx,
                center = Offset(80f * sx, 72f * sy),
            )
        }
        val plane = Path().apply {
            moveTo(96f * sx, 54f * sy)
            lineTo(138f * sx, 28f * sy)
            lineTo(122f * sx, 80f * sy)
            lineTo(110f * sx, 62f * sy)
            close()
        }
        drawPath(plane, color = ink)
        drawLine(
            color = lav,
            start = Offset(110f * sx, 62f * sy),
            end = Offset(138f * sx, 28f * sy),
            strokeWidth = 2.5f * sx,
            cap = StrokeCap.Round,
        )
    }
}

/**
 * Custom Canvas illustration for the Receive butter tile (breathing concentric rings + download circle).
 */
@Composable
fun SoftReceiveIllustration(modifier: Modifier = Modifier) {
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
    val factor = if (reduced) 1f else pulse

    Canvas(modifier = modifier.size(width = 165.dp, height = 110.dp)) {
        val sx = size.width / 165f
        val sy = size.height / 110f
        val center = Offset(64f * sx, 82f * sy)
        val ink = SoftPalette.OnPastelInk

        listOf(22f, 42f, 62f).forEach { r ->
            drawCircle(
                color = ink.copy(alpha = 0.13f),
                radius = r * sx * factor,
                center = center,
                style = Stroke(width = 2f * sx),
            )
        }
        drawCircle(color = ink, radius = 20f * sx, center = center)
        drawLine(
            color = SoftPalette.Butter,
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
            color = SoftPalette.Butter,
            style = Stroke(width = 3f * sx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Quick connect 4-column tile on Home screen.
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
            .clip(RoundedCornerShape(22.dp))
            .background(s.card, RoundedCornerShape(22.dp))
            .softPressable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(iconBg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = SoftPalette.OnPastelInk,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = label,
            style = SoftType.pill,
            color = s.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Standard Soft list row card (22dp radius, 44dp icon/thumbnail box, title + metadata, trailing slot).
 */
@Composable
fun SoftFileRow(
    title: String,
    meta: String,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val s = soft
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) s.orangeSoft else s.card, shape)
            .then(if (selected) Modifier.border(1.5.dp, s.orange, shape) else Modifier)
            .let { if (onClick != null) it.softPressable(pressedScale = 0.985f, onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        leading()
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = SoftType.itemTitle,
                color = s.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = meta,
                style = SoftType.meta,
                color = s.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * Helper icon box for file rows based on category / extension.
 */
@Composable
fun SoftFileIconBox(
    categoryOrName: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
) {
    val lower = categoryOrName.lowercase()
    val isImage = lower.contains("photo") || lower.contains("image") ||
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")
    val isVideo = lower.contains("video") || lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".mov")
    val isAudio = lower.contains("audio") || lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".flac")
    val isApp = lower.contains("app") || lower.endsWith(".apk") || lower.endsWith(".apks")
    val isArchive = lower.contains("archive") || lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z")
    val isText = lower.endsWith(".txt") || lower.contains("note")

    val shape = RoundedCornerShape(16.dp)
    val icon = when {
        isImage -> LucideIcons.Image
        isVideo -> LucideIcons.Film
        isAudio -> LucideIcons.Headphones
        isApp -> LucideIcons.LayoutGrid
        isArchive -> LucideIcons.FileArchive
        else -> LucideIcons.FileText
    }
    val fg = when {
        isImage -> Color.White
        isVideo -> SoftPalette.Cobalt
        isAudio -> SoftPalette.Ochre
        isApp -> SoftPalette.Ok
        isArchive -> SoftPalette.Cocoa
        isText -> SoftPalette.Ochre
        else -> SoftPalette.Indigo
    }
    val bgMod = if (isImage) {
        Modifier.background(
            Brush.linearGradient(
                listOf(Color(0xFFFFB38A), Color(0xFFE58AC8), Color(0xFF7C8FE8)),
            ),
            shape,
        )
    } else {
        val bg = when {
            isVideo -> SoftPalette.Sky
            isAudio -> SoftPalette.Butter
            isApp -> SoftPalette.Mint
            isArchive -> SoftPalette.Blush
            isText -> SoftPalette.Butter
            else -> SoftPalette.Lavender
        }
        Modifier.background(bg, shape)
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .then(bgMod),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(21.dp))
    }
}

data class SoftStorageBarItem(
    val label: String,
    val percent: Int,
    val fillColor: Color,
    val textColor: Color,
)

/**
 * Vertical storage bars with 135-degree hatched background tracks matching NexSend Soft Files screen.
 */
@Composable
fun SoftStorageBars(
    items: List<SoftStorageBarItem>,
    onBarClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items.forEach { item ->
            val clampedPct = item.percent.coerceIn(0, 100)
            val fillFraction = if (clampedPct == 0) 0.16f else (clampedPct / 100f * 1.4f).coerceIn(0.20f, 1f)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .softPressable(onClick = { onBarClick(item.label) }),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(176.dp)
                        .clip(RoundedCornerShape(30.dp))
                        .background(s.muted, RoundedCornerShape(30.dp)),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    // 135-degree diagonal hatch pattern
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val step = 9.dp.toPx()
                        val strokeColor = s.ink.copy(alpha = 0.08f)
                        var x = -size.height
                        while (x < size.width + size.height) {
                            drawLine(
                                color = strokeColor,
                                start = Offset(x, 0f),
                                end = Offset(x + size.height, size.height),
                                strokeWidth = 2.dp.toPx(),
                            )
                            x += step
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(fillFraction)
                            .clip(RoundedCornerShape(30.dp))
                            .background(item.fillColor, RoundedCornerShape(30.dp))
                            .padding(bottom = 12.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Text(
                            text = "${clampedPct}%",
                            style = SoftType.pill,
                            color = item.textColor,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    text = item.label,
                    style = SoftType.body.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                    color = s.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Peach Hero Transfer Card with 72sp percent readout, animated sparkline, 30-tick segmented bar,
 * and Ink/White Pause & Cancel buttons.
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
    val clamped = percent.coerceIn(0, 100)
    val filledTicks = ((clamped * 30) / 100).coerceIn(0, 30)
    val shape = RoundedCornerShape(32.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(SoftPalette.Peach, shape)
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
                    .background(Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = LucideIcons.Send,
                    contentDescription = null,
                    tint = SoftPalette.OnPastelInk,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = SoftType.itemTitle.copy(fontSize = 16.sp),
                    color = SoftPalette.OnPastelInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = SoftType.meta,
                    color = SoftPalette.OnPastelSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = clamped.toString(),
                    style = SoftType.heroNumber,
                    color = SoftPalette.OnPastelInk,
                )
                Text(
                    text = "%",
                    style = SoftType.heroNumberUnit,
                    color = SoftPalette.OnPastelInk,
                    modifier = Modifier.padding(start = 2.dp, bottom = 8.dp),
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                SoftSparkline(modifier = Modifier.size(width = 112.dp, height = 36.dp))
                Text(
                    text = speedText,
                    style = SoftType.sectionTitle.copy(fontSize = 18.sp),
                    color = SoftPalette.OnPastelInk,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    text = etaText,
                    style = SoftType.meta,
                    color = SoftPalette.OnPastelSub,
                )
            }
        }

        // 30-tick segmented transfer progress bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .padding(vertical = 0.dp)
                .padding(top = 14.dp, bottom = 0.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (i in 0 until 30) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(
                            if (i < filledTicks) SoftPalette.OnPastelInk
                            else SoftPalette.OnPastelInk.copy(alpha = 0.14f),
                        ),
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!isTerminal) {
                SoftButton(
                    label = if (isPaused) "Resume" else "Pause",
                    leadingIcon = if (isPaused) LucideIcons.Play else LucideIcons.Pause,
                    variant = SoftButtonVariant.OnPastelInk,
                    onClick = onPauseOrResume,
                    modifier = Modifier.weight(1f),
                )
            }
            SoftButton(
                label = cancelLabel,
                variant = SoftButtonVariant.OnPastelWhite,
                onClick = onCancelOrRetry,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SoftSparkline(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val line = Path().apply {
            moveTo(0f, h * 0.90f)
            cubicTo(w * 0.08f, h * 0.90f, w * 0.10f, h * 0.48f, w * 0.18f, h * 0.52f)
            cubicTo(w * 0.28f, h * 0.78f, w * 0.34f, h * 0.62f, w * 0.42f, h * 0.48f)
            cubicTo(w * 0.50f, h * 0.16f, w * 0.58f, h * 0.30f, w * 0.68f, h * 0.56f)
            cubicTo(w * 0.78f, h * 0.42f, w * 0.88f, h * 0.12f, w, h * 0.22f)
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(fill, color = SoftPalette.OnPastelInk.copy(alpha = 0.08f))
        drawPath(
            line,
            color = SoftPalette.OnPastelInk,
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Interactive nearby device showcase:
 * - When peers exist: radial lavender-glow white card with gently bobbing pastel circular bubbles.
 * - When empty/scanning: concentric animated lavender ping rings around dark Wi-Fi core.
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
    val shape = RoundedCornerShape(30.dp)
    val reduced = LocalSoftMotion.current.reduced

    if (peers.isEmpty()) {
        val transition = rememberInfiniteTransition(label = "soft_radar_ping")
        val p1 by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
            label = "ring1",
        )
        val p2 = (p1 + 0.33f) % 1f
        val p3 = (p1 + 0.66f) % 1f

        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(238.dp)
                .clip(shape)
                .background(s.card, shape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width * 0.5f, size.height * 0.44f)
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(SoftPalette.Lavender.copy(alpha = s.glowAlpha), Color.Transparent),
                        center = center,
                        radius = size.maxDimension * 0.62f,
                    ),
                )
                val minR = 30.dp.toPx()
                val maxR = 135.dp.toPx()
                val rings = if (reduced) listOf(0.28f, 0.58f, 0.85f) else listOf(p1, p2, p3)
                rings.forEach { frac ->
                    val r = minR + (maxR - minR) * frac
                    val alpha = (1f - frac).coerceIn(0f, 1f) * 0.85f
                    drawCircle(
                        color = SoftPalette.Lavender.copy(alpha = alpha * 0.22f),
                        radius = r,
                        center = center,
                    )
                    drawCircle(
                        color = SoftPalette.Lavender.copy(alpha = alpha),
                        radius = r,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .offset(y = (-14).dp)
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(s.fill, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = LucideIcons.Wifi,
                    contentDescription = null,
                    tint = s.onFill,
                    modifier = Modifier.size(28.dp),
                )
            }

            Text(
                text = if (isScanning) "Looking for devices on your Wi-Fi..." else "Listening for nearby devices...",
                style = SoftType.body.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = s.ink2,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp, start = 16.dp, end = 16.dp),
                textAlign = TextAlign.Center,
            )
        }
    } else {
        val bubbleColors = listOf(SoftPalette.Lavender, SoftPalette.Mint, SoftPalette.Peach, SoftPalette.Butter)
        val moods = listOf(FaceMood.Smile, FaceMood.Wink, FaceMood.Grin, FaceMood.Calm)
        val transition = rememberInfiniteTransition(label = "bubble_bob")
        val bob by transition.animateFloat(
            initialValue = 0f,
            targetValue = -5f,
            animationSpec = infiniteRepeatable(
                animation = tween(2500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "bob_y",
        )
        val visiblePeers = peers.take(4)
        val selectedPeer = visiblePeers.firstOrNull { it.deviceId == selectedPeerId }

        BoxWithConstraints(
            modifier = modifier
                .fillMaxWidth()
                .height(250.dp)
                .clip(shape)
                .background(s.card, shape),
        ) {
            val areaW = maxWidth
            val areaH = maxHeight

            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(SoftPalette.Lavender.copy(alpha = s.glowAlpha), Color.Transparent),
                        center = Offset(size.width * 0.42f, size.height * 0.48f),
                        radius = size.maxDimension * 0.65f,
                    ),
                )
            }

            // Carefully balanced non-overlapping bubble geometry responsive to container width
            val slots = listOf(
                Triple(areaW * 0.05f, areaH * 0.26f, 132.dp),
                Triple(areaW * 0.47f, areaH * 0.06f, 100.dp),
                Triple(areaW * 0.72f, areaH * 0.40f, 86.dp),
                Triple(areaW * 0.48f, areaH * 0.52f, 78.dp),
            )

            visiblePeers.forEachIndexed { idx, peer ->
                val (slotX, slotY, diameter) = slots[idx]
                val clampedX = slotX.coerceAtMost((areaW - diameter - 8.dp).coerceAtLeast(4.dp))
                val isSelected = peer.deviceId == selectedPeerId
                val yAnim = if (reduced) 0.dp else (bob * (if (idx % 2 == 0) 1f else -0.8f)).dp
                val bg = bubbleColors[idx % bubbleColors.size]
                val isDesktop = peer.platform.equals("Windows", true) ||
                    peer.platform.equals("MacOs", true) ||
                    peer.platform.equals("Linux", true)

                Column(
                    modifier = Modifier
                        .offset(x = clampedX, y = slotY + yAnim)
                        .size(diameter)
                        .then(
                            if (isSelected) {
                                Modifier
                                    .border(3.dp, s.ink, CircleShape)
                                    .padding(4.dp)
                            } else {
                                Modifier
                            },
                        )
                        .clip(CircleShape)
                        .background(bg, CircleShape)
                        .softPressable(onClick = { onPeerTap(peer) })
                        .semantics {
                            role = Role.Button
                            contentDescription = "Send to ${peer.displayName}, ${peer.platform}"
                        }
                        .padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                ) {
                    if (isDesktop && diameter < 90.dp) {
                        Icon(
                            imageVector = LucideIcons.Monitor,
                            contentDescription = null,
                            tint = SoftPalette.OnPastelInk,
                            modifier = Modifier.size(22.dp),
                        )
                    } else {
                        SoftFaceAvatar(
                            backgroundColor = Color.White,
                            mood = moods[idx % moods.size],
                            size = when {
                                diameter >= 120.dp -> 38.dp
                                diameter >= 96.dp -> 30.dp
                                else -> 24.dp
                            },
                        )
                    }
                    Text(
                        text = peer.displayName,
                        style = SoftType.pill.copy(fontSize = if (diameter < 88.dp) 10.5.sp else 12.sp),
                        color = SoftPalette.OnPastelInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    if (diameter >= 120.dp && peer.ipPort.isNotBlank()) {
                        Text(
                            text = peer.ipPort.substringBefore(":"),
                            style = SoftType.micro.copy(fontSize = 10.sp),
                            color = SoftPalette.OnPastelSub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Text(
                text = selectedPeer?.let { "Ready to send to ${it.displayName}" }
                    ?: if (peers.size > 4) "Tap a device to send · +${peers.size - 4} more below"
                    else "Tap a device to send",
                style = SoftType.meta.copy(fontWeight = FontWeight.SemiBold),
                color = s.ink2,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp, start = 16.dp, end = 16.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
                    .background(if (done) s.orange else s.canvas, CircleShape)
                    .then(if (!done) Modifier.border(2.dp, s.ink3, CircleShape) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (done) {
                    Icon(
                        imageVector = LucideIcons.Check,
                        contentDescription = null,
                        tint = Color.White,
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
