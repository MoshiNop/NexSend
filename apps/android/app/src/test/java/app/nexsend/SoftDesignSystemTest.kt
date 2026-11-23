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
    fun softPaletteMatchesReferenceTokens() {
        assertEquals(0xFFE8590C, androidColorInt(SoftPalette.Orange).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFFFDBA2D, androidColorInt(SoftPalette.Yellow).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFFC9CEFB, androidColorInt(SoftPalette.Lavender).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFFF6DA72, androidColorInt(SoftPalette.Butter).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFFC4E3D6, androidColorInt(SoftPalette.Mint).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFFFFD8BE, androidColorInt(SoftPalette.Peach).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFF1E1B1A, androidColorInt(SoftPalette.OnPastelInk).toLong() and 0xFFFFFFFFL)
    }

    @Test
    fun softThemesResolveWarmPaperCharcoalAndAmoledCanvases() {
        assertEquals(0xFFF6F1EC, androidColorInt(LightSoftColors.canvas).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFFFFFFFF, androidColorInt(LightSoftColors.card).toLong() and 0xFFFFFFFFL)
        assertFalse(LightSoftColors.isDark)
        assertFalse(LightSoftColors.isAmoled)

        assertEquals(0xFF14110F, androidColorInt(DarkSoftColors.canvas).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFF221E1C, androidColorInt(DarkSoftColors.card).toLong() and 0xFFFFFFFFL)
        assertTrue(DarkSoftColors.isDark)
        assertFalse(DarkSoftColors.isAmoled)

        assertEquals(0xFF000000, androidColorInt(AmoledSoftColors.canvas).toLong() and 0xFFFFFFFFL)
        assertTrue(AmoledSoftColors.isDark)
        assertTrue(AmoledSoftColors.isAmoled)

        assertEquals(LightSoftColors, resolveSoftColors("Light", systemDark = true))
        assertEquals(DarkSoftColors, resolveSoftColors("Dark", systemDark = false))
        assertEquals(AmoledSoftColors, resolveSoftColors("Amoled", systemDark = false))
        assertTrue(resolveIsDarkTheme("Amoled", systemDark = false))
        assertFalse(resolveIsDarkTheme("Light", systemDark = true))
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

    private fun androidColorInt(color: androidx.compose.ui.graphics.Color): Int {
        val a = (color.alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
        val r = (color.red * 255f + 0.5f).toInt().coerceIn(0, 255)
        val g = (color.green * 255f + 0.5f).toInt().coerceIn(0, 255)
        val b = (color.blue * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
