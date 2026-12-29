package app.nexsend.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.nexsend.R

/**
 * NexSend color language, shared with the desktop app:
 * - Warm paper. The canvas is an off-white paper tone (#EFECE5 light, #0B0B0A dark, #000000
 *   AMOLED) and cards are a lighter sheet on it, each with a hairline edge.
 * - One accent, claret (#A3423F, #E08C82 on dark). It fills the main action and marks the part
 *   of a figure that matters; most of the screen stays ink on paper.
 * - A black block (`inverse`) for the selected chip, the toast and other brief overlays.
 * - Seven quiet tones for icons. Each is the card with a little of its hue mixed in, and each
 *   has an ink of the same hue for the icon drawn on it. The fields keep their older names;
 *   the hues are stone, ochre, pine, claret, charcoal, rose and azure.
 */
object SoftPalette {
    val Claret = Color(0xFFA3423F)
    val ClaretBright = Color(0xFFE08C82)
    val OnlineDot = Color(0xFF3E8E69)
}

@Immutable
data class SoftColors(
    val isDark: Boolean,
    val isAmoled: Boolean,
    val canvas: Color,
    val card: Color,
    /** A quiet fill one step from the card: tracks, wells, the segmented control. */
    val muted: Color,
    /** A stronger fill for the track of a switch or a progress bar. */
    val track: Color,
    /** The hairline: the edge of a card and the rule between rows. Translucent. */
    val line: Color,
    /** The edge of a small control such as a pill or a check mark. Translucent. */
    val outline: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    /** The accent as a fill. */
    val accent: Color,
    val onAccent: Color,
    /** The accent container: the card with a little accent mixed in. */
    val accentSoft: Color,
    val onAccentSoft: Color,
    /** The edge of an accent container. */
    val accentLine: Color,
    /** The accent as text or an icon on a surface. */
    val accentText: Color,
    val ok: Color,
    val okSoft: Color,
    val bad: Color,
    val badSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    /** The black block: the selected chip, toasts and other brief overlays. */
    val inverse: Color,
    val onInverse: Color,
    val lavender: Color,
    val lavenderInk: Color,
    val butter: Color,
    val butterInk: Color,
    val mint: Color,
    val mintInk: Color,
    val peach: Color,
    val peachInk: Color,
    val blush: Color,
    val blushInk: Color,
    val pink: Color,
    val pinkInk: Color,
    val sky: Color,
    val skyInk: Color,
    val glowAlpha: Float,
    /** The surface palette these colors come from; it also chooses the landscape. */
    val skin: SoftSkin = SoftSkin.Paper,
)

/** The hue of each tone, as the ink drawn on it: deep on light surfaces, bright on dark ones. */
private class ToneInks(
    val lavender: Color,
    val butter: Color,
    val mint: Color,
    val peach: Color,
    val blush: Color,
    val pink: Color,
    val sky: Color,
)

private val LightToneInks = ToneInks(
    lavender = Color(0xFF5F5C54), // stone
    butter = Color(0xFF96701F), // ochre
    mint = Color(0xFF2F6B52), // pine
    peach = Color(0xFFA3423F), // claret
    blush = Color(0xFF3A3835), // charcoal
    pink = Color(0xFFA4566A), // rose
    sky = Color(0xFF2C5F8F), // azure
)

private val DarkToneInks = ToneInks(
    lavender = Color(0xFFB4B1A9),
    butter = Color(0xFFE2B869),
    mint = Color(0xFF7CC7A2),
    peach = Color(0xFFE08C82),
    blush = Color(0xFFC9C6BE),
    pink = Color(0xFFE3A3AE),
    sky = Color(0xFF7FB2E3),
)

/**
 * A surface palette: the page, the card on it, the quiet fill, and the two quieter inks, for light
 * and for dark. The dark Snow palette is pure black. The wash is the palette's hue stated plainly;
 * it colors only the palette's picture in Settings, so the four can be told apart at a glance.
 */
