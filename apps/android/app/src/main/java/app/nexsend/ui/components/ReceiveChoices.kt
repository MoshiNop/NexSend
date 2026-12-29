package app.nexsend.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.soft.SoftCheckMark
import app.nexsend.ui.soft.SoftLabel
import app.nexsend.ui.soft.SoftPill
import app.nexsend.ui.soft.SoftPillTone
import app.nexsend.ui.soft.SoftSettingDivider
import app.nexsend.ui.soft.SoftSettingGroup
import app.nexsend.ui.soft.softPressable
import app.nexsend.ui.theme.SoftType
import app.nexsend.ui.theme.soft
import org.json.JSONObject

/** One entry of a list where exactly one is chosen. */
data class SoftOption<T>(val value: T, val label: String, val hint: String, val note: String? = null)

/** A list of options with the chosen one ticked. Every option stays in sight and can be picked. */
@Composable
fun <T> SoftOptionList(
    options: List<SoftOption<T>>,
    selected: T,
    onPick: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = soft
    SoftSettingGroup {
        Column(modifier = modifier.selectableGroup()) {
            options.forEachIndexed { index, option ->
                if (index > 0) SoftSettingDivider()
                val chosen = option.value == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 60.dp)
                        .softPressable(
                            pressedScale = 0.99f,
                            role = Role.RadioButton,
                            onClick = { onPick(option.value) },
                        )
                        .semantics { this.selected = chosen }
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp),
                ) {
                    SoftCheckMark(checked = chosen)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(option.label, style = SoftType.itemTitle, color = s.ink)
                        Text(option.hint, style = SoftType.meta, color = s.ink2)
                    }
                    if (option.note != null) SoftPill(text = option.note, tone = SoftPillTone.Canvas)
                }
            }
        }
    }
}

/** Who can find this device. The 10-minute choice is one of the options, not a separate state. */
enum class VisibilityChoice(val coreMode: String?) {
    Everyone("Everyone"),
    EveryoneTimed(null),
    PairedOnly("ContactsOnly"),
    Hidden("Hidden"),
}

fun visibilityChoiceOf(mode: String, timerRemainingSecs: Int?): VisibilityChoice = when {
    mode.equals("Everyone", ignoreCase = true) ->
        if ((timerRemainingSecs ?: 0) > 0) VisibilityChoice.EveryoneTimed else VisibilityChoice.Everyone
    mode.equals("ContactsOnly", ignoreCase = true) -> VisibilityChoice.PairedOnly
    else -> VisibilityChoice.Hidden
}

/** The core command for a choice, as JSON. Any choice also ends a running 10-minute timer. */
fun visibilityCommandJson(choice: VisibilityChoice): String =
    if (choice.coreMode == null) {
        """{"command":"enable_everyone_for_ten_minutes"}"""
    } else {
        """{"command":"set_visibility_mode","mode":"${choice.coreMode}"}"""
    }

fun formatVisibilityTimer(secs: Int): String =
    "${secs.coerceAtLeast(0) / 60}:${(secs.coerceAtLeast(0) % 60).toString().padStart(2, '0')}"

/** One line for the places that show the state. */
fun visibilitySummary(mode: String, timerRemainingSecs: Int?): String =
    when (visibilityChoiceOf(mode, timerRemainingSecs)) {
        VisibilityChoice.EveryoneTimed -> "Visible to everyone · ${formatVisibilityTimer(timerRemainingSecs ?: 0)}"
        VisibilityChoice.Everyone -> "Visible to everyone"
        VisibilityChoice.PairedOnly -> "Visible to paired devices"
        VisibilityChoice.Hidden -> "Hidden"
    }

fun visibilityOptions(timerRemainingSecs: Int?): List<SoftOption<VisibilityChoice>> {
    val left = timerRemainingSecs ?: 0
    return listOf(
        SoftOption(VisibilityChoice.Everyone, "Everyone nearby", "Any device on this network can find this one"),
        SoftOption(
            VisibilityChoice.EveryoneTimed,
            "Everyone for 10 minutes",
            "Goes back to paired devices or hidden by itself",
            if (left > 0) "${formatVisibilityTimer(left)} left" else null,
        ),
        SoftOption(VisibilityChoice.PairedOnly, "Paired devices only", "Your own devices and the ones you paired"),
        SoftOption(VisibilityChoice.Hidden, "Hidden", "Nobody can find this device. You can still send."),
    )
}

/** What happens to incoming files, by the core's name for it. */
val AcceptOptions: List<SoftOption<String>> = listOf(
    SoftOption("Off", "Ask every time", "You approve each transfer"),
    SoftOption("Favorites", "Paired and favorites", "Saved without asking; every other device still asks"),
    SoftOption("On", "Every device", "Nothing asks. Use it only on a network you trust."),
)

fun acceptLabel(quickSaveMode: String): String =
    AcceptOptions.firstOrNull { it.value.equals(quickSaveMode, ignoreCase = true) }?.label ?: AcceptOptions[0].label

@Composable
fun VisibilityOptions(state: AndroidUiState, bridge: NexSendAndroidBridge) {
    SoftOptionList(
        options = visibilityOptions(state.timerRemainingSecs),
        selected = visibilityChoiceOf(state.visibilityMode, state.timerRemainingSecs),
        onPick = { choice ->
            val label = visibilityOptions(null).first { it.value == choice }.label
            bridge.dispatchCommand(visibilityCommandJson(choice), "Who can find you: $label")
        },
    )
}

@Composable
fun AcceptFilesOptions(state: AndroidUiState, bridge: NexSendAndroidBridge) {
    SoftOptionList(
        options = AcceptOptions,
        selected = AcceptOptions.firstOrNull { it.value.equals(state.quickSaveMode, ignoreCase = true) }?.value ?: "Off",
        onPick = { mode ->
            bridge.dispatchCommand(
                JSONObject().put("command", "set_quick_save_mode").put("mode", mode).toString(),
                "Incoming files: ${acceptLabel(mode)}",
            )
        },
    )
}

/** Both questions about receiving, one under the other. */
@Composable
fun ReceiveChoices(state: AndroidUiState, bridge: NexSendAndroidBridge) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SoftLabel("Who can find this device", caps = false)
        VisibilityOptions(state, bridge)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SoftLabel("When files arrive", caps = false)
        AcceptFilesOptions(state, bridge)
    }
}

/** How a device is trusted, in the words the interface uses. */
val TrustOptions: List<SoftOption<String>> = listOf(
    SoftOption("MyDevice", "My device", "Yours: can share the clipboard, and files wait for it while it is away"),
    SoftOption("Trusted", "Paired", "Someone you know. It finds this device in paired-only mode."),
    SoftOption("Unknown", "Not paired", "Asks each time, like any new device"),
    SoftOption("Blocked", "Blocked", "Cannot find this device or send to it"),
)

/** The core also calls a trusted device "Paired". */
fun trustValue(trustLevel: String): String = when {
    trustLevel.equals("Paired", ignoreCase = true) -> "Trusted"
    else -> TrustOptions.firstOrNull { it.value.equals(trustLevel, ignoreCase = true) }?.value ?: "Unknown"
}

fun trustLabel(trustLevel: String): String = TrustOptions.first { it.value == trustValue(trustLevel) }.label

/** "1 file", "3 files". */
fun countOf(count: Int, one: String, many: String = one + "s"): String = "$count ${if (count == 1) one else many}"
