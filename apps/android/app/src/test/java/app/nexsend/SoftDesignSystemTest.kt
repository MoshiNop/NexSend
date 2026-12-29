package app.nexsend

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.nexsend.bridge.DiagnosticFindingUiModel
import app.nexsend.ui.art.DeviceKind
import app.nexsend.ui.art.FileKind
import app.nexsend.ui.art.SceneColors
import app.nexsend.ui.art.deviceKindOf
import app.nexsend.ui.art.fileKindOf
import app.nexsend.ui.art.mix
import app.nexsend.ui.screens.firstProblem
import app.nexsend.ui.soft.QuickTileLabelFit
import app.nexsend.ui.soft.quickTileLabelFit
import app.nexsend.ui.soft.shortenInMiddle
import app.nexsend.ui.theme.AmoledSoftColors
import app.nexsend.ui.theme.DarkSoftColors
import app.nexsend.ui.theme.LightSoftColors
import app.nexsend.ui.theme.SoftAccent
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftSkin
import app.nexsend.ui.theme.SoftWindowWidthClass
import app.nexsend.ui.theme.resolveIsDarkTheme
import app.nexsend.ui.theme.resolveSoftColors
import app.nexsend.ui.theme.resolveSoftWindowLayout
import app.nexsend.ui.theme.softColors
import app.nexsend.ui.viewmodel.FiveScreenTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftDesignSystemTest {

    @Test
    fun quickTileLabelsShareOneSizeAndLineCount() {
        // Every label fits: full size, one line.
        assertEquals(QuickTileLabelFit(1f, 1), quickTileLabelFit(widestLabelPx = 90f, widestWordPx = 60f, availablePx = 100f))
        // The widest label is a little too wide: all labels shrink together and stay on one line.
        val shrunk = quickTileLabelFit(widestLabelPx = 100f, widestWordPx = 60f, availablePx = 90f)
        assertEquals(1, shrunk.lines)
        assertEquals(0.9f, shrunk.scale, 0.001f)
        // Far too wide for one line: all labels take two lines at the size that fits the widest word.
        assertEquals(QuickTileLabelFit(1f, 2), quickTileLabelFit(widestLabelPx = 100f, widestWordPx = 55f, availablePx = 60f))
        val tight = quickTileLabelFit(widestLabelPx = 100f, widestWordPx = 66f, availablePx = 60f)
        assertEquals(2, tight.lines)
        assertEquals(60f / 66f, tight.scale, 0.001f)
        // A long single word shrinks further before it would be broken in two, down to the floor.
        assertEquals(0.8f, quickTileLabelFit(widestLabelPx = 100f, widestWordPx = 75f, availablePx = 60f).scale, 0.001f)
        assertEquals(0.7f, quickTileLabelFit(widestLabelPx = 300f, widestWordPx = 200f, availablePx = 60f).scale, 0.001f)
        assertEquals(QuickTileLabelFit(1f, 1), quickTileLabelFit(widestLabelPx = 0f, widestWordPx = 0f, availablePx = 60f))
    }

    @Test
    fun everyPaletteHasItsOwnWashInLightAndInDark() {
        for (dark in listOf(false, true)) {
            val washes = SoftSkin.entries.map { argb(it.wash(dark)) }
            assertEquals("washes in ${if (dark) "dark" else "light"}", SoftSkin.entries.size, washes.toSet().size)
            // The three tinted palettes lean to their own channel: Paper warm, Mist blue, Sage green.
            val paper = SoftSkin.Paper.wash(dark)
            val mist = SoftSkin.Mist.wash(dark)
            val sage = SoftSkin.Sage.wash(dark)
            val snow = SoftSkin.Snow.wash(dark)
            assertTrue("paper is warm", paper.red > paper.blue + 0.1f)
            assertTrue("mist is blue", mist.blue > mist.red + 0.1f)
            assertTrue("sage is green", sage.green > sage.red + 0.05f && sage.green > sage.blue + 0.1f)
            assertTrue("snow is neutral", snow.red == snow.green && snow.green == snow.blue)
        }
    }

    @Test
    fun paletteSharesTheDesktopClaretTokens() {
        assertEquals(0xFFA3423F, argb(SoftPalette.Claret))
        assertEquals(0xFFE08C82, argb(SoftPalette.ClaretBright))
        assertEquals(argb(SoftPalette.Claret), argb(LightSoftColors.accent))
        assertEquals(argb(SoftPalette.ClaretBright), argb(DarkSoftColors.accent))
        assertEquals(argb(SoftPalette.ClaretBright), argb(AmoledSoftColors.accent))
        // The black block inverts with the theme.
        assertEquals(0xFF0E0E0C, argb(LightSoftColors.inverse))
        assertEquals(0xFFF6F4EE, argb(DarkSoftColors.inverse))
    }

    @Test
    fun themesResolvePaperLightDarkAndAmoledCanvases() {
        assertEquals(0xFFEFECE5, argb(LightSoftColors.canvas))
        assertEquals(0xFFFFFEFB, argb(LightSoftColors.card))
        assertEquals(0xFFE3DFD6, argb(LightSoftColors.muted))
        assertFalse(LightSoftColors.isDark)
        assertFalse(LightSoftColors.isAmoled)

        assertEquals(0xFF0B0B0A, argb(DarkSoftColors.canvas))
        assertEquals(0xFF1D1D1B, argb(DarkSoftColors.card))
        assertTrue(DarkSoftColors.isDark)
        assertFalse(DarkSoftColors.isAmoled)

        assertEquals(0xFF000000, argb(AmoledSoftColors.canvas))
        assertTrue(AmoledSoftColors.isDark)
        assertTrue(AmoledSoftColors.isAmoled)

        assertEquals(LightSoftColors, resolveSoftColors("Light", systemDark = true))
        assertEquals(DarkSoftColors, resolveSoftColors("Dark", systemDark = false))
        assertEquals(AmoledSoftColors, resolveSoftColors("Amoled", systemDark = false))
        assertTrue(resolveIsDarkTheme("Amoled", systemDark = false))
        assertFalse(resolveIsDarkTheme("Light", systemDark = true))
    }

    @Test
    fun appearanceResolvesModePaletteAndAccentFromTheStoredNames() {
        assertEquals(listOf("paper", "mist", "sage", "snow"), SoftSkin.entries.map { it.id })
        assertEquals(
            listOf("claret", "ochre", "pine", "azure", "iris", "mulberry"),
            SoftAccent.entries.map { it.id },
        )

        val mistAzure = resolveSoftColors("Light", systemDark = false, skin = "mist", accent = "azure")
        assertEquals(0xFFE9ECF0, argb(mistAzure.canvas))
        assertEquals(0xFFFFFFFF, argb(mistAzure.card))
        assertEquals(0xFF2C5F8F, argb(mistAzure.accent))
        assertFalse(mistAzure.isDark)

        val sageIrisDark = resolveSoftColors("Dark", systemDark = false, skin = " Sage ", accent = "IRIS")
        assertEquals(0xFF090C09, argb(sageIrisDark.canvas))
        assertEquals(0xFF1A1F1A, argb(sageIrisDark.card))
        assertEquals(0xFFA3A4F2, argb(sageIrisDark.accent))
        assertTrue(sageIrisDark.isDark)
        assertFalse(sageIrisDark.isAmoled)

        // Auto follows the system; the dark Snow palette is pure black.
        val snowAuto = resolveSoftColors("System", systemDark = true, skin = "snow", accent = "pine")
        assertEquals(0xFF000000, argb(snowAuto.canvas))
        assertTrue(snowAuto.isAmoled)
        assertEquals(0xFFEFEFEF, argb(resolveSoftColors("System", systemDark = false, skin = "snow").canvas))
        assertEquals(AmoledSoftColors, resolveSoftColors("Dark", systemDark = false, skin = "snow", accent = "claret"))

        // Names the app does not know fall back to the defaults; so does "dynamic" without system colors.
        assertEquals(LightSoftColors, resolveSoftColors("Light", systemDark = false, skin = "neon", accent = "#ff00ff"))
        assertEquals(LightSoftColors, resolveSoftColors("Light", systemDark = false, skin = null, accent = "dynamic"))
        assertTrue(SoftAccent.isDynamic(" Dynamic "))
        assertFalse(SoftAccent.isDynamic("claret"))

        // The system's own accent replaces the named one, with its own label color.
        val system = resolveSoftColors(
            "Light",
            systemDark = false,
            skin = "paper",
            accent = "dynamic",
            systemAccent = Color(0xFF00639B) to Color.White,
        )
        assertEquals(0xFF00639B, argb(system.accent))
        assertEquals(0xFFFFFFFF, argb(system.onAccent))
        assertEquals(argb(LightSoftColors.canvas), argb(system.canvas))
    }

    @Test
    fun textAndIconsStayReadableOnEverySurfaceInEveryTheme() {
        // Every mode, surface palette and accent the user can pick.
        val everyTheme = listOf(false, true).flatMap { dark ->
            SoftSkin.entries.flatMap { skin ->
                SoftAccent.entries.map { accent ->
                    "${if (dark) "dark" else "light"}/${skin.id}/${accent.id}" to softColors(dark, skin, accent)
                }
            }
        }
        assertEquals(2 * 4 * 6, everyTheme.size)
        for ((name, c) in everyTheme) {
            assertTrue("$name ink on card", contrast(c.ink, c.card) >= 7.0)
            assertTrue("$name ink on canvas", contrast(c.ink, c.canvas) >= 7.0)
            assertTrue("$name ink2 on card", contrast(c.ink2, c.card) >= 4.5)
            assertTrue("$name ink2 on canvas", contrast(c.ink2, c.canvas) >= 4.5)
            assertTrue("$name ink2 on muted", contrast(c.ink2, c.muted) >= 4.5)
            assertTrue("$name ink3 on card", contrast(c.ink3, c.card) >= 3.0)
            assertTrue("$name accent text on card", contrast(c.accentText, c.card) >= 4.5)
            assertTrue("$name accent text on canvas", contrast(c.accentText, c.canvas) >= 4.5)
            assertTrue("$name label on the filled button", contrast(c.onAccent, c.accent) >= 4.5)
            assertTrue("$name text on the primary container", contrast(c.onAccentSoft, c.accentSoft) >= 7.0)
            assertTrue("$name ok", contrast(c.ok, c.okSoft) >= 4.5)
            assertTrue("$name bad", contrast(c.bad, c.badSoft) >= 4.5)
            assertTrue("$name warn", contrast(c.warn, c.warnSoft) >= 4.5)
            assertTrue("$name toast", contrast(c.onInverse, c.inverse) >= 7.0)
            val tones = listOf(
                c.lavender to c.lavenderInk,
                c.butter to c.butterInk,
                c.mint to c.mintInk,
                c.peach to c.peachInk,
                c.blush to c.blushInk,
                c.pink to c.pinkInk,
                c.sky to c.skyInk,
            )
            for ((bg, ink) in tones) {
                // A tile is the card with a little of its hue: it follows the theme.
                assertTrue("$name tile differs from the card", argb(bg) != argb(c.card))
                assertTrue("$name tile stays near the card", contrast(bg, c.card) < 1.6)
                assertTrue("$name text on a tile", contrast(c.ink, bg) >= 7.0)
                assertTrue("$name details on a tile", contrast(c.ink2, bg) >= 4.5)
                assertTrue("$name icon on a tile", contrast(ink, bg) >= 3.0)
            }
        }
    }

    @Test
    fun titlesStayReadableOnEverySky() {
        for (skin in SoftSkin.entries) for (dark in listOf(false, true)) for (accent in SoftAccent.entries) {
            val c = softColors(dark, skin, accent)
            val scene = SceneColors(skin, dark, c.accent, c.canvas)
            // Titles and the status line stand on the upper sky, and may touch the sun's glow.
            for (sky in listOf(scene.skyTop, mix(scene.skyTop, scene.skyLow, 0.6f))) {
                val name = "${skin.id} ${if (dark) "night" else "day"} ${accent.id}"
                assertTrue("$name title on the sky", contrast(c.ink, sky) >= 7.0)
                assertTrue("$name second line on the sky", contrast(c.ink2, sky) >= 4.5)
            }
        }
    }

    @Test
    fun devicesAreDrawnAsWhatTheyAre() {
        assertEquals(DeviceKind.Phone, deviceKindOf("Android", "Pixel 8"))
        assertEquals(DeviceKind.Tablet, deviceKindOf("Android", "Galaxy Tab S9"))
        assertEquals(DeviceKind.Tv, deviceKindOf("Android", "Living room TV"))
        assertEquals(DeviceKind.IPhone, deviceKindOf("iOS", "Nadia"))
        assertEquals(DeviceKind.Tablet, deviceKindOf("iOS", "Nadia's iPad"))
        assertEquals(DeviceKind.Laptop, deviceKindOf("macOS", "MacBook Pro"))
        assertEquals(DeviceKind.Desktop, deviceKindOf("macOS", "Mac mini"))
        assertEquals(DeviceKind.Laptop, deviceKindOf("Windows", "Surface Laptop"))
        assertEquals(DeviceKind.Desktop, deviceKindOf("Windows", "Studio-PC"))
        assertEquals(DeviceKind.Browser, deviceKindOf("Browser", "Purple Otter"))
        assertEquals(DeviceKind.Phone, deviceKindOf(null, null))
    }

    @Test
    fun filesAreDrawnByTheirKind() {
        assertEquals(FileKind.Photo, fileKindOf("DSC_0001.NEF"))
        assertEquals(FileKind.Video, fileKindOf("trip/clip.mp4", "PhotoOrVideo"))
        assertEquals(FileKind.Audio, fileKindOf("song.flac"))
        assertEquals(FileKind.Archive, fileKindOf("backup.tar.gz"))
        assertEquals(FileKind.App, fileKindOf("notes.apk"))
        assertEquals(FileKind.Program, fileKindOf("setup.exe"))
        assertEquals(FileKind.Folder, fileKindOf("Holiday", "Directory"))
        assertEquals(FileKind.Page, fileKindOf("report.pdf"))
        assertEquals(FileKind.Page, fileKindOf("README"))
    }

    @Test
    fun navigationIncludesPrimaryAndPushedRoutes() {
        val names = FiveScreenTab.entries.map { it.name }.toSet()
        assertTrue(names.containsAll(setOf("HOME", "FILES", "TRANSFER", "CONNECT", "SETTINGS", "NETWORK")))
    }

    @Test
    fun adaptiveWindowLayoutFollowsMaterial3BreakpointsAndMargins() {
        val narrowPhone = resolveSoftWindowLayout(maxWidth = 320.dp, maxHeight = 680.dp)
        assertEquals(SoftWindowWidthClass.Compact, narrowPhone.widthClass)
        assertEquals(16.dp, narrowPhone.horizontalMargin)
        assertEquals(600.dp, narrowPhone.maxContentWidth)
        assertFalse(narrowPhone.useNavigationRail)
        assertFalse(narrowPhone.showCompanionPane)

        val standardPhone = resolveSoftWindowLayout(maxWidth = 412.dp, maxHeight = 915.dp)
        assertEquals(SoftWindowWidthClass.Compact, standardPhone.widthClass)
        assertEquals(20.dp, standardPhone.horizontalMargin)
        assertFalse(standardPhone.useNavigationRail)
        assertFalse(standardPhone.showCompanionPane)

        val foldableMedium = resolveSoftWindowLayout(maxWidth = 680.dp, maxHeight = 840.dp)
        assertEquals(SoftWindowWidthClass.Medium, foldableMedium.widthClass)
        assertEquals(24.dp, foldableMedium.horizontalMargin)
        assertEquals(680.dp, foldableMedium.maxContentWidth)
        assertTrue(foldableMedium.useNavigationRail)
        assertFalse(foldableMedium.showCompanionPane)

        val landscapePhone = resolveSoftWindowLayout(maxWidth = 915.dp, maxHeight = 412.dp)
        assertEquals(SoftWindowWidthClass.Expanded, landscapePhone.widthClass)
        assertTrue(landscapePhone.isCompactHeight)
        assertTrue(landscapePhone.useNavigationRail)
        assertFalse(landscapePhone.showCompanionPane)

        val expandedTablet = resolveSoftWindowLayout(maxWidth = 1024.dp, maxHeight = 768.dp)
        assertEquals(SoftWindowWidthClass.Expanded, expandedTablet.widthClass)
        assertFalse(expandedTablet.isCompactHeight)
        assertEquals(28.dp, expandedTablet.horizontalMargin)
        assertEquals(720.dp, expandedTablet.maxContentWidth)
        assertTrue(expandedTablet.useNavigationRail)
        assertTrue(expandedTablet.showCompanionPane)

        // Devices and files stand side by side on a tablet only.
        assertTrue(expandedTablet.twoColumnHome)
        listOf(narrowPhone, standardPhone, foldableMedium, landscapePhone).forEach { assertFalse(it.twoColumnHome) }
    }

    @Test
    fun longNamesAreShortenedInTheMiddle() {
        assertEquals("TV", shortenInMiddle("TV") { it.length <= 10 })
        assertEquals("Livin…TV 2", shortenInMiddle("Living room TV 2") { it.length <= 10 })
        // Never half of a character, and always an answer, even with no room at all.
        val emoji = shortenInMiddle("\uD83D\uDCF1\uD83D\uDCF1\uD83D\uDCF1\uD83D\uDCF1\uD83D\uDCF1") { it.length <= 6 }
        assertFalse(emoji.contains(Regex("[\\uD800-\\uDBFF](?![\\uDC00-\\uDFFF])|(?<![\\uD800-\\uDBFF])[\\uDC00-\\uDFFF]")))
        assertTrue(shortenInMiddle("Galaxy S24") { false }.contains("…"))
    }

    @Test
    fun theProblemThatNeedsActionIsShownFirst() {
        fun finding(id: String, severity: String) = DiagnosticFindingUiModel(id, id, severity, "")
        val fine = finding("a", "Healthy")
        val warning = finding("b", "Warning")
        val blocked = finding("c", "ActionRequired")
        assertEquals(blocked, firstProblem(listOf(fine, warning, blocked)))
        assertEquals(warning, firstProblem(listOf(fine, warning)))
        assertEquals(null, firstProblem(listOf(fine)))
    }

    private fun argb(color: androidx.compose.ui.graphics.Color): Long {
        val a = (color.alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
        val r = (color.red * 255f + 0.5f).toInt().coerceIn(0, 255)
        val g = (color.green * 255f + 0.5f).toInt().coerceIn(0, 255)
        val b = (color.blue * 255f + 0.5f).toInt().coerceIn(0, 255)
        return ((a shl 24) or (r shl 16) or (g shl 8) or b).toLong() and 0xFFFFFFFFL
    }

    /** WCAG relative luminance contrast of two opaque colors. */
    private fun contrast(x: androidx.compose.ui.graphics.Color, y: androidx.compose.ui.graphics.Color): Double {
        fun channel(v: Float): Double {
            val c = v.toDouble()
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        fun luminance(c: androidx.compose.ui.graphics.Color) =
            0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
        val hi = maxOf(luminance(x), luminance(y))
        val lo = minOf(luminance(x), luminance(y))
        return (hi + 0.05) / (lo + 0.05)
    }
}
