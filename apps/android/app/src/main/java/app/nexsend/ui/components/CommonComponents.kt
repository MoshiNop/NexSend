package app.nexsend.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.glass.Feel
import app.nexsend.ui.glass.Fluid
import app.nexsend.ui.glass.GlassCircle
import app.nexsend.ui.glass.GlassSettings
import app.nexsend.ui.glass.GlassToggle
import app.nexsend.ui.glass.LocalGlassLuminance
import app.nexsend.ui.glass.LocalMotionPolicy
import app.nexsend.ui.glass.glass
import app.nexsend.ui.glass.glassTintColor
import app.nexsend.ui.glass.pressable
import app.nexsend.ui.glass.rimColor
import app.nexsend.ui.glass.wash
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.ClearType
import app.nexsend.ui.theme.clear
import app.nexsend.ui.theme.glowing
import app.nexsend.ui.theme.resolve

@Composable
fun HeaderAvatarBar(
    title: String,
    alias: String,
    onOpenSearch: (() -> Unit)? = null,
    onOpenInfo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = clear
    val lum = LocalGlassLuminance.current
    val glassStyle = GlassSettings.style
    val barSurface = lum.glassTintColor(c, glassStyle)

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val compact = maxWidth < 370.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .glass(
                    shape = CircleShape,
                    surface = barSurface,
                    blur = glassStyle.blur,
                    style = glassStyle,
                    elevation = 12.dp,
                    highlightColor = lum.rimColor(),
                )
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .defaultMinSize(minHeight = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NexSendBrandMark(size = 32.dp)
            Text(
                text = title,
                style = (if (compact) ClearType.group else ClearType.card.copy(fontSize = 19.sp)).glowing(c.isDark),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (onOpenSearch != null && !compact) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(CircleShape)
                        .background(
                            if (c.isDark) Color.White.copy(alpha = 0.10f)
                            else Color.White.copy(alpha = 0.44f),
                            CircleShape,
                        )
                        .border(
                            1.dp,
                            if (c.isDark) Color.White.copy(alpha = 0.16f)
                            else Color.White.copy(alpha = 0.64f),
                            CircleShape,
                        )
                        .pressable(onClick = onOpenSearch, scale = 0.97f, role = Role.Button)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = LucideIcons.Search,
                        contentDescription = null,
                        tint = Candy.Sky,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Search files & peers",
                        style = ClearType.sub,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Box(modifier = Modifier.weight(1f))
            }
            if (onOpenSearch != null && compact) {
                GlassCircle(
                    onClick = onOpenSearch,
                    size = 40.dp,
                    modifier = Modifier.semantics {
                        role = Role.Button
                        contentDescription = "Search files, apps, and peers"
                    },
                ) {
                    Icon(
                        imageVector = LucideIcons.Search,
                        contentDescription = null,
                        tint = Candy.Sky,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            GlassCircle(
                onClick = onOpenInfo,
                size = 40.dp,
                tint = Candy.Sky,
                modifier = Modifier.semantics {
                    role = Role.Button
                    contentDescription = "About NexSend and device information for $alias"
                },
            ) {
                Icon(
                    imageVector = LucideIcons.Info,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
fun AccessibleSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    val c = clear
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = ClearType.item,
                color = if (enabled) c.ink else c.muted,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = ClearType.sub,
                    color = c.muted,
                )
            }
        }
        GlassToggle(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            accent = Candy.Lime,
        )
    }
}

@Composable
fun StorageBreakdownBar(
    primaryFraction: Float,
    secondaryFraction: Float,
    modifier: Modifier = Modifier,
) {
    val c = clear
    val showSecondary = secondaryFraction > 0.001f
    val animP by animateFloatAsState(
        targetValue = primaryFraction.coerceIn(0.02f, if (showSecondary) 0.90f else 0.98f),
        animationSpec = Fluid.follow(visibilityThreshold = 0.0005f),
        label = "storagePrimary",
    )
    val animS by animateFloatAsState(
        targetValue = if (showSecondary) {
            secondaryFraction.coerceIn(0.02f, (0.95f - animP).coerceAtLeast(0.02f))
        } else 0.0f,
        animationSpec = Fluid.follow(visibilityThreshold = 0.0005f),
        label = "storageSecondary",
    )
    val rem = (1f - animP - if (showSecondary) animS else 0f).coerceAtLeast(0.02f)
    val trackBg = if (c.isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF172033).copy(alpha = 0.08f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(CircleShape)
            .background(trackBg)
            .semantics {
                contentDescription = if (showSecondary) {
                    "Storage breakdown: ${(animP * 100).toInt()} percent primary, ${(animS * 100).toInt()} percent secondary"
                } else {
                    "Device storage: ${(animP * 100).toInt()} percent used"
                }
            },
    ) {
        Box(
            modifier = Modifier
                .weight(animP)
                .fillMaxHeight()
                .background(Brush.horizontalGradient(listOf(Candy.Sky, Candy.Grape))),
        )
        if (showSecondary && animS > 0.001f) {
            Box(
                modifier = Modifier
                    .weight(animS)
                    .fillMaxHeight()
                    .background(Candy.Mint),
            )
        }
        Box(modifier = Modifier.weight(rem).fillMaxHeight())
    }
}

@Composable
fun QuickConnectRadar(
    peers: List<PeerUiModel>,
    localAlias: String,
    onPeerClick: (PeerUiModel) -> Unit,
    isScanning: Boolean = false,
) {
    val c = clear
    val tone = CardTone.Ice.resolve(c)
    val policy = LocalMotionPolicy.current
    val sweep = if (isScanning && !policy.reduceMotion) {
        val pulseTransition = rememberInfiniteTransition(label = "radarPulse")
        val animated by pulseTransition.animateFloat(
            initialValue = 0.20f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "sweep",
        )
        animated
    } else 0.62f

    val ringColor = Candy.Sky.copy(alpha = if (c.isDark) 0.28f else 0.22f)
    val centerColor = Candy.Sky
    val shape = RoundedCornerShape(26.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 148.dp)
            .clip(shape)
            .background(Brush.verticalGradient(tone.fill), shape)
            .border(1.dp, tone.edge, shape)
            .semantics {
                contentDescription = "Nearby radar for $localAlias showing ${peers.size} discovered device(s)"
            }
            .padding(14.dp),
    ) {
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .height(128.dp),
        ) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = (size.minDimension / 2f - 6f).coerceAtLeast(24f)
            drawCircle(ringColor, maxR * 0.42f, center, style = Stroke(2f))
            drawCircle(ringColor, maxR * 0.68f, center, style = Stroke(2f))
            drawCircle(ringColor, maxR * 0.96f, center, style = Stroke(2f))
            if (isScanning) {
                drawCircle(
                    color = centerColor.copy(alpha = (1f - sweep) * 0.44f),
                    radius = maxR * sweep,
                    center = center,
                    style = Stroke(3.dp.toPx()),
                )
            }
            drawCircle(centerColor.copy(alpha = 0.16f), radius = 16.dp.toPx(), center = center)
            drawCircle(centerColor, radius = 9.dp.toPx(), center = center)
        }

        if (peers.isEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 4.dp)
                    .wash(shape = CircleShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = if (isScanning) "Scanning local subnet..." else "Listening for nearby NexSend devices...",
                    style = ClearType.label,
                    color = c.muted,
                )
            }
        } else {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(top = 64.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                peers.forEach { peer ->
                    val isTrusted = peer.trustLevel.equals("Trusted", ignoreCase = true) ||
                        peer.trustLevel.equals("MyDevice", ignoreCase = true)
                    val trustBadge = if (isTrusted) "Trusted" else "Online"
                    Row(
                        modifier = Modifier
                            .widthIn(min = 128.dp, max = 210.dp)
                            .defaultMinSize(minHeight = 46.dp)
                            .wash(shape = RoundedCornerShape(18.dp))
                            .nexSendPressable(onClick = { onPeerClick(peer) })
                            .semantics {
                                role = Role.Button
                                contentDescription = "Send to ${peer.displayName}, ${peer.platform}, $trustBadge"
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(Candy.Lime),
                        )
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = peer.displayName,
                                style = ClearType.label.copy(fontWeight = FontWeight.Bold),
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${peer.platform} • $trustBadge",
                                style = ClearType.hint,
                                color = c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
