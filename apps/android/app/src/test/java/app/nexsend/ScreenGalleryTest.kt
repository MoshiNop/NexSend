package app.nexsend

import app.nexsend.ui.components.LucideIcons
import app.nexsend.ui.components.SelectionAction
import app.nexsend.ui.components.SelectionBar
import app.nexsend.ui.components.PageBar
import app.nexsend.ui.components.FloatingPageBar
import app.nexsend.ui.components.SendToSheet
import android.app.Application
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.nexsend.bridge.AndroidPlatformHardwareCallbacks
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.NexSendComposeRoot
import app.nexsend.ui.sheets.AddManualPeerSheet
import app.nexsend.ui.sheets.AppInfoDialog
import app.nexsend.ui.sheets.AppsPickerSheet
import app.nexsend.ui.sheets.CameraQrScannerSheet
import app.nexsend.ui.sheets.GlobalSearchSheet
import app.nexsend.ui.sheets.GroupRoomSheet
import app.nexsend.ui.sheets.HotspotAndBluetoothSheet
import app.nexsend.ui.sheets.LanConfigSheet
import app.nexsend.ui.sheets.PairDropSettingsDialog
import app.nexsend.ui.sheets.QuickShareCodeDialog
import app.nexsend.ui.sheets.PeerTrustDialog
import app.nexsend.ui.sheets.PhoneCloneSheet
import app.nexsend.ui.sheets.ProfileSheet
import app.nexsend.ui.sheets.ReceiveRadarSheet
import app.nexsend.ui.sheets.SafeVaultSheet
import app.nexsend.ui.sheets.SendPickerSheet
import app.nexsend.ui.sheets.TrashRestoreSheet
import app.nexsend.ui.theme.LocalSoftWindowLayout
import app.nexsend.ui.theme.NexSendTheme
import app.nexsend.ui.theme.resolveSoftWindowLayout
import app.nexsend.ui.viewmodel.FiveScreenTab
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders the Compose screens, sheets and dialogs on the JVM and checks their text for overflow.
 * No emulator or device is used.
 *
 * Output, in `app/build/gallery/` (replaced on every run):
 * - `<name>_<width>_<theme>_<fontscale>[_<variant>][_pN].png`: one image per viewport. `_p2`,
 *   `_p3`... are the same screen scrolled further down.
 * - `overflow_report.txt`: every text node that is cut, clipped, ellipsized or overlapping.
 * - `index.html`: all images on one page.
 *
 * What is rendered:
 * - The six screens go through the real [NexSendComposeRoot], so header and bottom bar are the
 *   app's own. The bridge is a real [NexSendAndroidBridge] that was closed right after creation:
 *   `libnexsend_ffi.so` cannot load on the JVM, so the bridge never has a core behind it. Every
 *   capture is driven by a hand-written [AndroidUiState] from [ScreenGalleryFixtures].
 * - Sheets and dialogs that the root opens from a private flag are rendered on their own, on top
 *   of the Home screen. Dialogs that the root opens from state go through the root.
 *
 * Switches (Gradle `-P...`, passed on as system properties by `app/build.gradle.kts`):
 * - `-Pgallery=home,sheet-send` names or name prefixes; also `screens`, `sheets`, `dialogs`, `all`
 * - `-Pgallery.matrix=default|full|smoke`
 * - `-Pgallery.width=320,360,412` `-Pgallery.theme=light,dark` `-Pgallery.font=1.0,1.3`
 * - `-Pgallery.variant=rich,empty` keeps only these variants
 * - `-Pgallery.skin=mist` `-Pgallery.accent=azure` render in that surface palette and accent
 * - `-Pgallery.height=800` `-Pgallery.density=2.0` `-Pgallery.pages=6` `-Pgallery.settleMs=1500`
 *
 * The report is information, not an assertion. The test fails only when a capture throws.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ScreenGalleryTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    // ---------------------------------------------------------------------------------------
    // What to capture
    // ---------------------------------------------------------------------------------------

    private class Variant(val name: String, val state: AndroidUiState)

    private class Spec(
        val name: String,
        val group: String,
        /** True when the subject is a sheet or dialog window; only those windows are analysed. */
        val overlay: Boolean,
        val variants: List<Variant>,
        val content: @Composable (state: AndroidUiState, bridge: NexSendAndroidBridge, variant: String) -> Unit,
    )

    private data class Device(
        val widthDp: Int,
        val dark: Boolean,
        val fontScale: Float,
    ) {
        val themeName: String get() = if (dark) "dark" else "light"
        val fontName: String get() = String.format(Locale.US, "%.1f", fontScale)
    }

    private val rich = ScreenGalleryFixtures.rich
    private val empty = ScreenGalleryFixtures.empty

    private fun screen(name: String, tab: FiveScreenTab) = Spec(
        name = name,
        group = "screens",
        overlay = false,
        variants = listOf(Variant("rich", rich), Variant("empty", empty)),
    ) { state, bridge, _ -> AppRoot(state, bridge, tab) }

    private fun sheet(
        name: String,
        variants: List<Variant> = listOf(Variant("", rich)),
        group: String = "sheets",
        content: @Composable (state: AndroidUiState, bridge: NexSendAndroidBridge, variant: String) -> Unit,
    ) = Spec(name, group, overlay = true, variants = variants) { state, bridge, variant ->
        OverHome(state, bridge) { content(state, bridge, variant) }
    }

    /** A dialog that [NexSendComposeRoot] itself shows when the state asks for it. */
    private fun stateDialog(name: String, state: AndroidUiState) = Spec(
        name = name,
        group = "dialogs",
        overlay = true,
        variants = listOf(Variant("", state)),
    ) { s, bridge, _ -> AppRoot(s, bridge, FiveScreenTab.HOME) }

    private fun allSpecs(): List<Spec> = listOf(
        screen("home", FiveScreenTab.HOME),
        Spec(
            name = "home-list",
            group = "screens",
            overlay = false,
            variants = listOf(Variant("rich", rich), Variant("empty", empty)),
        ) { state, bridge, _ ->
            val context = androidx.compose.ui.platform.LocalContext.current
            androidx.compose.runtime.DisposableEffect(Unit) {
                app.nexsend.ui.theme.SoftNearbyView.setAsList(context, true)
                onDispose { app.nexsend.ui.theme.SoftNearbyView.setAsList(context, false) }
            }
            AppRoot(state, bridge, FiveScreenTab.HOME)
        },
        screen("files", FiveScreenTab.FILES),
        // The bar for chosen files, over the page as it is while files are chosen.
        Spec("files-chosen", "screens", overlay = false, variants = listOf(Variant("", rich.copy(stagedItems = emptyList())))) { state, bridge, _ ->
            OverHome(state, bridge) {
                Box(Modifier.fillMaxSize()) {
                    FloatingPageBar(visible = true, bar = remember { PageBar(replacesDock = true) }) {
                        SelectionBar(
                            count = 3,
                            totalBytes = 196_000_000,
                            allChosen = false,
                            onToggleAll = {},
                            onClose = {},
                            actions = listOf(
                                SelectionAction("Send", LucideIcons.Send, SelectionAction.Tone.Main) {},
                                SelectionAction("Share", LucideIcons.Share2) {},
                                SelectionAction("To vault", LucideIcons.Lock) {},
                                SelectionAction("Delete", LucideIcons.Trash2, SelectionAction.Tone.Danger) {},
                            ),
                        )
                    }
                }
            }
        },
        screen("transfer", FiveScreenTab.TRANSFER),
        // Waiting for a Quick Share device to accept: the code takes the place of the speed.
        Spec(
            name = "transfer-code",
            group = "screens",
            overlay = false,
            variants = listOf(
                Variant(
                    "",
                    rich.copy(
                        activeTransfers = rich.activeTransfers.take(1).map {
                            it.copy(bytesTransferred = 0, percentComplete = 0f, codeToCompare = "4821")
                        },
                    ),
                ),
            ),
        ) { state, bridge, _ -> AppRoot(state, bridge, FiveScreenTab.TRANSFER) },
        // With nothing in progress the Transfer page shows the last transfers.
        Spec(
            name = "transfer-history",
            group = "screens",
            overlay = false,
            variants = listOf(Variant("rich", rich.copy(activeTransfers = emptyList(), stagedItems = emptyList()))),
        ) { state, bridge, _ -> AppRoot(state, bridge, FiveScreenTab.TRANSFER) },
        // A transfer that has just finished: the ring is full and the sun carries the check mark.
        Spec(
            name = "transfer-done",
            group = "screens",
            overlay = false,
            variants = listOf(Variant("", rich.copy(activeTransfers = rich.activeTransfers.filter { it.isTerminal }))),
        ) { state, bridge, _ -> AppRoot(state, bridge, FiveScreenTab.TRANSFER) },
        // One that failed: it can be sent again or taken off the page.
        Spec(
            name = "transfer-failed",
            group = "screens",
            overlay = false,
            variants = listOf(
                Variant(
                    "",
                    rich.copy(
                        activeTransfers = rich.activeTransfers.take(1).map {
                            it.copy(isTerminal = true, statusLabel = "Failed: The other device left the network", etaSeconds = null)
                        },
                        retryableTransferIds = rich.activeTransfers.map { it.transferId }.toSet(),
                    ),
                ),
            ),
        ) { state, bridge, _ -> AppRoot(state, bridge, FiveScreenTab.TRANSFER) },
        // The landscape of every theme.
        Spec(
            name = "scenery",
            group = "screens",
            overlay = false,
            variants = app.nexsend.ui.theme.SoftSkin.entries.map { Variant(it.id, rich.copy(uiSkin = it.id)) },
        ) { state, bridge, _ -> AppRoot(state, bridge, FiveScreenTab.HOME) },
        screen("connect", FiveScreenTab.CONNECT),
        screen("settings", FiveScreenTab.SETTINGS),
        screen("network", FiveScreenTab.NETWORK),
        Spec(
            name = "banner",
            group = "screens",
            overlay = false,
            variants = listOf(
                Variant(
                    "toast",
                    rich.copy(statusToast = "Sent 5 files to ${ScreenGalleryFixtures.LONG_PEER_NAME} · 3.4 GB in 1 min 32 s"),
                ),
                Variant(
                    "native-error",
                    empty.copy(
                        nativeLibraryLoaded = false,
                        nativeLoadError = "Native engine (libnexsend_ffi.so) could not be loaded on this device ABI " +
                            "(dlopen failed: library \"libnexsend_ffi.so\" not found).",
                    ),
                ),
            ),
        ) { state, bridge, _ -> AppRoot(state, bridge, FiveScreenTab.HOME) },

        sheet(
            "sheet-send",
            variants = listOf(Variant("", rich.copy(pendingTargetPeer = null)), Variant("target", rich)),
        ) { state, _, _ ->
            SendPickerSheet(
                targetPeerName = state.pendingTargetPeer?.displayName,
                onPickFiles = {},
                onPickFolder = {},
                onPickPhotos = {},
                onPickVideos = {},
                onPasteClipboard = {},
                onSendTextNote = {},
                onDismiss = {},
            )
        },
        sheet(
            "sheet-to",
            variants = listOf(
                Variant("several", rich),
                Variant("one", rich.copy(nearbyPeers = rich.nearbyPeers.take(1))),
                Variant("none", rich.copy(nearbyPeers = emptyList())),
            ),
        ) { state, _, _ ->
            SendToSheet(
                nearby = state.nearbyPeers,
                fileCount = 3,
                totalBytes = 196_000_000,
                onSend = {},
                onWebLink = {},
                onPairWithQr = {},
                onDismiss = {},
            )
        },
        sheet("sheet-receive") { state, bridge, _ ->
            ReceiveRadarSheet(state = state, bridge = bridge, onDismiss = {})
        },
        sheet(
            "sheet-hotspot",
            variants = listOf(Variant("on", rich), Variant("off", empty)),
        ) { state, bridge, _ ->
            HotspotAndBluetoothSheet(state = state, bridge = bridge, onDismiss = {})
        },
        sheet(
            "sheet-vault",
            variants = listOf(
                Variant("unlocked", rich),
                Variant("locked", rich.copy(vaultUnlocked = false)),
                Variant("setup", empty),
            ),
        ) { state, bridge, _ ->
            SafeVaultSheet(state = state, bridge = bridge, onPickFilesForVault = {}, onDismiss = {})
        },
        sheet(
            "sheet-trash",
            variants = listOf(Variant("", rich), Variant("empty", empty)),
        ) { state, bridge, _ ->
            TrashRestoreSheet(state = state, bridge = bridge, onDismiss = {})
        },
        sheet("sheet-apps") { state, bridge, _ ->
            AppsPickerSheet(state = state, bridge = bridge, onStagedApp = {}, onDismiss = {})
        },
        sheet("sheet-clone", variants = listOf(Variant("ask", rich), Variant("choices", rich))) { state, bridge, variant ->
            val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as android.app.Application
            androidx.compose.runtime.remember {
                val media = arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO)
                shadowOf(app).run { if (variant == "ask") denyPermissions(*media) else grantPermissions(*media) }
                true
            }
            PhoneCloneSheet(state = state, bridge = bridge, onBundleCreated = {}, onDismiss = {})
        },
        sheet("sheet-lan") { state, bridge, _ ->
            LanConfigSheet(state = state, bridge = bridge, onDismiss = {})
        },
        sheet(
            "sheet-room",
            variants = listOf(Variant("active", rich), Variant("none", empty)),
        ) { state, bridge, _ ->
            GroupRoomSheet(state = state, bridge = bridge, onDismiss = {})
        },
        sheet("sheet-profile") { state, bridge, _ ->
            ProfileSheet(state = state, bridge = bridge, onDismiss = {})
        },
        sheet("sheet-search") { state, bridge, _ ->
            GlobalSearchSheet(state = state, bridge = bridge, onStagedFromSearch = {}, onDismiss = {})
        },
        sheet("sheet-manual-peer") { state, bridge, _ ->
            AddManualPeerSheet(state = state, bridge = bridge, onDismiss = {})
        },
        sheet(
            "sheet-qr",
            variants = listOf(Variant("my-code", rich), Variant("scan", rich)),
        ) { state, _, variant ->
            CameraQrScannerSheet(
                localQrPayload = "nexsend://pair?ip=192.168.1.100&port=53319&id=${state.deviceId}&pk=${state.publicKeyHex}" +
                    "&name=Pixel%208%20Pro&code=${state.browserShareCode}",
                localShortCode = state.browserShareCode,
                localAlias = state.alias,
                // Tab 0 is the camera scanner, tab 1 shows this device's own code.
                initialTab = if (variant == "my-code") 1 else 0,
                onScannedPayload = {},
                onManualCodeConnect = { null },
                onCopyCode = {},
                onDismiss = {},
            )
        },
        sheet("dialog-app-info", group = "dialogs") { state, bridge, _ ->
            AppInfoDialog(state = state, bridge = bridge, onEditDeviceProfile = {}, onDismiss = {})
        },
        sheet(
            "dialog-pairdrop",
            group = "dialogs",
            variants = listOf(
                Variant("connected", rich),
                Variant(
                    "error",
                    empty.copy(pairDropLastError = "Could not reach https://pairdrop.net: connection timed out after 10 s"),
                ),
            ),
        ) { state, bridge, _ ->
            PairDropSettingsDialog(state = state, bridge = bridge, onDismiss = {})
        },
        sheet("dialog-quickshare", group = "dialogs") { _, _, _ ->
            QuickShareCodeDialog(
                qrUrl = "https://quickshare.google/qrcode#key=AAACLgkCAQYFBAMCAQ8ODQwLCgkIBwYFBAMCAQAAAAA",
                onNewCode = {},
                onDismiss = {},
            )
        },
        sheet("dialog-clear-devices", group = "dialogs") { state, _, _ ->
            app.nexsend.ui.sheets.ClearDevicesSheet(
                devices = state.trustedDevices.filter { it.trustLevel != "MyDevice" } +
                    state.trustedDevices.first().copy(deviceId = "seen", trustLevel = "Unknown", isFavorite = false),
                onClear = {},
                onDismiss = {},
            )
        },
        sheet("dialog-peer-trust", group = "dialogs") { state, _, _ ->
            val peer = state.nearbyPeers.first()
            PeerTrustDialog(
                deviceId = peer.deviceId,
                displayName = peer.displayName,
                platform = peer.platform,
                trustLevel = peer.trustLevel,
                onSetTrust = {},
                onForget = {},
                onDismiss = {},
            )
        },

        stateDialog(
            "dialog-incoming",
            rich.copy(
                incomingPrompts = listOf(ScreenGalleryFixtures.incomingPrompt),
                sasPrompts = listOf(ScreenGalleryFixtures.sasPrompt),
            ),
        ),
        stateDialog("dialog-sas", rich.copy(sasPrompts = listOf(ScreenGalleryFixtures.sasPrompt))),
        stateDialog(
            "dialog-localsend-pin",
            rich.copy(localSendPinPrompts = listOf(ScreenGalleryFixtures.localSendPinPrompt)),
        ),
        stateDialog(
            "dialog-visitor",
            rich.copy(browserVisitorApprovals = listOf(ScreenGalleryFixtures.visitorApproval)),
        ),
        stateDialog(
            "dialog-upload",
            rich.copy(browserUploadApprovals = listOf(ScreenGalleryFixtures.uploadApproval)),
        ),
        stateDialog("dialog-text", rich.copy(incomingTextAlert = ScreenGalleryFixtures.incomingText)),
    )

    // ---------------------------------------------------------------------------------------
    // Hosts
    // ---------------------------------------------------------------------------------------

    @Composable
    private fun AppRoot(state: AndroidUiState, bridge: NexSendAndroidBridge, tab: FiveScreenTab) {
        NexSendComposeRoot(
            state = state,
            bridge = bridge,
            currentTab = tab,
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
    }

    /**
     * Shows [overlay] above the Home screen. The theme and window-layout locals are set up the
     * way [NexSendComposeRoot] sets them up for the sheets it opens itself.
     */
    @Composable
    private fun OverHome(
        state: AndroidUiState,
        bridge: NexSendAndroidBridge,
        overlay: @Composable () -> Unit,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AppRoot(state, bridge, FiveScreenTab.HOME)
            NexSendTheme(
                themeMode = state.themeMode,
                systemDark = isSystemInDarkTheme(),
                skin = state.uiSkin,
                accent = state.uiAccent,
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val windowLayout = remember(maxWidth, maxHeight) {
                        resolveSoftWindowLayout(maxWidth = maxWidth, maxHeight = maxHeight)
                    }
                    CompositionLocalProvider(LocalSoftWindowLayout provides windowLayout) {
                        overlay()
                    }
                }
            }
        }
    }

    private object NoHardware : AndroidPlatformHardwareCallbacks {
        override fun setMulticastLock(enabled: Boolean) = Unit
        override fun setBleDiscovery(enabled: Boolean, payloadBytes: ByteArray) = Unit
        override fun startLocalHotspot(): Triple<String, String, String> = Triple("", "", "")
        override fun stopLocalHotspot() = Unit
        override fun queryAvailableStorageBytes(path: String): Long = 0L
    }

    // ---------------------------------------------------------------------------------------
    // Run configuration
    // ---------------------------------------------------------------------------------------

    /** `-Pgallery.skin=` and `-Pgallery.accent=` render every capture in that palette and accent. */
    private fun withAppearance(state: AndroidUiState): AndroidUiState = state.copy(
        uiSkin = prop("gallery.skin") ?: state.uiSkin,
        uiAccent = prop("gallery.accent") ?: state.uiAccent,
    )

    private fun prop(name: String): String? = System.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }

    private fun listProp(name: String): List<String>? =
        prop(name)?.split(',')?.map { it.trim().lowercase(Locale.US) }?.filter { it.isNotEmpty() }

    private val heightDp: Int = prop("gallery.height")?.toIntOrNull() ?: 800
    private val density: Float = prop("gallery.density")?.toFloatOrNull() ?: 2.0f
    private val maxPages: Int = prop("gallery.pages")?.toIntOrNull()?.coerceAtLeast(1) ?: 6
    private val settleMs: Long = prop("gallery.settleMs")?.toLongOrNull() ?: 1500L

    private class Job(val spec: Spec, val variant: Variant, val device: Device)

    private fun plan(): List<Job> {
        val matrix = prop("gallery.matrix")?.lowercase(Locale.US) ?: "default"
        val filter = listProp("gallery")
        val widths = listProp("gallery.width")?.mapNotNull { it.toIntOrNull() }
        val themes = listProp("gallery.theme")
        val fonts = listProp("gallery.font")?.mapNotNull { it.toFloatOrNull() }
        val variantFilter = listProp("gallery.variant")
        val full = matrix == "full"

        val specs = allSpecs().filter { spec ->
            when {
                filter == null -> matrix != "smoke" || spec.name == "home"
                else -> filter.any { token ->
                    token == "all" || token == spec.group || spec.name == token || spec.name.startsWith(token)
                }
            }
        }

        val base = Device(widthDp = 360, dark = false, fontScale = 1.0f)
        val devices: List<Device> = when {
            widths != null || themes != null || fonts != null || full -> {
                val ws = widths ?: if (full) listOf(320, 360, 412) else listOf(base.widthDp)
                val ts = themes ?: if (full) listOf("light", "dark") else listOf("light")
                val fs = fonts ?: if (full) listOf(1.0f, 1.3f) else listOf(base.fontScale)
                ws.flatMap { w -> ts.flatMap { t -> fs.map { f -> Device(w, t == "dark", f) } } }
            }
            matrix == "smoke" -> listOf(base)
            else -> listOf(base, base.copy(dark = true), Device(widthDp = 320, dark = false, fontScale = 1.3f))
        }

        val jobs = mutableListOf<Job>()
        for (spec in specs) {
            for ((deviceIndex, device) in devices.withIndex()) {
                for ((variantIndex, variant) in spec.variants.withIndex()) {
                    val wanted = when {
                        variantFilter != null -> variant.name.lowercase(Locale.US) in variantFilter
                        full -> true
                        matrix == "smoke" -> variantIndex == 0
                        // Default: the first variant everywhere, the others on the first device only.
                        else -> variantIndex == 0 || deviceIndex == 0
                    }
                    if (wanted) jobs += Job(spec, variant, device)
                }
            }
        }
        return jobs
    }

    // ---------------------------------------------------------------------------------------
    // Findings
    // ---------------------------------------------------------------------------------------

    private enum class Issue(val severity: Int, val meaning: String) {
        CUT_HEIGHT(1, "text is taller than its box; the lower part is not drawn"),
        CUT_WIDTH(1, "text is wider than its box and is clipped without an ellipsis"),
        CLIPPED(1, "an ancestor that is not a scroll container cuts part of the text box off"),
        OUTSIDE_WINDOW(1, "text box extends past the window edge and is not in a scroll container"),
        ZERO_SIZE(1, "text node has text but no size"),
        OVERLAP_SIBLING(1, "two texts with the same parent are drawn over each other"),
        OVERLAP(1, "two texts in the same layer are drawn over each other"),
        LINES_DROPPED(2, "more lines than maxLines; the rest is dropped without an ellipsis"),
        HIDDEN(2, "an ancestor that is not a scroll container hides the whole text box"),
        ELLIPSIS(3, "text ends in an ellipsis"),
    }

    private class Finding(
        val issue: Issue,
        val text: String,
        val detail: String,
        val page: Int,
    )

    private class CaptureResult(
        val name: String,
        val group: String,
        val files: MutableList<String> = mutableListOf(),
        val findings: LinkedHashMap<String, Finding> = LinkedHashMap(),
        var textNodes: Int = 0,
        var error: Throwable? = null,
        var millis: Long = 0L,
    )

    private fun shorten(text: String): String {
        val flat = text.replace('\n', ' ').replace('\r', ' ')
        return if (flat.length > 60) flat.take(59) + "…" else flat
    }

    private fun dp(px: Float): String = String.format(Locale.US, "%.1f", px / density)

    private fun rectDp(r: Rect, origin: Offset = Offset.Zero): String =
        "[${dp(r.left + origin.x)},${dp(r.top + origin.y)} → ${dp(r.right + origin.x)},${dp(r.bottom + origin.y)}]dp"

    private class TextNode(
        val node: SemanticsNode,
        val text: String,
        val layout: TextLayoutResult?,
        val unclipped: Rect,
        val visible: Rect,
        val inScroll: Boolean,
        /** Where the glyph lines are, in root coordinates, cut to the visible part. */
        val ink: Rect?,
    )

    private fun hasScroll(node: SemanticsNode): Boolean =
        node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null ||
            node.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null

    private fun isPlaced(node: SemanticsNode): Boolean {
        var info: LayoutInfo? = node.layoutInfo
        while (info != null) {
            if (!info.isPlaced) return false
            info = info.parentInfo
        }
        return true
    }

    private fun walk(node: SemanticsNode, visit: (SemanticsNode) -> Unit) {
        visit(node)
        node.children.forEach { walk(it, visit) }
    }

    private fun intersect(a: Rect, b: Rect): Rect {
        val r = Rect(max(a.left, b.left), max(a.top, b.top), min(a.right, b.right), min(a.bottom, b.bottom))
        return if (r.width <= 0f || r.height <= 0f) Rect.Zero else r
    }

    /** Looks at every text node below [root] and adds what is wrong with it to [result]. */
    private fun analyseRoot(root: SemanticsNode, page: Int, result: CaptureResult) {
        val rootView = (root.root as? ViewRootForTest)?.view
        val origin = rootView?.let {
            val loc = IntArray(2)
            it.getLocationOnScreen(loc)
            Offset(loc[0].toFloat(), loc[1].toFloat())
        } ?: Offset.Zero
        val rootRect = Rect(0f, 0f, root.size.width.toFloat(), root.size.height.toFloat())
        val px = 1f
        val textNodes = mutableListOf<TextNode>()

        fun add(issue: Issue, text: String, sizeKey: String, detail: String) {
            val key = "${issue.name}|$text|$sizeKey"
            if (key !in result.findings) result.findings[key] = Finding(issue, shorten(text), detail, page)
        }

        walk(root) { node ->
            val editable = node.config.getOrNull(SemanticsProperties.EditableText)?.text
            val plain = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
            val text = editable?.takeIf { it.isNotEmpty() } ?: plain ?: return@walk
            if (text.isBlank()) return@walk
            // Lazy lists keep composed items that are not on screen (prefetched or kept for reuse).
            // They have no real position; they are looked at on the page where they are placed.
            if (!isPlaced(node)) return@walk
            result.textNodes++

            val layouts = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            val layout = layouts.firstOrNull()

            val pos = node.positionInRoot
            val unclipped = Rect(pos.x, pos.y, pos.x + node.size.width, pos.y + node.size.height)
            val visible = node.boundsInRoot
            val sizeKey = "${node.size.width}x${node.size.height}"
            val where = "box ${rectDp(unclipped, origin)}"

            var allowed = intersect(unclipped, rootRect)
            var inScroll = false
            var parent = node.parent
            while (parent != null) {
                if (hasScroll(parent)) {
                    inScroll = true
                    allowed = intersect(allowed, parent.boundsInRoot)
                }
                parent = parent.parent
            }

            if (node.size.width == 0 || node.size.height == 0) {
                add(Issue.ZERO_SIZE, text, sizeKey, where)
            } else {
                if (!inScroll && (
                        unclipped.left < rootRect.left - px || unclipped.top < rootRect.top - px ||
                            unclipped.right > rootRect.right + px || unclipped.bottom > rootRect.bottom + px
                        )
                ) {
                    add(Issue.OUTSIDE_WINDOW, text, sizeKey, "$where, window ${rectDp(rootRect, origin)}")
                }
                if (allowed != Rect.Zero) {
                    if (visible.width <= 0f || visible.height <= 0f) {
                        add(Issue.HIDDEN, text, sizeKey, where)
                    } else if (visible.width < allowed.width - px || visible.height < allowed.height - px) {
                        add(
                            Issue.CLIPPED,
                            text,
                            sizeKey,
                            "$where, visible ${rectDp(visible, origin)} " +
                                "(lost ${dp(allowed.width - visible.width)}dp wide, ${dp(allowed.height - visible.height)}dp high)",
                        )
                    }
                }
            }

            var ink: Rect? = null
            if (layout != null) {
                val input = layout.layoutInput
                val paragraph = layout.multiParagraph
                val lines = layout.lineCount
                val style = "font ${String.format(Locale.US, "%.1f", input.style.fontSize.value)}sp, " +
                    "lines $lines, maxLines ${if (input.maxLines == Int.MAX_VALUE) "∞" else input.maxLines.toString()}"
                val ellipsized = (0 until lines).any { layout.isLineEllipsized(it) }
                // TextLayoutResult.didOverflowWidth and hasVisualOverflow are not used: for plain
                // String text the result that semantics hands out is laid out again at the full
                // available width, which makes both true for text that fits. Lines are measured.
                var widestLine = 0f
                for (i in 0 until lines) {
                    widestLine = max(widestLine, paragraph.getLineWidth(i))
                }
                val cutHeight = paragraph.height > node.size.height + px
                // A text field scrolls its own content sideways; a long value in it is not a cut.
                val cutWidth = editable == null && widestLine > node.size.width + px

                if (cutHeight) {
                    add(
                        Issue.CUT_HEIGHT,
                        text,
                        sizeKey,
                        "$where, text needs ${dp(paragraph.height)}dp, box is ${dp(node.size.height.toFloat())}dp high; $style",
                    )
                }
                if (cutWidth && !ellipsized) {
                    add(
                        Issue.CUT_WIDTH,
                        text,
                        sizeKey,
                        "$where, widest line is ${dp(widestLine)}dp, box is ${dp(node.size.width.toFloat())}dp wide; $style",
                    )
                }
                if (ellipsized) {
                    add(Issue.ELLIPSIS, text, sizeKey, "$where; $style")
                } else if (paragraph.didExceedMaxLines && input.overflow != TextOverflow.Visible) {
                    add(Issue.LINES_DROPPED, text, sizeKey, "$where; $style")
                }

                if (lines > 0 && visible.width > 0f && visible.height > 0f) {
                    var left = Float.MAX_VALUE
                    var right = -Float.MAX_VALUE
                    for (i in 0 until lines) {
                        left = min(left, layout.getLineLeft(i))
                        right = max(right, layout.getLineRight(i))
                    }
                    val lineBox = Rect(
                        pos.x + left,
                        pos.y + layout.getLineTop(0),
                        pos.x + right,
                        pos.y + layout.getLineBottom(lines - 1),
                    )
                    ink = intersect(lineBox, visible).takeIf { it != Rect.Zero }
                }
            }
            textNodes += TextNode(node, text, layout, unclipped, visible, inScroll, ink)
        }

        // Texts drawn over each other. A text that scrolls under fixed chrome is not reported.
        val minOverlap = 2f * density
        for (i in textNodes.indices) {
            val a = textNodes[i]
            val inkA = a.ink ?: continue
            for (j in i + 1 until textNodes.size) {
                val b = textNodes[j]
                val inkB = b.ink ?: continue
                val shared = intersect(inkA, inkB)
                if (shared.width < minOverlap || shared.height < minOverlap) continue
                val sibling = a.node.parent?.id == b.node.parent?.id
                if (!sibling && a.inScroll != b.inScroll) continue
                val issue = if (sibling) Issue.OVERLAP_SIBLING else Issue.OVERLAP
                val key = "${issue.name}|${a.text}|${b.text}"
                if (key !in result.findings) {
                    result.findings[key] = Finding(
                        issue,
                        "${shorten(a.text)}\" × \"${shorten(b.text)}",
                        "first ${rectDp(inkA, origin)}, second ${rectDp(inkB, origin)}, " +
                            "shared ${dp(shared.width)}×${dp(shared.height)}dp",
                        page,
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Capture
    // ---------------------------------------------------------------------------------------

    /**
     * Lets entrance animations finish. Time moves in small steps with a layout pass between them,
     * because lazy list items and sheet windows are composed during layout, after the first step;
     * their animations start only then.
     */
    private fun settle(millis: Long) {
        compose.waitForIdle()
        var left = millis
        while (left > 0L) {
            val step = min(left, 100L)
            compose.mainClock.advanceTimeBy(step)
            compose.waitForIdle()
            left -= step
        }
    }

    /**
     * Moves Robolectric's clock up to the JVM's clock.
     *
     * Compose's lazy-list prefetch compares the Choreographer frame time (Robolectric's clock,
     * which starts near zero) with `System.nanoTime()` (the JVM's clock, which Robolectric does
     * not replace inside androidx classes). While the first is behind the second, prefetch sees
     * no time left in the frame and asks for another frame, and Robolectric delivers that frame
     * at once: the first scroll of a LazyColumn never returns. With the clocks level it returns.
     */
    private fun alignRobolectricClock() {
        // Reflection, so that the call is never rewritten to Robolectric's own clock.
        val jvmNanos = System::class.java.getMethod("nanoTime").invoke(null) as Long
        val behind = jvmNanos - SystemClock.uptimeMillis() * 1_000_000L
        if (behind > 0L) ShadowSystemClock.advanceBy(Duration.ofNanos(behind))
    }

    private fun semanticsRoots(): List<SemanticsNode> =
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false)

    private fun hostView(root: SemanticsNode): View? = (root.root as? ViewRootForTest)?.view

    /** The largest vertically scrolling node below [roots] that can still be scrolled by action. */
    private fun mainScroller(roots: List<SemanticsNode>): SemanticsNode? {
        var best: SemanticsNode? = null
        var bestArea = 0f
        for (root in roots) {
            walk(root) { node ->
                if (node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null &&
                    node.config.getOrNull(SemanticsActions.ScrollBy) != null
                ) {
                    val b = node.boundsInRoot
                    val area = b.width * b.height
                    if (area > bestArea) {
                        bestArea = area
                        best = node
                    }
                }
            }
        }
        return best
    }

    private fun runJob(job: Job, outDir: File, options: RoborazziOptions, bridge: NexSendAndroidBridge): CaptureResult {
        val device = job.device
        val baseName = buildString {
            append(job.spec.name).append('_').append(device.widthDp).append('_').append(device.themeName)
            append('_').append(device.fontName)
            if (job.variant.name.isNotEmpty()) append('_').append(job.variant.name)
        }
        val result = CaptureResult(baseName, job.spec.group)
        val started = System.nanoTime()
        try {
            val night = if (device.dark) "night" else "notnight"
            RuntimeEnvironment.setQualifiers(
                "w${device.widthDp}dp-h${heightDp}dp-$night-${(density * 160f).roundToInt()}dpi"
            )
            RuntimeEnvironment.setFontScale(device.fontScale)
            alignRobolectricClock()

            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                var activityDecor: View? = null
                scenario.onActivity { activity ->
                    activityDecor = activity.window.decorView
                    activity.setContent { job.spec.content(withAppearance(job.variant.state), bridge, job.variant.name) }
                }
                settle(settleMs)

                var page = 1
                while (true) {
                    val all = semanticsRoots()
                    val targets = if (job.spec.overlay) {
                        all.filter { hostView(it)?.rootView !== activityDecor }
                    } else {
                        all.filter { hostView(it)?.rootView === activityDecor }
                    }
                    check(targets.isNotEmpty()) {
                        if (job.spec.overlay) "the sheet or dialog window did not open" else "no Compose root in the activity"
                    }

                    val fileName = if (page == 1) "$baseName.png" else "${baseName}_p$page.png"
                    val file = File(outDir, fileName)
                    captureScreenRoboImage(file, options)
                    check(file.isFile && file.length() > 0L) { "no image was written for $fileName" }
                    result.files += fileName
                    targets.forEach { analyseRoot(it, page, result) }

                    if (page >= maxPages) break
                    val scroller = mainScroller(targets) ?: break
                    val range = scroller.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: break
                    val before = range.value()
                    if (before >= range.maxValue() - 0.5f) break
                    val scrollBy = scroller.config.getOrNull(SemanticsActions.ScrollBy)?.action ?: break
                    alignRobolectricClock()
                    scrollBy(0f, scroller.boundsInRoot.height * 0.75f)
                    settle(1000L)
                    // The range reads live scroll state, so it shows whether the scroll moved anything.
                    if (range.value() <= before) break
                    page++
                }
            }
        } catch (t: Throwable) {
            result.error = t
        }
        result.millis = (System.nanoTime() - started) / 1_000_000L
        return result
    }

    @Test
    fun renderGalleryAndOverflowReport() {
        val outPath = System.getProperty("gallery.outputDir")
        assumeTrue("gallery.outputDir is not set (only testDebugUnitTest sets it); gallery skipped", !outPath.isNullOrBlank())
        val outDir = File(outPath!!)
        outDir.mkdirs()
        outDir.listFiles()?.forEach { f ->
            if (f.isFile && (f.extension == "png" || f.name == "overflow_report.txt" || f.name == "index.html")) f.delete()
        }

        val app = ApplicationProvider.getApplicationContext<Application>()
        // The host activity exists only here; nothing is added to the app's manifest.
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

        compose.mainClock.autoAdvance = false
        val options = RoborazziOptions(taskType = RoborazziTaskType.Record)
        val jobs = plan()
        val started = System.currentTimeMillis()
        val results = jobs.map { job -> runJob(job, outDir, options, bridge) }
        val totalMs = System.currentTimeMillis() - started

        writeReport(File(outDir, "overflow_report.txt"), results, totalMs)
        writeIndex(File(outDir, "index.html"), results)

        val failed = results.filter { it.error != null }
        assertTrue(
            "${failed.size} of ${results.size} captures threw; see ${File(outDir, "overflow_report.txt")}. First: " +
                failed.firstOrNull()?.let { "${it.name}: ${it.error}" },
            failed.isEmpty(),
        )
        assertTrue("the gallery selection matched nothing; check -Pgallery", results.isNotEmpty())
    }

    // ---------------------------------------------------------------------------------------
    // Output
    // ---------------------------------------------------------------------------------------

    private fun writeReport(file: File, results: List<CaptureResult>, totalMs: Long) {
        val out = StringBuilder()
        val images = results.sumOf { it.files.size }
        out.appendLine("NexSend screen gallery: text overflow report")
        out.appendLine(
            "Robolectric SDK 35, native graphics. Window ${heightDp}dp high, density $density, " +
                "up to $maxPages pages per capture."
        )
        out.appendLine(
            "${results.size} captures, $images images, ${results.sumOf { it.textNodes }} text nodes looked at, " +
                "${totalMs / 1000}s."
        )
        out.appendLine("Positions are in dp from the top-left of the screen. \"pN\" is the image the text was first seen in.")
        out.appendLine()
        out.appendLine("ISSUE KINDS (severity 1 = likely defect, 2 = check, 3 = usually intended)")
        Issue.entries.forEach { out.appendLine("  ${it.severity}  ${it.name.padEnd(16)} ${it.meaning}") }
        out.appendLine()

        val failed = results.filter { it.error != null }
        if (failed.isNotEmpty()) {
            out.appendLine("CAPTURES THAT THREW (${failed.size}); the first one is the one to look at")
            failed.forEach { r ->
                out.appendLine("  ${r.name}: ${r.error}")
                r.error?.stackTrace?.take(12)?.forEach { out.appendLine("      at $it") }
                var cause = r.error?.cause
                while (cause != null) {
                    out.appendLine("    caused by: $cause")
                    cause.stackTrace.take(8).forEach { out.appendLine("      at $it") }
                    cause = cause.cause
                }
            }
            out.appendLine()
        }

        out.appendLine("TOTALS")
        Issue.entries.forEach { issue ->
            val count = results.sumOf { r -> r.findings.values.count { it.issue == issue } }
            val captures = results.count { r -> r.findings.values.any { it.issue == issue } }
            out.appendLine("  ${issue.name.padEnd(16)} ${count.toString().padStart(5)} in ${captures.toString().padStart(3)} captures")
        }
        out.appendLine()

        out.appendLine("PER CAPTURE (severity 1 / 2 / 3)")
        results.forEach { r ->
            val bySeverity = (1..3).map { s -> r.findings.values.count { it.issue.severity == s } }
            out.appendLine(
                "  ${r.name.padEnd(44)} ${bySeverity[0].toString().padStart(3)} / ${bySeverity[1].toString().padStart(3)} / " +
                    "${bySeverity[2].toString().padStart(3)}   ${r.files.size} image(s), ${r.millis} ms" +
                    if (r.error != null) "   THREW" else ""
            )
        }
        out.appendLine()

        out.appendLine("MOST WIDESPREAD (severity 1 and 2, by number of captures)")
        val grouped = LinkedHashMap<String, MutableList<Pair<String, Finding>>>()
        results.forEach { r ->
            r.findings.values.filter { it.issue.severity <= 2 }.forEach { f ->
                grouped.getOrPut("${f.issue.name}|${f.text}") { mutableListOf() } += r.name to f
            }
        }
        grouped.values
            .sortedWith(compareBy<MutableList<Pair<String, Finding>>> { it.first().second.issue.severity }.thenByDescending { it.size })
            .take(60)
            .forEach { hits ->
                val f = hits.first().second
                val names = hits.map { it.first }.distinct()
                out.appendLine("  ${f.issue.name.padEnd(16)} ×${names.size.toString().padEnd(3)} \"${f.text}\"")
                out.appendLine("      in: ${names.take(6).joinToString(", ")}${if (names.size > 6) ", …" else ""}")
            }
        out.appendLine()

        out.appendLine("DETAILS")
        results.forEach { r ->
            out.appendLine()
            out.appendLine("==== ${r.name}  (${r.files.joinToString(", ")})")
            if (r.error != null) out.appendLine("  THREW: ${r.error}")
            if (r.findings.isEmpty()) {
                out.appendLine("  nothing found in ${r.textNodes} text nodes")
            }
            r.findings.values.sortedWith(compareBy<Finding> { it.issue.severity }.thenBy { it.issue.ordinal }).forEach { f ->
                out.appendLine("  [${f.issue.name}] p${f.page} \"${f.text}\"")
                out.appendLine("      ${f.detail}")
            }
        }
        file.writeText(out.toString(), Charsets.UTF_8)
    }

    private fun writeIndex(file: File, results: List<CaptureResult>) {
        val out = StringBuilder()
        out.append(
            "<!doctype html><html><head><meta charset=\"utf-8\"><title>NexSend screen gallery</title><style>" +
                "body{font-family:system-ui,sans-serif;background:#222;color:#eee;margin:16px}" +
                "h2{margin:28px 0 8px;font-size:16px}" +
                "figure{display:inline-block;margin:0 12px 16px 0;vertical-align:top}" +
                "img{width:270px;display:block;border:1px solid #444}" +
                "figcaption{font-size:11px;max-width:270px;word-break:break-all;margin-top:4px}" +
                "</style></head><body><h1>NexSend screen gallery</h1>" +
                "<p><a href=\"overflow_report.txt\">overflow_report.txt</a></p>"
        )
        results.forEach { r ->
            val severe = r.findings.values.count { it.issue.severity == 1 }
            out.append("<h2>").append(r.name).append(" · ").append(severe).append(" severity-1 finding(s)</h2>")
            r.files.forEach { f ->
                out.append("<figure><a href=\"").append(f).append("\"><img loading=\"lazy\" src=\"").append(f)
                    .append("\"></a><figcaption>").append(f).append("</figcaption></figure>")
            }
        }
        out.append("</body></html>")
        file.writeText(out.toString(), Charsets.UTF_8)
    }
}
