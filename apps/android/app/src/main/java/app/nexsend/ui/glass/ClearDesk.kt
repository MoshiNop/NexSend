package app.nexsend.ui.glass

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.R
import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.ClearColors
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.Tone
import app.nexsend.ui.theme.clear
import app.nexsend.ui.theme.glowing
import app.nexsend.ui.theme.resolve
import kotlinx.coroutines.delay

/**
 * Clear Glass shared desk & screen chrome primitives (`ScreenHeader`, `Section`, `Panel`,
 * `SettingRow`, `ToggleRow`, `EmptyHero`, `cardPaint`, `riseIn`, `ToneBentoTile`, `DeskChip`,
 * `chipRowFade`, `ThemePickerRow`, `WallpaperPickerRow`, `SheetSection`, `SheetRow`, `SheetHeader`).
 */

@Composable
fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = clear
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onBack != null) {
                GlassBackButton(onClick = onBack)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = ClearType.heading.glowing(c.isDark),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = ClearType.sub,
                        color = c.muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = trailing,
                )
            }
        }
    }
}

@Composable
fun Section(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = clear
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title.uppercase(),
                style = ClearType.label,
                color = c.muted,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            if (actionLabel != null && onAction != null) {
                Text(
                    text = actionLabel,
                    style = ClearType.label.copy(color = Candy.Sky),
                    modifier = Modifier
                        .clip(CircleShape)
                        .pressable(onClick = onAction, role = Role.Button, scale = 0.96f)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        content()
    }
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(24.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    WashPanel(shape = shape, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun SettingRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    showDivider: Boolean = true,
) {
    val c = clear
    Column(Modifier.fillMaxWidth()) {
        val baseMod = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) Modifier.pressable(onClick = onClick, role = Role.Button, scale = 0.985f)
                else Modifier,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)

        Row(
            modifier = baseMod,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            GlassIcon(tint = iconTint, size = 40.dp, shape = RoundedCornerShape(12.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = ClearType.item, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, style = ClearType.sub, color = c.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!trailingText.isNullOrBlank()) {
                Text(
                    text = trailingText,
                    style = ClearType.sub.copy(fontWeight = FontWeight.SemiBold),
                    color = Candy.Sky,
                    maxLines = 1,
                )
            }
            if (trailing != null) {
                trailing()
            } else if (onClick != null) {
                Icon(
                    imageVector = LucideIcons.ChevronRight,
                    contentDescription = null,
                    tint = c.muted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 70.dp, end = 16.dp),
                thickness = 1.dp,
                color = c.hair,
            )
        }
    }
}

@Composable
fun ToggleRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    accent: Color = Candy.Lime,
    showDivider: Boolean = true,
) {
    SettingRow(
        icon = icon,
        iconTint = iconTint,
        title = title,
        subtitle = subtitle,
        onClick = { onCheckedChange(!checked) },
        trailing = { GlassToggle(checked = checked, onCheckedChange = onCheckedChange, accent = accent) },
        showDivider = showDivider,
    )
}

@Composable
fun SheetHeader(
    title: String,
    subtitle: String? = null,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = clear
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = ClearType.heading.copy(fontSize = 21.sp, lineHeight = 25.sp),
                color = c.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(subtitle, style = ClearType.sub, color = c.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        SheetCircleButton(icon = LucideIcons.Close, contentDescription = "Close", onClick = onClose)
    }
}

@Composable
fun SheetCircleButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = clear.ink,
) {
    val c = clear
    val bg = if (c.isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.72f)
    Box(
        modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .border(1.dp, c.rim.copy(alpha = 0.6f), CircleShape)
            .pressable(onClick = onClick, scale = 0.93f, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun SheetSection(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = clear
    Column(modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title.uppercase(),
                style = ClearType.label,
                color = c.muted,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
            )
        }
        val shape = RoundedCornerShape(22.dp)
        val bg = if (c.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.64f)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg, shape)
                .border(1.dp, c.hair, shape),
            content = content,
        )
    }
}

@Composable
fun EmptyHero(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color = Candy.Sky,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = clear
    WashPanel(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GlassIcon(tint = tint, size = 56.dp, shape = RoundedCornerShape(18.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(title, style = ClearType.card, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = ClearType.body,
                color = c.muted,
                modifier = Modifier.padding(horizontal = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(18.dp))
                GlassPill(label = actionLabel, onClick = onAction, accent = tint)
            }
        }
    }
}

@Composable
fun DeskChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    GlassChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        leading = leading,
        accent = Candy.Chip,
    )
}