enum class SoftSkin(
    val id: String,
    val label: String,
    internal val lightCanvas: Color,
    internal val lightCard: Color,
    internal val lightMuted: Color,
    internal val lightInk2: Color,
    internal val lightInk3: Color,
    internal val darkCanvas: Color,
    internal val darkCard: Color,
    internal val darkMuted: Color,
    internal val darkInk2: Color,
    internal val darkInk3: Color,
    internal val lightWash: Color,
    internal val darkWash: Color,
) {
    Paper(
        "paper", "Paper",
        Color(0xFFEFECE5), Color(0xFFFFFEFB), Color(0xFFE3DFD6), Color(0xFF5F5C55), Color(0xFF75726A),
        Color(0xFF0B0B0A), Color(0xFF1D1D1B), Color(0xFF30302C), Color(0xFFB4B1A9), Color(0xFF8E8B83),
        Color(0xFFE2D2B0), Color(0xFF5A4A30),
    ),
    Mist(
        "mist", "Mist",
        Color(0xFFE9ECF0), Color(0xFFFFFFFF), Color(0xFFDCE1E7), Color(0xFF585D64), Color(0xFF6C737C),
        Color(0xFF090B0E), Color(0xFF1A1E24), Color(0xFF2D323A), Color(0xFFB1B6BD), Color(0xFF8B919A),
        Color(0xFFB4C6DE), Color(0xFF2E4460),
    ),
    Sage(
        "sage", "Sage",
        Color(0xFFE8ECE3), Color(0xFFFDFEFB), Color(0xFFDAE0D3), Color(0xFF595E53), Color(0xFF6E7467),
        Color(0xFF090C09), Color(0xFF1A1F1A), Color(0xFF2C332C), Color(0xFFB1B7AC), Color(0xFF8B9286),
        Color(0xFFB5CCA6), Color(0xFF33502F),
    ),
    Snow(
        "snow", "Snow",
        Color(0xFFEFEFEF), Color(0xFFFFFFFF), Color(0xFFE2E2E2), Color(0xFF5C5C5C), Color(0xFF727272),
        Color(0xFF000000), Color(0xFF171717), Color(0xFF2A2A2A), Color(0xFFB4B4B4), Color(0xFF8E8E8E),
        Color(0xFFFFFFFF), Color(0xFF454545),
    );

    fun canvas(dark: Boolean): Color = if (dark) darkCanvas else lightCanvas
    fun card(dark: Boolean): Color = if (dark) darkCard else lightCard
    fun wash(dark: Boolean): Color = if (dark) darkWash else lightWash

    companion object {
        /** The stored name as a palette; anything unknown is the default. */
        fun fromId(raw: String?): SoftSkin =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: Paper
    }
}

/** An accent: its color on light surfaces and its lighter form for dark ones. */
enum class SoftAccent(val id: String, val label: String, val light: Color, val dark: Color) {
    Claret("claret", "Claret", SoftPalette.Claret, SoftPalette.ClaretBright),
    Ochre("ochre", "Ochre", Color(0xFF85601E), Color(0xFFE2B869)),
    Pine("pine", "Pine", Color(0xFF2F6B52), Color(0xFF7CC7A2)),
    Azure("azure", "Azure", Color(0xFF2C5F8F), Color(0xFF7FB2E3)),
    Iris("iris", "Iris", Color(0xFF4F4FB0), Color(0xFFA3A4F2)),
    Mulberry("mulberry", "Mulberry", Color(0xFF7E3F78), Color(0xFFCF94CB));

    fun color(dark: Boolean): Color = if (dark) this.dark else light

    companion object {
        /** The stored name of the accent taken from the system's own colors (Android 12 and later). */
        const val DYNAMIC_ID = "dynamic"

        /** The stored name as an accent; anything unknown, `dynamic` included, is the default. */
        fun fromId(raw: String?): SoftAccent =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: Claret

        fun isDynamic(raw: String?): Boolean = raw?.trim().equals(DYNAMIC_ID, ignoreCase = true)
    }
}

