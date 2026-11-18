package app.nexsend

import app.nexsend.ui.glass.EaseCurve
import app.nexsend.ui.glass.GlassLuminance
import app.nexsend.ui.glass.GlassOverlayHost
import app.nexsend.ui.glass.GlassStyle
import app.nexsend.ui.glass.HostWindowInsets
import app.nexsend.ui.glass.MotionStyle
import app.nexsend.ui.glass.OverlayEntry
import app.nexsend.ui.glass.ScreenChromeInsets
import app.nexsend.ui.glass.glassTintColor
import app.nexsend.ui.glass.inactiveIconColor
import app.nexsend.ui.glass.ink
import app.nexsend.ui.glass.pillColor
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.AmoledClear
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.CardTone
import app.nexsend.ui.theme.DarkClear
import app.nexsend.ui.theme.DarkTones
import app.nexsend.ui.theme.LightClear
import app.nexsend.ui.theme.LightTones
import app.nexsend.ui.theme.resolve
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClearDesignSystemTest {

    @Test
    fun candyPaletteMatchesClearDesignSpec() {
        assertEquals(0xFF0A84FF, androidColorInt(Candy.Sky).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFF2C6DB5, androidColorInt(Candy.InkBlue).toLong() and 0xFFFFFFFFL)
        assertEquals(0xFFEEF27E, androidColorInt(Candy.Chip).toLong() and 0xFFFFFFFFL)
        assertEquals(7, Candy.AccentCandidates.size)
    }

    @Test
    fun clearThemesExposeAllCardTonesAndProperLuminanceFlags() {
        assertFalse(LightClear.isDark)
        assertFalse(LightClear.isAmoled)
        assertTrue(DarkClear.isDark)
        assertFalse(DarkClear.isAmoled)
        assertTrue(AmoledClear.isDark)
        assertTrue(AmoledClear.isAmoled)
        assertTrue(AmoledClear.blooms.isEmpty())
        assertEquals(5, LightClear.blooms.size)
        assertEquals(5, DarkClear.blooms.size)

        for (tone in CardTone.entries) {
            assertTrue("Missing LightTone $tone", LightTones.containsKey(tone))
            assertTrue("Missing DarkTone $tone", DarkTones.containsKey(tone))
            assertTrue(tone.resolve(LightClear).fill.size >= 2)
            assertTrue(tone.resolve(DarkClear).fill.size >= 2)
        }
    }

    @Test
    fun glassAndMotionPresetsExposeExpectedDefaults() {
        assertEquals("Clear", GlassStyle.Default.name)
        assertEquals("Frosted", GlassStyle.Frosted.name)
        assertEquals("Crystal", GlassStyle.Crystal.name)
        assertEquals("Calm", MotionStyle.Calm.name)
        assertEquals("Balanced", MotionStyle.Normal.name)
        assertEquals("Lively", MotionStyle.Bouncy.name)
        assertEquals(EaseCurve.Drawer, MotionStyle.Normal.ease)
        assertTrue(MotionStyle.Calm.ms(200) > MotionStyle.Normal.ms(200))
    }

    @Test
    fun adaptiveLuminanceMaintainsHighContrastInDarkAndAmoledModes() {
        // Even if luminance defaults to a high value (> 0.56f), Dark and AMOLED modes must never
        // return dark-on-dark inactive icon/text colors or opaque white pills.
        val defaultLum = GlassLuminance(0.75f)
        val darkLum = GlassLuminance(0.16f)
        val lightLum = GlassLuminance(0.82f)

        for (lum in listOf(defaultLum, darkLum)) {
            val darkInactive = lum.inactiveIconColor(DarkClear)
            val amoledInactive = lum.inactiveIconColor(AmoledClear)
            assertTrue("Dark mode inactive icon must be light", darkInactive.red > 0.75f && darkInactive.blue > 0.8f)
            assertTrue("AMOLED mode inactive icon must be light", amoledInactive.red > 0.8f && amoledInactive.blue > 0.85f)
            assertTrue("Dark mode ink must be light", lum.ink(DarkClear).red > 0.8f)
            assertTrue("AMOLED mode ink must be light", lum.ink(AmoledClear).red > 0.85f)

            val darkPill = lum.pillColor(DarkClear)
            val amoledPill = lum.pillColor(AmoledClear)
            assertTrue("Dark pill must remain dark-toned", darkPill.red < 0.35f)
            assertTrue("AMOLED pill must remain dark-toned", amoledPill.red < 0.35f)
        }

        val lightInactive = lightLum.inactiveIconColor(LightClear)
        assertTrue("Light mode inactive icon must be dark", lightInactive.red < 0.3f && lightInactive.blue < 0.4f)
        assertTrue("Light pill must be bright frosted white", lightLum.pillColor(LightClear).red > 0.9f)
    }

    @Test
    fun hostWindowInsetsPreservesSystemBarClearances() {
        val insets = HostWindowInsets(statusTop = 28.dp, navBottom = 34.dp, navStart = 0.dp, navEnd = 0.dp)
        assertEquals(28.dp, insets.statusTop)
        assertEquals(34.dp, insets.navBottom)
    }

    @Test
    fun glassOverlayHostKeepsLeavingEntryUntilExitAnimationCompletes() {
        val host = GlassOverlayHost()
        val key = Any()
        val entry = OverlayEntry(key = key, animatesOut = true, content = {})
        host.register(entry)
        assertTrue(host.hasActiveOverlay)
        assertFalse(entry.leaving)

        host.unregister(key)
        assertTrue("Entry with animatesOut must remain hosted during exit animation", host.hasActiveOverlay)
        assertTrue(entry.leaving)

        host.remove(key)
        assertFalse("Entry must be removed once exit animation completes", host.hasActiveOverlay)
    }

    @Test
    fun glassClarityPresetsProduceDistinctTranslucencyAndBlurAcrossThemes() {
        val darkLum = GlassLuminance(0.16f)
        val lightLum = GlassLuminance(0.82f)

        val crystalLight = lightLum.glassTintColor(LightClear, GlassStyle.Crystal)
        val clearLight = lightLum.glassTintColor(LightClear, GlassStyle.Default)
        val frostedLight = lightLum.glassTintColor(LightClear, GlassStyle.Frosted)
        assertTrue(crystalLight.alpha < clearLight.alpha)
        assertTrue(clearLight.alpha < frostedLight.alpha)

        val crystalDark = darkLum.glassTintColor(DarkClear, GlassStyle.Crystal)
        val clearDark = darkLum.glassTintColor(DarkClear, GlassStyle.Default)
        val frostedDark = darkLum.glassTintColor(DarkClear, GlassStyle.Frosted)
        assertTrue(crystalDark.alpha < clearDark.alpha)
        assertTrue(clearDark.alpha < frostedDark.alpha)

        val crystalAmoled = darkLum.glassTintColor(AmoledClear, GlassStyle.Crystal)
        val frostedAmoled = darkLum.glassTintColor(AmoledClear, GlassStyle.Frosted)
        assertTrue(crystalAmoled.alpha < frostedAmoled.alpha)

        assertTrue(GlassStyle.Crystal.blur < GlassStyle.Default.blur)
        assertTrue(GlassStyle.Default.blur < GlassStyle.Frosted.blur)
        assertEquals(0.dp, GlassStyle.Lite.blur)
        assertEquals(0.dp, GlassStyle.Lite.refraction)

        val chrome = ScreenChromeInsets(top = 110.dp, bottom = 120.dp)
        assertEquals(110.dp, chrome.top)
        assertEquals(120.dp, chrome.bottom)
    }

    private fun androidColorInt(color: androidx.compose.ui.graphics.Color): Int {
        val a = (color.alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
        val r = (color.red * 255f + 0.5f).toInt().coerceIn(0, 255)
        val g = (color.green * 255f + 0.5f).toInt().coerceIn(0, 255)
        val b = (color.blue * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