/**
 * Subtle right-edge fade mask for horizontal filter chip strips.
 */
fun Modifier.chipRowFade(): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            val edge = 28.dp.toPx().coerceAtMost(size.width * 0.25f)
            if (edge > 1f) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.0f to Color.Black,
                        1.0f to Color.Transparent,
                        startX = size.width - edge,
                        endX = size.width,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
        }

/**
 * Pastel gradient card paint: rounded shape + vertical tone gradient +
 * subtle bottom-right radial corner glow + lit top white rim.
 */
@Composable
fun Modifier.cardPaint(
    tone: CardTone,
    radius: Dp = 28.dp,
): Modifier {
    val c = clear
    val t = tone.resolve(c)
    val shape = RoundedCornerShape(radius)
    return this
        .clip(shape)
        .drawBehind {
            val rPx = radius.toPx()
            drawRoundRect(
                brush = Brush.verticalGradient(t.fill),
                cornerRadius = CornerRadius(rPx, rPx),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(t.shade.copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(size.width * 0.88f, size.height * 0.88f),
                    radius = size.maxDimension * 0.72f,
                ),
            )
        }
        .border(
            width = 1.dp,
            brush = Brush.verticalGradient(listOf(t.edge, t.edge.copy(alpha = t.edge.alpha * 0.25f))),
            shape = shape,
        )
}

@Immutable
data class ScreenChromeInsets(
    val top: Dp = 8.dp,
    val bottom: Dp = 112.dp,
)

val LocalScreenChromeInsets = staticCompositionLocalOf { ScreenChromeInsets() }

/**
 * Tracks card keys that have already played their initial entrance animation during this
 * composition session so returning to a previously visited tab stays instantaneous.
 */
val LocalRiseSeenKeys = staticCompositionLocalOf<MutableSet<String>?> { null }

@Composable
fun Modifier.riseIn(
    index: Int,
    key: Any? = Unit,
): Modifier {
    val reduce = LocalMotionPolicy.current.reduceMotion
    val seenKeys = LocalRiseSeenKeys.current
    val token = "${key}_${index}"
    val alreadySeen = seenKeys != null && token in seenKeys
    val anim = remember(token) { Animatable(if (reduce || alreadySeen) 1f else 0f) }
    LaunchedEffect(token, reduce) {
        if (reduce || alreadySeen) {
            anim.snapTo(1f)
            seenKeys?.add(token)
        } else {
            seenKeys?.add(token)
            val stepDelay = (index.coerceAtMost(8) * 32L)
            if (stepDelay > 0L) delay(stepDelay)
            anim.animateTo(1f, Fluid.rise())
        }
    }
    return graphicsLayer {
        val p = anim.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * 26f
        val s = 0.96f + 0.04f * p
        scaleX = s
        scaleY = s
    }
}

/**
 * Expressive bento feature / tool card:
 * tall rounded tonal card with badge pill at top and lower-left DM Serif / Plus Jakarta title.
 */