private fun softColors(
    isDark: Boolean,
    skin: SoftSkin,
    accent: Color,
    onAccent: Color = if (isDark) Color(0xFF0E0E0C) else Color.White,
): SoftColors {
    val canvas = skin.canvas(isDark)
    val card = skin.card(isDark)
    val muted = if (isDark) skin.darkMuted else skin.lightMuted
    val ink2 = if (isDark) skin.darkInk2 else skin.lightInk2
    val ink3 = if (isDark) skin.darkInk3 else skin.lightInk3
    val isAmoled = isDark && skin == SoftSkin.Snow
    val glowAlpha = if (!isDark) 0.09f else if (isAmoled) 0.12f else 0.15f
    val inks = if (isDark) DarkToneInks else LightToneInks
    val ink = if (isDark) Color(0xFFF6F4EE) else Color(0xFF141412)
    // How much of the hue goes into a tile.
    val tint = if (isDark) 0.16f else 0.17f
    fun tone(hue: Color) = lerp(card, hue, tint)
    return SoftColors(
        isDark = isDark,
        isAmoled = isAmoled,
        canvas = canvas,
        card = card,
        muted = muted,
        track = lerp(canvas, ink, if (isDark) 0.22f else 0.17f),
        line = ink.copy(alpha = if (isDark) 0.15f else 0.12f),
        outline = ink.copy(alpha = if (isDark) 0.26f else 0.24f),
        ink = ink,
        ink2 = ink2,
        ink3 = ink3,
        accent = accent,
        onAccent = onAccent,
        accentSoft = lerp(card, accent, if (isDark) 0.14f else 0.10f),
        onAccentSoft = ink,
        accentLine = accent.copy(alpha = if (isDark) 0.34f else 0.30f),
        accentText = accent,
        ok = if (isDark) Color(0xFF4FD895) else Color(0xFF2C7152),
        okSoft = lerp(card, if (isDark) Color(0xFF4FD895) else Color(0xFF2C7152), if (isDark) 0.16f else 0.12f),
        bad = if (isDark) Color(0xFFFFA198) else Color(0xFFB3261E),
        badSoft = lerp(card, if (isDark) Color(0xFFFFA198) else Color(0xFFB3261E), if (isDark) 0.16f else 0.10f),
        warn = if (isDark) Color(0xFFE2B869) else Color(0xFF84601C),
        warnSoft = lerp(card, if (isDark) Color(0xFFE2B869) else Color(0xFF84601C), if (isDark) 0.16f else 0.14f),
        inverse = if (isDark) Color(0xFFF6F4EE) else Color(0xFF0E0E0C),
        onInverse = if (isDark) Color(0xFF0E0E0C) else Color(0xFFF3F1EC),
        lavender = tone(inks.lavender),
        lavenderInk = inks.lavender,
        butter = tone(inks.butter),
        butterInk = inks.butter,
        mint = tone(inks.mint),
        mintInk = inks.mint,
        peach = tone(inks.peach),
        peachInk = inks.peach,
        blush = tone(inks.blush),
        blushInk = inks.blush,
        pink = tone(inks.pink),
        pinkInk = inks.pink,
        sky = tone(inks.sky),
        skyInk = inks.sky,
        glowAlpha = glowAlpha,
        skin = skin,
    )
}

/** The colors for a mode, a surface palette and an accent. */
fun softColors(isDark: Boolean, skin: SoftSkin, accent: SoftAccent): SoftColors =
    softColors(isDark = isDark, skin = skin, accent = accent.color(isDark))

val LightSoftColors = softColors(isDark = false, skin = SoftSkin.Paper, accent = SoftAccent.Claret)

val DarkSoftColors = softColors(isDark = true, skin = SoftSkin.Paper, accent = SoftAccent.Claret)

/** Pure black: the dark Snow palette. */
val AmoledSoftColors = softColors(isDark = true, skin = SoftSkin.Snow, accent = SoftAccent.Claret)

