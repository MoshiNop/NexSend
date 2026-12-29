package app.nexsend

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.nexsend.ui.art.ArrivalScene
import app.nexsend.ui.art.DevicePair
import app.nexsend.ui.art.FilePile
import app.nexsend.ui.art.LandscapeBanner
import app.nexsend.ui.art.LocalScenery
import app.nexsend.ui.art.LocalSceneryPage
import app.nexsend.ui.art.PageScenery
import app.nexsend.ui.art.PaperObject
import app.nexsend.ui.art.PaperObjectBanner
import app.nexsend.ui.art.SceneClock
import app.nexsend.ui.art.SceneryHost
import app.nexsend.ui.art.SceneryPage
import app.nexsend.ui.art.WebLinkFlight
import app.nexsend.ui.art.rememberSceneClock
import app.nexsend.ui.art.rememberSceneryListState
import app.nexsend.ui.soft.SoftNearbyArea
import app.nexsend.ui.soft.SoftProgressDial
import app.nexsend.ui.soft.SoftScreenTitle
import app.nexsend.ui.theme.LocalSoftMotion
import app.nexsend.ui.theme.NexSendTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What moves all the time must not cost a frame its time: from one frame to the next only layers
 * move and small pictures are drawn. Nothing is composed or laid out again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w412dp-h800dp-320dpi")
class SceneMotionTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private lateinit var clock: SceneClock
    private var layouts = 0

    @Before
    fun addHostActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).addOrUpdateActivity(
            ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = app.packageName
                theme = R.style.Theme_NexSend
                applicationInfo = app.applicationInfo
            },
        )
    }

    private fun Modifier.countLayouts() = layout { measurable, constraints ->
        layouts++
        val placed = measurable.measure(constraints)
        layout(placed.width, placed.height) { placed.place(0, 0) }
    }

    @Composable
    private fun EverythingThatMoves(reduceMotion: Boolean) {
        NexSendTheme(themeMode = "light", systemDark = false) {
            CompositionLocalProvider(LocalSoftMotion provides LocalSoftMotion.current.copy(reduced = reduceMotion)) {
            val host = remember { SceneryHost() }
            clock = rememberSceneClock()
            Box(Modifier.fillMaxSize()) {
                PageScenery(host, SceneryPage.Home)
                CompositionLocalProvider(LocalScenery provides host, LocalSceneryPage provides SceneryPage.Home) {
                    LazyColumn(state = rememberSceneryListState()) {
                        item { SoftScreenTitle("Share", muted = "anything.") }
                        item {
                            Column(Modifier.countLayouts()) {
                                FilePile(clock = clock, size = 46.dp)
                                DevicePair(clock = clock, size = 66.dp)
                                SoftProgressDial(progress = 0.4f) {}
                                WebLinkFlight(live = true, name = "Pixel")
                                LandscapeBanner()
                                ArrivalScene(Modifier.fillMaxWidth().height(160.dp))
                                PaperObject.entries.forEach { PaperObjectBanner(it) }
                            }
                        }
                    }
                }
            }
            }
        }
    }

    /** Every composable that runs, by the name the compiler gives it. */
    private val composed = mutableListOf<String>()

    @OptIn(InternalComposeTracingApi::class)
    private fun countCompositions() = Composer.setTracer(
        object : CompositionTracer {
            override fun isTraceInProgress() = true
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                composed += info
            }
            override fun traceEventEnd() = Unit
        },
    )

    @After
    @OptIn(InternalComposeTracingApi::class)
    fun stopCounting() = Composer.setTracer(
        object : CompositionTracer {
            override fun isTraceInProgress() = false
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) = Unit
            override fun traceEventEnd() = Unit
        },
    )

    private fun run(reduceMotion: Boolean, check: () -> Unit) {
        // Endless motion runs in a test only while the test moves the clock by itself.
        compose.mainClock.autoAdvance = false
        countCompositions()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { EverythingThatMoves(reduceMotion) } }
            // Entrances are over after three seconds.
            compose.mainClock.advanceTimeBy(3_000)
            check()
        }
    }

    @Test
    fun movingPicturesAreNeitherComposedNorLaidOutAgain() = run(reduceMotion = false) {
        assertTrue("compositions are counted", composed.size > 50)
        composed.clear()
        val layoutsBefore = layouts
        val secondsBefore = clock.seconds
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue("the scene moves", clock.seconds > secondsBefore + 1f)
        assertEquals("compositions while the scene moves", emptyList<String>(), composed.distinct())
        assertEquals("layouts while the scene moves", layoutsBefore, layouts)
    }

    /** The app goes on looking after a device has been found, and the radar must show that. */
    @Test
    fun radarKeepsTurningWhenDevicesAreFound() {
        for (found in listOf(emptyList(), ScreenGalleryFixtures.rich.nearbyPeers)) {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity {
                    it.setContent {
                        NexSendTheme(themeMode = "light", systemDark = false) {
                            SoftNearbyArea(peers = found, selectedPeerId = null, onPeerTap = {})
                        }
                    }
                }
                compose.onNodeWithTag("radar_sweep", useUnmergedTree = true).assertExists()
            }
        }
    }

    @Test
    fun reducedMotionStopsTheScene() = run(reduceMotion = true) {
        val before = clock.seconds
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(before, clock.seconds, 0f)
        assertEquals(0f, clock.swing(3f), 0f)
    }
}
