package app.nexsend

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.nexsend.bridge.AndroidPlatformHardwareCallbacks
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.sheets.PhoneCloneSheet
import app.nexsend.ui.theme.NexSendTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Moving to a new phone asks for access before it shows any switch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1600dp")
class PhoneCloneSheetTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun withSheet(allowed: Boolean, check: () -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).addOrUpdateActivity(
            ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = app.packageName
                theme = R.style.Theme_NexSend
                applicationInfo = app.applicationInfo
            }
        )
        if (allowed) shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        val bridge = NexSendAndroidBridge(app, NoHardware)
        bridge.close()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    NexSendTheme(themeMode = "Light", systemDark = false) {
                        PhoneCloneSheet(ScreenGalleryFixtures.rich, bridge, onBundleCreated = {}, onDismiss = {})
                    }
                }
            }
            compose.waitForIdle()
            check()
        }
    }

    @Test
    fun accessComesFirstAndCanBeSkipped() = withSheet(allowed = false) {
        compose.onNodeWithTag("phone_clone_access_btn").assertExists()
        compose.onNodeWithTag("phone_clone_start_btn").assertDoesNotExist()
        compose.onNodeWithContentDescription("Include Photos").assertDoesNotExist()

        compose.onNodeWithTag("phone_clone_skip_btn").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("phone_clone_access_btn").assertDoesNotExist()
        compose.onNodeWithTag("phone_clone_start_btn").assertExists()
        // Without access nothing of the media goes along, whatever the switch was before.
        compose.onNodeWithContentDescription("Include Photos").assertIsOff()
    }

    @Test
    fun withAccessTheSwitchesShowAtOnceAndAnEmptyKindCannotBeTaken() = withSheet(allowed = true) {
        compose.onNodeWithTag("phone_clone_access_btn").assertDoesNotExist()
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithContentDescription("Include Photos").assertIsNotEnabled() }.isSuccess
        }
        compose.onNodeWithContentDescription("Include Photos").assertIsOff()
    }

    private object NoHardware : AndroidPlatformHardwareCallbacks {
        override fun setMulticastLock(enabled: Boolean) = Unit
        override fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray) = Unit
        override fun startLocalHotspot(): Triple<String, String, String> = Triple("", "", "")
        override fun stopLocalHotspot() = Unit
        override fun queryAvailableStorageBytes(path: String): Long = 0L
    }
}