// Geist and Geist Mono are variable fonts (SIL Open Font License 1.1). Each weight used by the
// app is named here so the family resolves it from the weight axis.
@OptIn(ExperimentalTextApi::class)
private fun variableFont(resId: Int, weight: FontWeight): Font =
    Font(
        resId = resId,
        weight = weight,
        variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
    )

val Geist = FontFamily(
    variableFont(R.font.geist, FontWeight.Light),
    variableFont(R.font.geist, FontWeight.Normal),
    variableFont(R.font.geist, FontWeight.Medium),
    variableFont(R.font.geist, FontWeight.SemiBold),
    variableFont(R.font.geist, FontWeight.Bold),
)

val GeistMono = FontFamily(
    variableFont(R.font.geist_mono, FontWeight.Normal),
    variableFont(R.font.geist_mono, FontWeight.Medium),
    variableFont(R.font.geist_mono, FontWeight.SemiBold),
)

object SoftType {
    /** The line that opens the home screen. */
    val display = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 54.sp,
        lineHeight = 54.sp,
        letterSpacing = (-0.05).em,
    )
    /** The title of a screen. */
    val screenTitle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 40.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.045).em,
    )
    val headline = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 34.sp,
        lineHeight = 37.sp,
        letterSpacing = (-0.04).em,
    )
    /** The figure in the middle of the transfer dial. */
    val dialNumber = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Light,
        fontSize = 84.sp,
        lineHeight = 84.sp,
        letterSpacing = (-0.065).em,
        fontFeatureSettings = "tnum",
    )
    val heroNumber = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 52.sp,
        lineHeight = 54.sp,
        letterSpacing = (-0.05).em,
        fontFeatureSettings = "tnum",
    )
    val heroNumberUnit = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = "tnum",
    )
    /** The figure on a tile. */
    val tileNumber = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 42.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.05).em,
        fontFeatureSettings = "tnum",
    )
    /** A figure in a row of statistics. */
    val statNumber = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.035).em,
        fontFeatureSettings = "tnum",
    )
    val sheetTitle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 30.sp,
        lineHeight = 33.sp,
        letterSpacing = (-0.04).em,
    )
    val tileTitle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.02).em,
    )
    val sectionTitle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.02).em,
    )
    val itemTitle = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 14.5.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.015).em,
    )
    val body = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )
    val button = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 14.5.sp,
        lineHeight = 19.sp,
    )
    val buttonLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    )
    val chip = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 17.sp,
    )
    val eyebrow = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    )
    /**
     * The small capital label: section headings, pill text, captions under a figure, row
     * details. Written in capitals by the caller, except for data whose case matters.
     */
    val label = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.09.em,
        fontFeatureSettings = "tnum",
    )
    val groupLabel = label
    val meta = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
    )
    val pill = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.09.em,
        fontFeatureSettings = "tnum",
    )
    val tab = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 13.5.sp,
        lineHeight = 17.sp,
    )
    /** The name under an icon of the dock. */
    val dockTab = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 14.sp,
        letterSpacing = (-0.01).em,
    )
    val micro = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.06.em,
    )
    val codeDigit = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Medium,
        fontSize = 26.sp,
        lineHeight = 30.sp,
        fontFeatureSettings = "tnum",
    )
    val mono = TextStyle(
        fontFamily = GeistMono,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    )
}

val NexSendTypography = Typography(
    displaySmall = SoftType.headline,
    headlineMedium = SoftType.sheetTitle,
    titleLarge = SoftType.tileTitle,
    titleMedium = SoftType.sectionTitle,
    titleSmall = SoftType.itemTitle,
    bodyLarge = SoftType.body,
    bodyMedium = SoftType.body,
    bodySmall = SoftType.meta,
    labelLarge = SoftType.button,
    labelMedium = SoftType.chip,
    labelSmall = SoftType.label,
)

