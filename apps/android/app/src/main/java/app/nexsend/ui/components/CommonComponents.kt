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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.design.GlassCircle
import app.nexsend.ui.design.GlassPanel
import app.nexsend.ui.design.GlassPill
import app.nexsend.ui.design.LocalMotionPolicy
import app.nexsend.ui.design.NexSendBrandMark
import app.nexsend.ui.design.NexSendMotion
import app.nexsend.ui.design.nexSendPressable
import app.nexsend.ui.theme.LocalNexSendColors

@Composable
fun HeaderAvatarBar(
    title: String,
    alias: String,
    onOpenSearch: (() -> Unit)? = null,
    onOpenProfile: () -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val compact = maxWidth < 370.dp
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                NexSendBrandMark(size = 34.dp)
                Text(
                    text = title,
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() }
                )
                if (onOpenSearch != null && !compact) {
                    GlassPill(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .nexSendPressable(onClick = onOpenSearch)
                            .semantics { role = Role.Button }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Search files & peers",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    Box(modifier = Modifier.weight(1f))
                }
                if (onOpenSearch != null && compact) {
                    GlassCircle(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .size(48.dp)
                            .nexSendPressable(onClick = onOpenSearch)
                            .semantics {
                                role = Role.Button
                                contentDescription = "Search files, apps, and peers"
                            }
                    ) {
                        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                GlassCircle(
                    containerColor = MaterialTheme.colorScheme.primary,
                    borderColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.35f),
                    modifier = Modifier
                        .size(48.dp)
                        .nexSendPressable(onClick = onOpenProfile)
                        .semantics {
                            role = Role.Button
                            contentDescription = "Open device profile for $alias"
                        }
                ) {
                    Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = alias.take(1).uppercase().ifBlank { "N" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
    }
}

/**
 * WCAG / TalkBack compliant Material 3 switch row:
 * merges label + optional subtitle + `Switch` into a single `Role.Switch` toggleable surface
 * with `>= 48.dp` touch target and `onCheckedChange = null` on the inner `Switch`.
 */
@Composable
fun AccessibleSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled
        )
    }
}

@Composable
fun StorageBreakdownBar(
    primaryFraction: Float,
    secondaryFraction: Float,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val showSecondary = secondaryFraction > 0.001f
    val animP by animateFloatAsState(
        targetValue = primaryFraction.coerceIn(0.02f, if (showSecondary) 0.90f else 0.98f),
        animationSpec = NexSendMotion.fineFloatSpring(),
        label = "storagePrimary"
    )
    val animS by animateFloatAsState(
        targetValue = if (showSecondary) {
            secondaryFraction.coerceIn(0.02f, (0.95f - animP).coerceAtLeast(0.02f))
        } else {
            0.0f
        },
        animationSpec = NexSendMotion.fineFloatSpring(),
        label = "storageSecondary"
    )
    val usedDesc = "${(animP * 100).toInt()} percent used"
    val rem = (1f - animP - if (showSecondary) animS else 0f).coerceAtLeast(0.02f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(scheme.surfaceContainerHighest)
            .semantics {
                contentDescription = if (showSecondary) {
                    "Storage breakdown: ${(animP * 100).toInt()} percent primary, ${(animS * 100).toInt()} percent secondary"
                } else {
                    "Device storage: $usedDesc"
                }
            }
    ) {
        Box(
            modifier = Modifier
                .weight(animP)
                .fillMaxHeight()
                .background(
                    Brush.horizontalGradient(
                        listOf(scheme.primary, scheme.secondary)
                    )
                )
        )
        if (showSecondary && animS > 0.001f) {
            Box(
                modifier = Modifier
                    .weight(animS)
                    .fillMaxHeight()
                    .background(scheme.tertiary)
            )
        }
        Box(
            modifier = Modifier
                .weight(rem)
                .fillMaxHeight()
        )
    }
}

@Composable
fun QuickConnectRadar(
    peers: List<PeerUiModel>,
    localAlias: String,
    onPeerClick: (PeerUiModel) -> Unit,
    isScanning: Boolean = false
) {
    val ext = LocalNexSendColors.current
    val policy = LocalMotionPolicy.current
    val sweep = if (isScanning && !policy.reduceMotion) {
        val pulseTransition = rememberInfiniteTransition(label = "radarPulse")
        val animated by pulseTransition.animateFloat(
            initialValue = 0.20f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "sweep"
        )
        animated
    } else {
        0.62f
    }

    val ringColor = ext.radarRing
    val centerColor = MaterialTheme.colorScheme.primary

    GlassPanel(
        shape = RoundedCornerShape(22.dp),
        containerColor = ext.radarField,
        elevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 148.dp)
            .semantics {
                contentDescription = "Nearby radar for $localAlias showing ${peers.size} discovered device(s)"
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 148.dp)
                .padding(12.dp)
        ) {
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .height(128.dp)
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val maxR = (size.minDimension / 2f - 6f).coerceAtLeast(24f)
                drawCircle(ringColor, maxR * 0.42f, center, style = Stroke(2f))
                drawCircle(ringColor, maxR * 0.68f, center, style = Stroke(2f))
                drawCircle(ringColor, maxR * 0.96f, center, style = Stroke(2f))
                if (isScanning) {
                    drawCircle(
                        color = centerColor.copy(alpha = (1f - sweep) * 0.42f),
                        radius = maxR * sweep,
                        center = center,
                        style = Stroke(3.dp.toPx())
                    )
                }
                drawCircle(centerColor.copy(alpha = 0.16f), radius = 16.dp.toPx(), center = center)
                drawCircle(centerColor, radius = 9.dp.toPx(), center = center)
            }

            if (peers.isEmpty()) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 4.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = if (isScanning) "Scanning local subnet..." else "Listening for nearby NexSend devices...",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    peers.forEach { peer ->
                        val trustBadge = when {
                            peer.trustLevel.equals("Trusted", ignoreCase = true) ||
                                peer.trustLevel.equals("MyDevice", ignoreCase = true) -> "Trusted"
                            else -> "Online"
                        }
                        Surface(
                            modifier = Modifier
                                .widthIn(min = 128.dp, max = 210.dp)
                                .defaultMinSize(minHeight = 48.dp)
                                .nexSendPressable(onClick = { onPeerClick(peer) })
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "Send to ${peer.displayName}, ${peer.platform}, $trustBadge"
                                },
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            tonalElevation = 2.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(ext.successFg)
                                )
                                Column(modifier = Modifier.weight(1f, fill = false)) {
                                    Text(
                                        text = peer.displayName,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${peer.platform} • $trustBadge",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
