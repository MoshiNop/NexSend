package app.nexsend.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.art.DevicePicture
import app.nexsend.ui.soft.SoftButton
import app.nexsend.ui.soft.SoftButtonRow
import app.nexsend.ui.soft.SoftButtonVariant
import app.nexsend.ui.soft.SoftCard
import app.nexsend.ui.soft.SoftCheckMark
import app.nexsend.ui.soft.SoftCircleButton
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSheetContainer
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.soft.softSurface
import app.nexsend.ui.theme.LocalSoftMotion
import app.nexsend.ui.theme.LocalSoftWindowLayout
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft

/** How far the dock reaches up from the navigation bar of the system. */
internal val DockTop = 76.dp

/** A bar that a page shows at the bottom of the screen, such as the one for chosen files. */
@Stable
class PageBar(val replacesDock: Boolean) {
    /** How far it reaches up from the navigation bar of the system. */
    var top by mutableStateOf(0.dp)
        internal set
}

/** Tells the shell about the bar of the page, so the dock and the messages make way for it. */
@Stable
class PageBarHost {
    var current by mutableStateOf<PageBar?>(null)
        internal set
}

val LocalPageBarHost = staticCompositionLocalOf { PageBarHost() }

/** The room a list needs at its end so that its last row can be scrolled clear of [bar]. */
@Composable
fun PaddingValues.clearOf(bar: PageBar?): PaddingValues {
    if (bar == null) return this
    val direction = LocalLayoutDirection.current
    val systemBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    return PaddingValues(
        start = calculateStartPadding(direction),
        end = calculateEndPadding(direction),
        top = calculateTopPadding(),
        bottom = maxOf(calculateBottomPadding(), systemBar + bar.top + 16.dp),
    )
}

/** A card that floats over the end of the page. It takes the place of the dock, or sits above it. */
@Composable
fun BoxScope.FloatingPageBar(
    visible: Boolean,
    bar: PageBar,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val s = soft
    val host = LocalPageBarHost.current
    val density = LocalDensity.current
    val reduced = LocalSoftMotion.current.reduced
    val hasDock = !LocalSoftWindowLayout.current.useNavigationRail
    if (visible) {
        DisposableEffect(host, bar) {
            host.current = bar
            onDispose { if (host.current === bar) host.current = null }
        }
    }
    val gap = if (hasDock && !bar.replacesDock) DockTop + 10.dp else 14.dp
    AnimatedVisibility(
        visible = visible,
        enter = if (reduced) fadeIn(tween(1)) else slideInVertically(tween(300)) { it / 2 } + fadeIn(tween(180)),
        exit = if (reduced) fadeOut(tween(1)) else slideOutVertically(tween(220)) { it / 2 } + fadeOut(tween(160)),
        modifier = modifier.align(Alignment.BottomCenter),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // As behind the dock: the list fades into the paper.
                .background(Brush.verticalGradient(0f to s.canvas.copy(alpha = 0f), 0.45f to s.canvas.copy(alpha = 0.92f), 1f to s.canvas))
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 22.dp, bottom = gap),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val shape = RoundedCornerShape(30.dp)
            Box(
                modifier = Modifier
                    .onSizeChanged { bar.top = with(density) { it.height.toDp() } + gap }
                    .widthIn(max = 640.dp)
                    .shadow(14.dp, shape, ambientColor = Color.Black.copy(alpha = 0.30f), spotColor = Color.Black.copy(alpha = 0.30f))
                    .softSurface(s.card, shape, s.ink.copy(alpha = 0.14f))
                    // A tap beside a button stays here and does not reach the list underneath.
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                content()
            }
        }
    }
}

/** One thing that can be done with the chosen files. */
class SelectionAction(
    val label: String,
    val icon: ImageVector,
    val tone: Tone = Tone.Plain,
    val onClick: () -> Unit,
) {
    enum class Tone { Main, Plain, Danger }
}

