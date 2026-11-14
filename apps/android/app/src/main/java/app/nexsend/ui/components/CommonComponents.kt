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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
    onOpenProfile: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        NexSendBrandMark(size = 36.dp)
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (onOpenSearch != null) {
            GlassPill(
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 44.dp)
                    .nexSendPressable(onClick = onOpenSearch)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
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
        GlassCircle(
            containerColor = MaterialTheme.colorScheme.primary,
            borderColor = Color.White.copy(alpha = 0.4f),
            modifier = Modifier
                .size(44.dp)
                .nexSendPressable(onClick = onOpenProfile)
                .semantics { contentDescription = "Open device profile for $alias" }
        ) {
            Box(
                modifier = Modifier.size(44.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = alias.take(1).uppercase().ifBlank { "N" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
fun StorageBreakdownBar(
    primaryFraction: Float,
    secondaryFraction: Float,
    modifier: Modifier = Modifier
) {
    val animP by animateFloatAsState(
        targetValue = primaryFraction.coerceIn(0.02f, 0.90f),
        animationSpec = NexSendMotion.fineFloatSpring(),
        label = "storagePrimary"
    )
    val animS by animateFloatAsState(
        targetValue = secondaryFraction.coerceIn(0.02f, (0.95f - animP).coerceAtLeast(0.02f)),
        animationSpec = NexSendMotion.fineFloatSpring(),
        label = "storageSecondary"
    )
    val rem = (1f - animP - animS).coerceAtLeast(0.05f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .semantics {
                contentDescription = "Storage breakdown: ${(animP * 100).toInt()} percent primary, ${(animS * 100).toInt()} percent media"
            }
    ) {
        Box(
            modifier = Modifier
                .weight(animP)
                .fillMaxHeight()
                .background(
                    Brush.horizontalGradient(
                        listOf(Color(0xFF1663FF), Color(0xFF4A8CFF))
                    )
                )
        )
        Box(
            modifier = Modifier
                .weight(animS)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.tertiary)
        )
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
    onPeerClick: (PeerUiModel) -> Unit
) {
    val ext = LocalNexSendColors.current
    val policy = LocalMotionPolicy.current
    val sweep by if (!policy.reduceMotion) {
        val pulseTransition = rememberInfiniteTransition(label = "radarPulse")
        pulseTransition.animateFloat(
            initialValue = 0.20f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "sweep"
        )
    } else {
        remember { mutableStateOf(0.55f) }
    }

    val ringColor = ext.radarRing
    val centerColor = MaterialTheme.colorScheme.primary

    GlassPanel(
        shape = RoundedCornerShape(22.dp),
        containerColor = ext.radarField,
        elevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 200.dp)
            .semantics {
                contentDescription = "Nearby radar for $localAlias showing ${peers.size} discovered device(s)"
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 200.dp)
                .padding(12.dp)
        ) {
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .height(176.dp)
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val maxR = (size.minDimension / 2f - 6f).coerceAtLeast(24f)
                drawCircle(ringColor, maxR * 0.42f, center, style = Stroke(2f))
                drawCircle(ringColor, maxR * 0.68f, center, style = Stroke(2f))
                drawCircle(ringColor, maxR * 0.96f, center, style = Stroke(2f))
                drawCircle(
                    color = centerColor.copy(alpha = (1f - sweep) * 0.42f),
                    radius = maxR * sweep,
                    center = center,
                    style = Stroke(3.dp.toPx())
                )
                drawCircle(centerColor.copy(alpha = 0.16f), radius = 18.dp.toPx(), center = center)
                drawCircle(centerColor, radius = 10.dp.toPx(), center = center)
            }

            if (peers.isEmpty()) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 6.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = "Listening for nearby NexSend devices...",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val orbitPeers = peers.take(4)
                val alignments = listOf(
                    Alignment.TopStart,
                    Alignment.TopEnd,
                    Alignment.BottomStart,
                    Alignment.BottomEnd
                )
                orbitPeers.forEachIndexed { idx, peer ->
                    val align = alignments[idx % alignments.size]
                    Surface(
                        modifier = Modifier
                            .align(align)
                            .widthIn(max = 156.dp)
                            .defaultMinSize(minHeight = 42.dp)
                            .nexSendPressable(onClick = { onPeerClick(peer) }),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        tonalElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF22C55E))
                            )
                            Column {
                                Text(
                                    text = peer.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = peer.platform,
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
