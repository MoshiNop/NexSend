package app.nexsend

import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.AmoledSoftColors
import app.nexsend.ui.theme.DarkSoftColors
import app.nexsend.ui.theme.LightSoftColors
import app.nexsend.ui.theme.SoftPalette
import app.nexsend.ui.theme.SoftWindowWidthClass
import app.nexsend.ui.theme.resolveIsDarkTheme
import app.nexsend.ui.theme.resolveSoftColors
import app.nexsend.ui.theme.resolveSoftWindowLayout
import app.nexsend.ui.theme.softHeadline
import app.nexsend.ui.viewmodel.FiveScreenTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftDesignSystemTest {

    @Test
    fun paletteSharesTheDesktopIrisTokens() {
        assertEquals(0xFF5448E0, argb(SoftPalette.Iris))
        assertEquals(0xFF463BC9, argb(SoftPalette.IrisDeep))
        assertEquals(0xFF6459EA, argb(SoftPalette.IrisBright))
        assertEquals(argb(SoftPalette.Iris), argb(LightSoftColors.accent))
        assertEquals(argb(SoftPalette.IrisBright), argb(DarkSoftColors.accent))
        assertEquals(0xFFE5E1FF, argb(LightSoftColors.accentSoft))
        assertEquals(0xFF322C7E, argb(DarkSoftColors.accentSoft))
    }

    @Test
    fun themesResolveTintedLightDarkAndAmoledCanvases() {
        assertEquals(0xFFF3F1FA, argb(LightSoftColors.canvas))
        assertEquals(0xFFFFFFFF, argb(LightSoftColors.card))
        assertFalse(LightSoftColors.isDark)
        assertFalse(LightSoftColors.isAmoled)

        assertEquals(0xFF121117, argb(DarkSoftColors.canvas))
        assertEquals(0xFF1D1C25, argb(DarkSoftColors.card))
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
    fun textAndIconsStayReadableOnEverySurfaceInEveryTheme() {
        for (c in listOf(LightSoftColors, DarkSoftColors, AmoledSoftColors)) {
            val name = if (c.isAmoled) "amoled" else if (c.isDark) "dark" else "light"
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
    fun mixedWeightHeadlinePreservesFullText() {
        val annotated = softHeadline("Send ", "nearby", " fast")
        assertEquals("Send nearby fast", annotated.text)
        assertTrue(annotated.spanStyles.size >= 3)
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