private val SoftShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(13.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

val LocalSoftColors = staticCompositionLocalOf { LightSoftColors }

val soft: SoftColors
    @Composable @ReadOnlyComposable get() = LocalSoftColors.current

@Immutable
data class SoftMotionPolicy(val reduced: Boolean = false)

val LocalSoftMotion = staticCompositionLocalOf { SoftMotionPolicy(reduced = false) }

/**
 * Standard Material 3 Window Width Size Classes for adaptive Android layouts.
 * - Compact: < 600.dp (portrait phones)
 * - Medium: 600.dp .. 839.dp (portrait tablets, unfolded foldables, landscape phones)
 * - Expanded: >= 840.dp (landscape tablets, large foldables, ChromeOS)
 */
enum class SoftWindowWidthClass {
    Compact,
    Medium,
    Expanded,
}

@Immutable
data class SoftWindowLayout(
    val widthClass: SoftWindowWidthClass,
    val isCompactHeight: Boolean,
    val horizontalMargin: Dp,
    val maxContentWidth: Dp,
    val useNavigationRail: Boolean,
    val showCompanionPane: Boolean,
    val companionPaneWidth: Dp,
    val bottomBarClearance: Dp,
    val sheetMaxWidth: Dp,
    /** The home page shows devices beside files and transfers. */
    val twoColumnHome: Boolean = false,
)

fun resolveSoftWindowLayout(maxWidth: Dp, maxHeight: Dp): SoftWindowLayout {
    val widthClass = when {
        maxWidth < 600.dp -> SoftWindowWidthClass.Compact
        maxWidth < 840.dp -> SoftWindowWidthClass.Medium
        else -> SoftWindowWidthClass.Expanded
    }
    val isCompactHeight = maxHeight < 480.dp
    val horizontalMargin = when {
        maxWidth < 360.dp -> 16.dp
        widthClass == SoftWindowWidthClass.Compact -> 20.dp
        widthClass == SoftWindowWidthClass.Medium -> 24.dp
        else -> 28.dp
    }
    val maxContentWidth = when (widthClass) {
        SoftWindowWidthClass.Compact -> 600.dp
        SoftWindowWidthClass.Medium -> 680.dp
        SoftWindowWidthClass.Expanded -> 720.dp
    }
    val useNavigationRail = widthClass != SoftWindowWidthClass.Compact
    val showCompanionPane = widthClass == SoftWindowWidthClass.Expanded &&
        maxWidth >= 900.dp &&
        !isCompactHeight
    val companionPaneWidth = if (maxWidth >= 1100.dp) 320.dp else 296.dp
    return SoftWindowLayout(
        widthClass = widthClass,
        isCompactHeight = isCompactHeight,
        horizontalMargin = horizontalMargin,
        maxContentWidth = maxContentWidth,
        useNavigationRail = useNavigationRail,
        showCompanionPane = showCompanionPane,
        companionPaneWidth = companionPaneWidth,
        bottomBarClearance = 114.dp,
        sheetMaxWidth = 560.dp,
        twoColumnHome = widthClass == SoftWindowWidthClass.Expanded && !isCompactHeight,
    )
}

val LocalSoftWindowLayout = staticCompositionLocalOf {
    resolveSoftWindowLayout(maxWidth = 412.dp, maxHeight = 915.dp)
}

object SoftMotionSettings {
    private const val PREFS_NAME = "nexsend_soft_prefs"
    private const val KEY_REDUCE_MOTION = "reduce_motion"

    var reduceMotion: Boolean by mutableStateOf(false)
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        reduceMotion = prefs.getBoolean(KEY_REDUCE_MOTION, false)
    }

    fun setReduceMotion(context: Context, enabled: Boolean) {
        reduceMotion = enabled
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_REDUCE_MOTION, enabled)
            .apply()
    }
}

/** Whether Home draws the devices nearby as a radar or as a list. Remembered on this phone. */
object SoftNearbyView {
    private const val PREFS_NAME = "nexsend_soft_prefs"
    private const val KEY_AS_LIST = "nearby_as_list"

    var asList: Boolean by mutableStateOf(false)
        private set