/** How many files are chosen, and what can be done with them. */
@Composable
fun SelectionBar(
    count: Int,
    totalBytes: Long,
    allChosen: Boolean,
    onToggleAll: () -> Unit,
    onClose: () -> Unit,
    actions: List<SelectionAction>,
) {
    val s = soft
    val summary: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(
                text = if (count == 0) "Choose files" else "$count selected",
                style = SoftType.itemTitle.copy(fontSize = 16.sp),
                color = s.ink,
                modifier = Modifier.testTag("selection_count"),
            )
            Text(
                text = if (count == 0) "Tap them in the list" else NexSendAndroidBridge.formatShortSize(totalBytes),
                style = SoftType.meta,
                color = s.ink2,
            )
        }
    }
    val controls: @Composable () -> Unit = {
        SoftPill(
            text = if (allChosen) "None" else "All",
            tone = SoftPillTone.Canvas,
            onClick = onToggleAll,
            modifier = Modifier.semantics { contentDescription = if (allChosen) "Select none" else "Select all" },
        )
        SoftCircleButton(
            icon = LucideIcons.Close,
            contentDescription = "Stop selecting",
            onClick = onClose,
            size = 38.dp,
            backgroundColor = s.canvas,
            iconSize = 16.dp,
        )
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.padding(10.dp)) {
        if (maxWidth >= 520.dp * maxOf(1f, fontScale)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                summary(Modifier.weight(1f).padding(start = 8.dp))
                actions.forEach { SelectionButton(it, count > 0, Modifier.width(74.dp * maxOf(1f, fontScale))) }
                controls()
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    summary(Modifier.weight(1f).padding(start = 8.dp))
                    controls()
                }
                // Four beside each other, or two and two when the letters are large.
                val perRow = if ((this@BoxWithConstraints.maxWidth - 18.dp) / 4 >= 58.dp * fontScale) 4 else 2
                actions.chunked(perRow).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { SelectionButton(it, count > 0, Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionButton(action: SelectionAction, enabled: Boolean, modifier: Modifier) {
    val s = soft
    val main = action.tone == SelectionAction.Tone.Main
    val ink = when (action.tone) {
        SelectionAction.Tone.Main -> s.onAccent
        SelectionAction.Tone.Danger -> s.bad
        SelectionAction.Tone.Plain -> s.ink
    }
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 54.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .softSurface(if (main) s.accent else s.canvas, RoundedCornerShape(18.dp), Color.Transparent)
            .softPressable(enabled = enabled, onClick = action.onClick)
            .padding(horizontal = 2.dp, vertical = 7.dp)
            .testTag("selection_${action.label}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(action.icon, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        Text(text = action.label, style = SoftType.dockTab.copy(fontSize = 12.sp), color = ink, textAlign = TextAlign.Center, maxLines = 1)
    }
}

/** The files that wait, with the button that opens the choice of devices. */
@Composable
fun SendBar(included: Int, total: Int, totalBytes: Long, onSend: () -> Unit) {
    val s = soft
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 9.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = if (included == total) countOf(total, "file") else "$included of ${countOf(total, "file")}",
                style = SoftType.itemTitle,
                color = s.ink,
            )
            Text(
                text = if (included == 0) "Tick what to send" else NexSendAndroidBridge.formatShortSize(totalBytes),
                style = SoftType.meta,
                color = s.ink2,
            )
        }
        SoftButton(
            label = "Send to",
            leadingIcon = LucideIcons.Send,
            variant = SoftButtonVariant.Primary,
            enabled = included > 0,
            onClick = onSend,
            modifier = Modifier.testTag("send_bar_btn"),
        )
    }
}

/** The devices that files can be sent to now. */
fun devicesToSendTo(nearby: List<PeerUiModel>): List<PeerUiModel> =
    nearby.filter { trustLabel(it.trustLevel) != "Blocked" }.distinctBy { it.deviceId }

/** Choosing "all" when all are chosen clears the choice. */
fun toggleAllDevices(devices: List<PeerUiModel>, chosen: Set<String>): Set<String> {
    val all = devices.mapTo(LinkedHashSet()) { it.deviceId }
    return if (chosen.containsAll(all)) emptySet() else all
}

/** What the button says: it always names who gets the files. */
fun sendToLabel(devices: List<PeerUiModel>, chosen: List<PeerUiModel>): String = when {
    chosen.isEmpty() -> "Choose a device"
    chosen.size == 1 -> "Send to ${chosen.first().displayName}"
    chosen.size == devices.size -> "Send to all ${chosen.size} devices"
    else -> "Send to ${chosen.size} devices"
}

