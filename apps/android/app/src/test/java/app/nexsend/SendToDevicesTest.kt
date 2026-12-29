package app.nexsend

import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import app.nexsend.ui.viewmodel.FiveScreenTab
import app.nexsend.ui.NexSendComposeRoot
import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.nexsend.bridge.AndroidPlatformHardwareCallbacks
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.PeerUiModel
import app.nexsend.ui.components.SendToSheet
import app.nexsend.ui.components.devicesToSendTo
import app.nexsend.ui.components.sendToLabel
import app.nexsend.ui.components.toggleAllDevices
import app.nexsend.ui.theme.NexSendTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Files go to the devices that were ticked, and to no other. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1600dp")
class SendToDevicesTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun peer(id: String, trust: String = "Trusted") =
        ScreenGalleryFixtures.rich.nearbyPeers.first().copy(deviceId = id, displayName = "Device $id", trustLevel = trust)

    private fun show(content: @Composable (NexSendAndroidBridge) -> Unit, check: () -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).addOrUpdateActivity(
            ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = app.packageName
                theme = R.style.Theme_NexSend
                applicationInfo = app.applicationInfo
            }
        )
        val bridge = NexSendAndroidBridge(app, NoHardware)
        bridge.close()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent { NexSendTheme(themeMode = "Light", systemDark = false) { content(bridge) } }
            }
            compose.waitForIdle()
            check()
        }
    }

    private var nearby by mutableStateOf<List<PeerUiModel>>(emptyList())
    private var sentTo: List<String>? = null

    private fun withSheet(devices: List<PeerUiModel>, check: () -> Unit) {
        nearby = devices
        show({
            SendToSheet(nearby, 3, 1_000, onSend = { to -> sentTo = to.map { it.deviceId } }, onWebLink = {}, onPairWithQr = {}, onDismiss = {})
        }, check)
    }

    @Test
    fun namesAndAllFollowTheChoice() {
        val devices = devicesToSendTo(listOf(peer("a"), peer("b"), peer("c"), peer("x", trust = "Blocked"), peer("a")))
        assertEquals(listOf("a", "b", "c"), devices.map { it.deviceId })
        assertEquals("Choose a device", sendToLabel(devices, emptyList()))
        assertEquals("Send to Device b", sendToLabel(devices, devices.subList(1, 2)))
        assertEquals("Send to 2 devices", sendToLabel(devices, devices.take(2)))
        assertEquals("Send to all 3 devices", sendToLabel(devices, devices))
        assertEquals(setOf("a", "b", "c"), toggleAllDevices(devices, setOf("b")))
        assertEquals(emptySet<String>(), toggleAllDevices(devices, setOf("a", "b", "c")))
    }

    @Test
    fun severalAndAllCanBeTicked() = withSheet(listOf(peer("a"), peer("b"), peer("c"))) {
        compose.onNodeWithTag("send_to_btn").assertIsNotEnabled()
        compose.onNodeWithTag("send_to_a").performClick()
        compose.onNodeWithTag("send_to_c").performClick()
        compose.onNodeWithTag("send_to_all").assertIsOff()
        compose.onNodeWithTag("send_to_btn").performClick()
        assertEquals(listOf("a", "c"), sentTo)
        compose.onNodeWithTag("send_to_all").performClick()
        compose.onNodeWithTag("send_to_b").assertIsOn()
        compose.onNodeWithTag("send_to_btn").performClick()
        assertEquals(listOf("a", "b", "c"), sentTo)
    }

    @Test
    fun theOnlyDeviceIsTickedButOneThatReplacesItIsNot() = withSheet(listOf(peer("a"))) {
        compose.onNodeWithTag("send_to_a").assertIsOn()
        compose.onNodeWithTag("send_to_btn").assertIsEnabled()
        nearby = listOf(peer("b"))
        compose.waitForIdle()
        compose.onNodeWithTag("send_to_b").assertIsOff()
        compose.onNodeWithTag("send_to_btn").assertIsNotEnabled()
    }

    @Test
    fun choosingFilesPutsTheBarInPlaceOfTheDock() = show({ bridge ->
        // Tall enough for the whole page, so the file does not have to be scrolled to.
        NexSendComposeRoot(
            state = ScreenGalleryFixtures.rich,
            bridge = bridge,
            currentTab = FiveScreenTab.FILES,
            searchQuery = "",
            onSelectTab = {},
            onSearchQueryChange = {},
            onPickFiles = {},
            onPickFolder = {},
            onPickPhotos = {},
            onPickVideos = {},
            onPickAudio = {},
            onPickDocuments = {},
            onPickArchives = {},
            onPickFilesForVault = {},
            onPasteClipboard = {},
            onPickCustomDownloadFolder = {},
            onStopServiceAndExit = {},
        )
    }) {
        val dockTab = "Connect"
        compose.onNodeWithTag("selection_count").assertDoesNotExist()
        compose.onNodeWithText(dockTab).assertExists()

        compose.onAllNodesWithText(ScreenGalleryFixtures.rich.recentFiles.first().name).onFirst().performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("selection_count").assertTextContains("1 selected")
        compose.onNodeWithText(dockTab).assertDoesNotExist()

        compose.onNodeWithContentDescription("Select all").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Select none").performClick()
        compose.waitForIdle()
        // The page keeps on choosing when nothing is ticked, but there is nothing to send.
        compose.onNodeWithTag("selection_count").assertTextContains("Choose files")
        compose.onNodeWithContentDescription("Select all").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("selection_Send").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("send_to_all").assertExists()
        compose.onAllNodesWithContentDescription("Close sheet").onLast().performClick()
        compose.waitForIdle()
        // Closing the choice of devices keeps the files chosen.
        compose.onNodeWithTag("send_to_all").assertDoesNotExist()
        compose.onNodeWithContentDescription("Stop selecting").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("selection_count").assertDoesNotExist()
        compose.onNodeWithText(dockTab).assertExists()
    }

    private object NoHardware : AndroidPlatformHardwareCallbacks {
        override fun setMulticastLock(enabled: Boolean) = Unit
        override fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray) = Unit
        override fun startLocalHotspot(): Triple<String, String, String> = Triple("", "", "")
        override fun stopLocalHotspot() = Unit
        override fun queryAvailableStorageBytes(path: String): Long = 0L
    }
}
