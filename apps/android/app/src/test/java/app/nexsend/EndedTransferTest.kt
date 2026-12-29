package app.nexsend

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.nexsend.bridge.AndroidPlatformHardwareCallbacks
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.screens.TransferScreen
import app.nexsend.ui.theme.NexSendTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A transfer that has ended never has to stay on the page, also when it could be sent again. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1600dp")
class EndedTransferTest {
    @get:Rule
    val compose = createEmptyComposeRule()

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

    private fun withEnded(status: String, canRetry: Boolean, check: () -> Unit) {
        val transfer = ScreenGalleryFixtures.rich.activeTransfers.first().copy(isTerminal = true, statusLabel = status)
        show({ bridge ->
            TransferScreen(
                state = ScreenGalleryFixtures.rich.copy(
                    activeTransfers = listOf(transfer),
                    retryableTransferIds = if (canRetry) setOf(transfer.transferId) else emptySet(),
                ),
                bridge = bridge,
                contentPadding = PaddingValues(),
                onAddFiles = {},
                onSendToPeer = {},
                onOpenHistoryItem = {},
            )
        }, check)
    }

    @Test
    fun aCancelledTransferCanBeSentAgainOrDismissed() = withEnded("Cancelled", canRetry = true) {
        compose.onNodeWithTag("transfer_cancel_or_dismiss_btn").assertExists()
        compose.onNodeWithText("Dismiss").assertExists()
        compose.onNodeWithTag("transfer_retry_btn").assertExists()
    }

    @Test
    fun aFailedOneTooAndWithoutTheFilesThereIsNoRetry() = withEnded("Failed: Connection lost", canRetry = false) {
        compose.onNodeWithText("Dismiss").assertExists()
        compose.onNodeWithTag("transfer_retry_btn").assertDoesNotExist()
    }

    private object NoHardware : AndroidPlatformHardwareCallbacks {
        override fun setMulticastLock(enabled: Boolean) = Unit
        override fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray) = Unit
        override fun startLocalHotspot(): Triple<String, String, String> = Triple("", "", "")
        override fun stopLocalHotspot() = Unit
        override fun queryAvailableStorageBytes(path: String): Long = 0L
    }
}