private val DeviceIdsSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

/** Who gets the files: one device, several, or all that are near. */
@Composable
fun SendToSheet(
    nearby: List<PeerUiModel>,
    fileCount: Int,
    totalBytes: Long,
    onSend: (List<PeerUiModel>) -> Unit,
    onWebLink: () -> Unit,
    onPairWithQr: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = soft
    val devices = remember(nearby) { devicesToSendTo(nearby) }
    // The only device near is ticked when the sheet opens. One that appears later never is, so
    // the files cannot go to a device that took the place of another at the last moment.
    var chosenIds by rememberSaveable(stateSaver = DeviceIdsSaver) {
        mutableStateOf(devices.singleOrNull()?.let { setOf(it.deviceId) } ?: emptySet())
    }
    val chosen = devices.filter { it.deviceId in chosenIds }

    SoftSheetContainer(
        onDismiss = onDismiss,
        title = "Send to",
        subtitle = "${countOf(fileCount, "file")}, ${NexSendAndroidBridge.formatShortSize(totalBytes)}",
        footer = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (devices.isNotEmpty()) {
                    SoftButton(
                        label = sendToLabel(devices, chosen),
                        leadingIcon = LucideIcons.Send,
                        variant = SoftButtonVariant.Primary,
                        large = true,
                        enabled = chosen.isNotEmpty(),
                        onClick = { onSend(chosen) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("send_to_btn"),
                    )
                }
                SoftButtonRow(modifier = Modifier.fillMaxWidth(), spacing = 8.dp) {
                    SoftButton(
                        label = "Web link",
                        leadingIcon = LucideIcons.Globe,
                        variant = SoftButtonVariant.Soft,
                        onClick = onWebLink,
                    )
                    SoftButton(
                        label = "Pair with QR",
                        leadingIcon = LucideIcons.QrCode,
                        variant = SoftButtonVariant.Soft,
                        onClick = onPairWithQr,
                    )
                }
            }
        },
    ) {
        if (devices.isEmpty()) {
            SoftCard(contentPadding = PaddingValues(16.dp)) {
                Text("No devices found yet", style = SoftType.itemTitle, color = s.ink)
                Text(
                    text = "Open NexSend on the other device, on the same Wi-Fi.",
                    style = SoftType.meta.copy(fontSize = 13.sp, lineHeight = 19.sp),
                    color = s.ink2,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            return@SoftSheetContainer
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .softSurface(s.card, RoundedCornerShape(26.dp), s.line),
        ) {
            if (devices.size > 1) {
                DeviceChoiceRow(
                    title = "All devices",
                    meta = "${devices.size} near you",
                    checked = chosen.size == devices.size,
                    onToggle = { chosenIds = toggleAllDevices(devices, chosenIds) },
                    modifier = Modifier.testTag("send_to_all"),
                ) {
                    Icon(LucideIcons.TabletSmartphone, contentDescription = null, tint = s.ink, modifier = Modifier.size(24.dp))
                }
            }
            devices.forEachIndexed { index, peer ->
                if (index > 0 || devices.size > 1) SoftSettingDivider()
                DeviceChoiceRow(
                    title = peer.displayName,
                    meta = listOfNotNull(peer.platform, peer.protocolLabel.takeIf { peer.protocolKind != "NexSend" }).joinToString(" · "),
                    checked = peer.deviceId in chosenIds,
                    onToggle = { chosenIds = if (peer.deviceId in chosenIds) chosenIds - peer.deviceId else chosenIds + peer.deviceId },
                    modifier = Modifier.testTag("send_to_${peer.deviceId}"),
                ) {
                    DevicePicture(peer.platform, peer.displayName, size = 44.dp, form = peer.formFactor)
                }
            }
        }
    }
}

@Composable
private fun DeviceChoiceRow(
    title: String,
    meta: String,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    picture: @Composable () -> Unit,
) {
    val s = soft
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .background(if (checked) s.accentSoft else Color.Transparent)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SoftCheckMark(checked = checked)
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { picture() }
        Column(Modifier.weight(1f)) {
            Text(title, style = SoftType.itemTitle, color = s.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(meta, style = SoftType.meta, color = s.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
