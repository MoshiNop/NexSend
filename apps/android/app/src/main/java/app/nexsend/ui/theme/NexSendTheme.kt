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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.R

/**
 * NexSend color language, shared with the desktop app:
 * - One primary color, iris (#5448E0), taken from the violet of the NexSend mark. It fills the
 *   main action, marks the selected item and tints the canvas very slightly.
 * - Flat surfaces on a faintly tinted canvas (#F3F1FA light, #121117 dark, #000000 AMOLED).
 *   Depth comes from tone, not from shadows or outlines.
 * - Seven quiet tones (lavender, butter, mint, peach, blush, pink, sky). Each is the card color
 *   with a little of its hue mixed in, so tiles follow the theme instead of staying pastel in
 *   the dark, and each has an ink of the same hue for the icon drawn on it.
 */
object SoftPalette {
    val Iris = Color(0xFF5448E0)
    val IrisDeep = Color(0xFF463BC9)
    val IrisBright = Color(0xFF6459EA)
    val OnlineDot = Color(0xFF2FB27A)
}

@Immutable
data class SoftColors(
    val isDark: Boolean,
    val isAmoled: Boolean,
    val canvas: Color,
    val card: Color,
    /** A quiet fill one step from the card: tracks, wells, unselected chips. */
    val muted: Color,
    /** Separates; never outlines a control. */
    val line: Color,
    /** Border of an outlined control. */
    val outline: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    /** The primary color as a fill. */
    val accent: Color,
    val onAccent: Color,
    /** The primary container: hero panels and the selected state. */
    val accentSoft: Color,
    val onAccentSoft: Color,
    /** The primary color as text or an icon on a surface. */
    val accentText: Color,
    val ok: Color,
    val okSoft: Color,
    val bad: Color,
    val badSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    /** A surface that contrasts with the canvas: toasts and other brief overlays. */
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
    lavender = Color(0xFF5A52C4),
    butter = Color(0xFF8F6400),
    mint = Color(0xFF1D7450),
    peach = Color(0xFFC2410C),
    blush = Color(0xFF4A5FC1),
    pink = Color(0xFFB0306F),
    sky = Color(0xFF2563A8),
)

private val DarkToneInks = ToneInks(
    lavender = Color(0xFFA9A3F5),
    butter = Color(0xFFE2B953),
    mint = Color(0xFF6FCFA2),
    peach = Color(0xFFFF9A63),
    blush = Color(0xFF9DB0FF),
    pink = Color(0xFFEC8FBF),
    sky = Color(0xFF7FB4EE),
)

private fun softColors(
    isDark: Boolean,
    isAmoled: Boolean,
    canvas: Color,
    card: Color,
    muted: Color,
    line: Color,
    outline: Color,
    accentSoft: Color,
    glowAlpha: Float,
): SoftColors {
    val inks = if (isDark) DarkToneInks else LightToneInks
    // How much of the hue goes into a tile. Dark surfaces need more to read as colored.
    val tint = if (isDark) 0.20f else 0.13f
    fun tone(ink: Color) = lerp(card, ink, tint)
    return SoftColors(
        isDark = isDark,
        isAmoled = isAmoled,
        canvas = canvas,
        card = card,
        muted = muted,
        line = line,
        outline = outline,
        ink = if (isDark) Color(0xFFECEAF3) else Color(0xFF1B1A22),
        ink2 = if (isDark) Color(0xFFA9A6BA) else Color(0xFF5F5C74),
        ink3 = if (isDark) Color(0xFF8A879C) else Color(0xFF75728A),
        accent = if (isDark) SoftPalette.IrisBright else SoftPalette.Iris,
        onAccent = Color.White,
        accentSoft = accentSoft,
        onAccentSoft = if (isDark) Color(0xFFE5E1FF) else Color(0xFF1D1470),
        accentText = if (isDark) Color(0xFFB5AFFF) else SoftPalette.IrisDeep,
        ok = if (isDark) Color(0xFF6CE9B2) else Color(0xFF17603F),
        okSoft = lerp(card, if (isDark) Color(0xFF2FB27A) else Color(0xFF1D7450), if (isDark) 0.20f else 0.12f),
        bad = if (isDark) Color(0xFFFDA29B) else Color(0xFFB42318),
        badSoft = lerp(card, if (isDark) Color(0xFFF04438) else Color(0xFFC8281C), if (isDark) 0.20f else 0.10f),
        warn = if (isDark) Color(0xFFE2B953) else Color(0xFF8F6400),
        warnSoft = lerp(card, if (isDark) Color(0xFFE2B953) else Color(0xFFB57F00), if (isDark) 0.20f else 0.14f),
        inverse = if (isDark) Color(0xFFECEAF3) else Color(0xFF2F2E3A),
        onInverse = if (isDark) Color(0xFF1B1A22) else Color(0xFFF3F1FA),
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
    )
}