    fun load(context: Context) {
        asList = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_AS_LIST, false)
    }

    fun setAsList(context: Context, enabled: Boolean) {
        asList = enabled
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AS_LIST, enabled)
            .apply()
    }
}

fun resolveIsDarkTheme(themeMode: String, systemDark: Boolean): Boolean = when (themeMode.lowercase()) {
    "light" -> false
    "dark", "amoled" -> true
    else -> systemDark
}

/**
 * The colors for the stored appearance choices. `themeMode` is the mode; the older `Amoled` mode
 * is dark with the Snow palette. `systemAccent`, when given, is the accent taken from the
 * system's colors and replaces the named one.
 */
fun resolveSoftColors(
    themeMode: String,
    systemDark: Boolean,
    skin: String? = null,
    accent: String? = null,
    systemAccent: Pair<Color, Color>? = null,
): SoftColors {
    val isDark = resolveIsDarkTheme(themeMode, systemDark)
    val palette = if (themeMode.equals("Amoled", ignoreCase = true)) SoftSkin.Snow else SoftSkin.fromId(skin)
    return if (systemAccent != null) {
        softColors(isDark = isDark, skin = palette, accent = systemAccent.first, onAccent = systemAccent.second)
    } else {
        softColors(isDark = isDark, skin = palette, accent = SoftAccent.fromId(accent))
    }
}

private fun softMaterialColorScheme(palette: SoftColors): ColorScheme {
    val base = if (palette.isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = palette.accent,
        onPrimary = palette.onAccent,
        primaryContainer = palette.accentSoft,
        onPrimaryContainer = palette.onAccentSoft,
        secondary = palette.accentText,
        onSecondary = if (palette.isDark) palette.canvas else palette.onAccent,
        secondaryContainer = palette.accentSoft,
        onSecondaryContainer = palette.onAccentSoft,
        tertiary = palette.mintInk,
        onTertiary = if (palette.isDark) palette.canvas else Color.White,
        tertiaryContainer = palette.mint,
        onTertiaryContainer = palette.ink,
        background = palette.canvas,
        onBackground = palette.ink,
        surface = palette.card,
        onSurface = palette.ink,
        surfaceVariant = palette.muted,
        onSurfaceVariant = palette.ink2,
        surfaceContainerLowest = if (palette.isDark) palette.canvas else palette.card,
        surfaceContainerLow = if (palette.isDark) palette.card else palette.canvas,
        surfaceContainer = palette.card,
        surfaceContainerHigh = palette.muted,
        surfaceContainerHighest = palette.muted,
        outline = palette.ink3,
        outlineVariant = palette.line,
        error = palette.bad,
        onError = if (palette.isDark) palette.canvas else Color.White,
        errorContainer = palette.badSoft,
        onErrorContainer = palette.bad,
    )
}

@Composable
fun NexSendTheme(
    themeMode: String = "System",
    systemDark: Boolean = false,
    skin: String? = null,
    accent: String? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isDark = resolveIsDarkTheme(themeMode, systemDark)
    // "Dynamic" takes the accent from the system's own colors, where the system has them.
    val useDynamic = (SoftAccent.isDynamic(accent) || themeMode.equals("Dynamic", ignoreCase = true)) &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val systemAccent = if (useDynamic) {
        val scheme = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        scheme.primary to scheme.onPrimary
    } else {
        null
    }
    val palette = remember(themeMode, isDark, skin, accent, systemAccent) {
        resolveSoftColors(themeMode, systemDark = isDark, skin = skin, accent = accent, systemAccent = systemAccent)
    }
    val materialScheme = remember(palette) { softMaterialColorScheme(palette) }

    val motionPolicy = SoftMotionPolicy(reduced = SoftMotionSettings.reduceMotion)

    CompositionLocalProvider(
        LocalSoftColors provides palette,
        LocalSoftMotion provides motionPolicy,
    ) {
        MaterialTheme(
            colorScheme = materialScheme,
            typography = NexSendTypography,
            shapes = SoftShapes,
            content = content,
        )
    }
}