@Composable
fun ToneBentoTile(
    tone: CardTone,
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    activeDot: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = clear
    val resolved = tone.resolve(c)
    val inkColor = if (resolved.darkTint) Color.White else c.ink
    val subColor = if (resolved.darkTint) Color.White.copy(alpha = 0.78f) else resolved.accent.copy(alpha = 0.88f)

    Column(
        modifier
            .defaultMinSize(minHeight = 140.dp)
            .cardPaint(tone = tone, radius = 26.dp)
            .pressable(onClick = onClick, scale = 0.965f, role = Role.Button)
            .padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(
                        if (resolved.darkTint) Color.White.copy(alpha = 0.22f)
                        else resolved.accent.copy(alpha = 0.14f),
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (resolved.darkTint) Color.White else resolved.accent,
                    modifier = Modifier.size(19.dp),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (activeDot) {
                    Box(
                        Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(Candy.Lime)
                            .border(1.5.dp, Color.White, CircleShape),
                    )
                }
                if (!badge.isNullOrBlank()) {
                    Text(
                        text = badge,
                        style = ClearType.num.copy(fontSize = 11.5.sp),
                        color = inkColor.copy(alpha = 0.85f),
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (resolved.darkTint) Color.White.copy(alpha = 0.18f)
                                else Color.White.copy(alpha = 0.62f),
                                CircleShape,
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Column {
            Text(
                text = title,
                style = ClearType.card.copy(fontWeight = FontWeight.Bold),
                color = inkColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = ClearType.sub.copy(fontSize = 12.sp, lineHeight = 15.5.sp),
                    color = subColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Miniature Clear-style theme preview cards (`System`, `Light`, `Dark`, `Amoled`, `Dynamic`).
 */
@Composable
fun ThemePickerRow(
    modes: List<String>,
    selectedMode: String,
    onSelectMode: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = clear
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        modes.forEach { mode ->
            val selected = mode.equals(selectedMode, ignoreCase = true)
            val previewColors = when (mode) {
                "Light" -> listOf(Color(0xFF9AB4DC), Color(0xFFF3F6FC), Candy.Sky)
                "Dark" -> listOf(Color(0xFF0A0B1E), Color(0xFF1F2248), Candy.Grape)
                "Amoled" -> listOf(Color.Black, Color(0xFF121420), Candy.Mint)
                "Dynamic" -> listOf(Color(0xFFD9C3F4), Color(0xFFCDEEF7), Candy.Bubblegum)
                else -> listOf(Color(0xFF9AB4DC), Color(0xFF14123A), Candy.Sky)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        if (selected) Candy.Sky.copy(alpha = if (c.isDark) 0.22f else 0.14f)
                        else if (c.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.56f),
                    )
                    .border(
                        width = if (selected) 2.dp else 1.dp,
                        color = if (selected) Candy.Sky else c.hair,
                        shape = RoundedCornerShape(18.dp),
                    )
                    .pressable(onClick = { onSelectMode(mode) }, feel = Feel.Toggle, role = Role.RadioButton)
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.linearGradient(listOf(previewColors[0], previewColors[1])),
                        )
                        .padding(6.dp),
                ) {
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth(0.68f)
                            .height(10.dp)
                            .clip(CircleShape)
                            .background(previewColors[2]),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = mode,
                    style = ClearType.label.copy(fontSize = 11.sp),
                    color = if (selected) Candy.Sky else c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Clear Glass wallpaper picker (`Aurora` gliding ambient light vs `Liquid` glossy waves).
 */
@Composable
fun WallpaperPickerRow(
    onPickCustomPhoto: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = clear
    val ctx = LocalContext.current
    val current = GlassSettings.wallpaper
    val items = listOf(Wallpaper.Aurora, Wallpaper.Liquid) + if (onPickCustomPhoto != null) listOf(Wallpaper.Custom) else emptyList()

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items.forEach { wall ->
            val selected = current == wall
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        if (selected) Candy.Grape.copy(alpha = if (c.isDark) 0.24f else 0.14f)
                        else if (c.isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.56f),
                    )
                    .border(
                        width = if (selected) 2.dp else 1.dp,
                        color = if (selected) Candy.Grape else c.hair,
                        shape = RoundedCornerShape(18.dp),
                    )
                    .pressable(
                        onClick = {
                            if (wall == Wallpaper.Custom && onPickCustomPhoto != null) onPickCustomPhoto()
                            else GlassSettings.selectWallpaper(ctx, wall)
                        },
                        feel = Feel.Toggle,
                        role = Role.RadioButton,
                    )
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp)),
                ) {
                    when (wall) {
                        Wallpaper.Aurora -> Box(
                            Modifier
                                .fillMaxSize()
                                .background(Brush.linearGradient(c.wall)),
                        )
                        Wallpaper.Liquid -> Image(
                            painter = painterResource(
                                if (c.isDark) R.drawable.wallpaper_liquid_dark else R.drawable.wallpaper_liquid_light,
                            ),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Wallpaper.Custom -> Box(
                            Modifier
                                .fillMaxSize()
                                .background(Brush.linearGradient(listOf(Candy.Bubblegum.copy(alpha = 0.55f), Candy.Sky.copy(alpha = 0.55f)))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(LucideIcons.Image, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(wall.label, style = ClearType.label, color = if (selected) Candy.Grape else c.ink, maxLines = 1)
                Text(wall.subtitle, style = ClearType.fine, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