val LightSoftColors = softColors(
    isDark = false,
    isAmoled = false,
    canvas = Color(0xFFF3F1FA),
    card = Color(0xFFFFFFFF),
    muted = Color(0xFFEAE7F6),
    line = Color(0xFFE3E0EE),
    outline = Color(0xFFCBC7DB),
    accentSoft = Color(0xFFE5E1FF),
    glowAlpha = 0.30f,
)

val DarkSoftColors = softColors(
    isDark = true,
    isAmoled = false,
    canvas = Color(0xFF121117),
    card = Color(0xFF1D1C25),
    muted = Color(0xFF302F3B),
    line = Color(0xFF31303D),
    outline = Color(0xFF4B495A),
    accentSoft = Color(0xFF322C7E),
    glowAlpha = 0.14f,
)

val AmoledSoftColors = softColors(
    isDark = true,
    isAmoled = true,
    canvas = Color(0xFF000000),
    card = Color(0xFF111017),
    muted = Color(0xFF24232E),
    line = Color(0xFF26252F),
    outline = Color(0xFF3D3B4B),
    accentSoft = Color(0xFF27226A),
    glowAlpha = 0.10f,
)

@OptIn(ExperimentalTextApi::class)
private fun variableJakarta(weight: FontWeight, style: FontStyle = FontStyle.Normal): Font =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Font(
            resId = if (style == FontStyle.Italic) R.font.jakarta_italic else R.font.jakarta,
            weight = weight,
            style = style,
            variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
        )
    } else {
        Font(
            resId = if (style == FontStyle.Italic) R.font.jakarta_italic else R.font.jakarta,
            weight = weight,
            style = style,
        )
    }

val Jakarta = FontFamily(
    variableJakarta(FontWeight.Normal),
    variableJakarta(FontWeight.Medium),
    variableJakarta(FontWeight.SemiBold),
    variableJakarta(FontWeight.Bold),
    variableJakarta(FontWeight.ExtraBold),
    variableJakarta(FontWeight.Normal, FontStyle.Italic),
    variableJakarta(FontWeight.SemiBold, FontStyle.Italic),
)

object SoftType {
    val headline = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Normal,
        fontSize = 34.sp,
        lineHeight = 37.5.sp,
        letterSpacing = (-0.85).sp,
    )
    val heroNumber = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 56.sp,
        lineHeight = 58.sp,
        letterSpacing = (-2.2).sp,
        fontFeatureSettings = "tnum",
    )
    val heroNumberUnit = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 28.sp,
        fontFeatureSettings = "tnum",
    )
    val sheetTitle = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.5).sp,
    )
    val tileTitle = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 19.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.38).sp,
    )
    val sectionTitle = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 17.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.2).sp,
    )
    val itemTitle = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    )
    val body = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )
    val button = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    )
    val buttonLarge = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 20.sp,
    )
    val chip = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    )
    val eyebrow = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    )
    val groupLabel = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.25.sp,
    )
    val meta = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
    val pill = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum",
    )
    val tab = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 14.sp,
    )
    val micro = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    )
    val codeDigit = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 26.sp,
        lineHeight = 30.sp,
        fontFeatureSettings = "tnum",
    )
    val mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    )
}

/**
 * Builds the signature NexSend Soft mixed-weight headline (Regular 400 + ExtraBold 800).
 */
fun softHeadline(regularPart: String, boldPart: String, trailingPart: String = ""): AnnotatedString =
    buildAnnotatedString {
        if (regularPart.isNotEmpty()) {
            withStyle(SpanStyle(fontWeight = FontWeight.Normal)) {
                append(regularPart)
            }
        }
        if (boldPart.isNotEmpty()) {
            withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) {
                append(boldPart)
            }
        }
        if (trailingPart.isNotEmpty()) {
            withStyle(SpanStyle(fontWeight = FontWeight.Normal)) {
                append(trailingPart)
            }
        }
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
    labelMedium = SoftType.pill,
    labelSmall = SoftType.micro,
)

private val SoftShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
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

fun resolveIsDarkTheme(themeMode: String, systemDark: Boolean): Boolean = when (themeMode.lowercase()) {
    "light" -> false
    "dark", "amoled" -> true
    else -> systemDark
}

fun resolveSoftColors(themeMode: String, systemDark: Boolean): SoftColors {
    val isAmoled = themeMode.equals("Amoled", ignoreCase = true)
    val isDark = resolveIsDarkTheme(themeMode, systemDark)
    return when {
        isAmoled -> AmoledSoftColors
        isDark -> DarkSoftColors
        else -> LightSoftColors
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
        outline = palette.outline,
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
    content: @Composable () -> Unit,
) {
    val palette = resolveSoftColors(themeMode, systemDark)
    val context = LocalContext.current
    val useDynamic = themeMode.equals("Dynamic", ignoreCase = true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val materialScheme = when {
        useDynamic && palette.isDark -> dynamicDarkColorScheme(context).copy(
            background = palette.canvas,
            surface = palette.card,
        )
        useDynamic -> dynamicLightColorScheme(context).copy(
            background = palette.canvas,
            surface = palette.card,
        )
        else -> softMaterialColorScheme(palette)
    }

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
