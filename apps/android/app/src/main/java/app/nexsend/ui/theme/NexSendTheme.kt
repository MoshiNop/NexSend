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
 * NexSend Soft Design System Palette:
 * - Warm paper canvas (#F6F1EC) and warm charcoal dark canvas (#14110F) plus pure OLED AMOLED.
 * - Crisp elevated white/warm-dark cards (#FFFFFF / #221E1C) with clean hairline separation.
 * - Solid pastel semantic blocks (Lavender = Send/Web, Butter = Receive/Hotspot, Mint = Wi-Fi/Room,
 *   Peach = Active Transfer/Identity, Blush = Secondary, Sky = Files/Clipboard, Pink = Media)
 *   that preserve their vivid pastel fill and deep ink (#1E1B1A) in both light and dark modes.
 * - Single vibrant action orange (#E8590C) for primary send/accept/toggle emphasis.
 */
object SoftPalette {
    // Fixed ink used on top of vivid pastel cards in both light & dark modes
    val OnPastelInk = Color(0xFF1E1B1A)
    val OnPastelSub = Color(0xB81E1B1A) // 72% opacity

    // Primary action & highlight accents
    val Orange = Color(0xFFE8590C)
    val Yellow = Color(0xFFFDBA2D)
    val OnlineDot = Color(0xFF2FB27A)

    // Solid pastel blocks (stay consistent across light and dark modes)
    val Lavender = Color(0xFFC9CEFB)
    val Butter = Color(0xFFF6DA72)
    val Mint = Color(0xFFC4E3D6)
    val Peach = Color(0xFFFFD8BE)
    val Blush = Color(0xFFEEDCD1)
    val Pink = Color(0xFFF7D2E7)
    val Sky = Color(0xFFCBE0F7)

    // Deep tonal foreground accents paired with pastels & storage bars
    val DeepPink = Color(0xFFE58AC8)
    val Brown = Color(0xFF5A3B33)
    val Sage = Color(0xFF6B7B22)
    val Indigo = Color(0xFF4A45B5)
    val Plum = Color(0xFF9B3C78)
    val Cobalt = Color(0xFF2B5B9A)
    val Ochre = Color(0xFF7A5B00)
    val Cocoa = Color(0xFF7A4A3A)

    // Semantic statuses
    val Ok = Color(0xFF2B7A57)
    val Bad = Color(0xFFC0392B)
}

@Immutable
data class SoftColors(
    val isDark: Boolean,
    val isAmoled: Boolean,
    val canvas: Color,
    val card: Color,
    val muted: Color,
    val line: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    val fill: Color,
    val onFill: Color,
    val darkCard: Color,
    val orange: Color,
    val orangeSoft: Color,
    val yellow: Color,
    val ok: Color,
    val okSoft: Color,
    val bad: Color,
    val badSoft: Color,
    val glowAlpha: Float,
)

val LightSoftColors = SoftColors(
    isDark = false,
    isAmoled = false,
    canvas = Color(0xFFF6F1EC),
    card = Color(0xFFFFFFFF),
    muted = Color(0xFFEDE7E1),
    line = Color(0xFFE9E2DB),
    ink = Color(0xFF1E1B1A),
    ink2 = Color(0xFF6F6963),
    ink3 = Color(0xFFA39C95),
    fill = Color(0xFF1E1B1A),
    onFill = Color(0xFFFFFFFF),
    darkCard = Color(0xFF1E1B1A),
    orange = SoftPalette.Orange,
    orangeSoft = Color(0xFFFFE3D1),
    yellow = SoftPalette.Yellow,
    ok = SoftPalette.Ok,
    okSoft = Color(0xFFDAF0E5),
    bad = SoftPalette.Bad,
    badSoft = Color(0xFFFBE1DC),
    glowAlpha = 0.38f,
)

val DarkSoftColors = SoftColors(
    isDark = true,
    isAmoled = false,
    canvas = Color(0xFF14110F),
    card = Color(0xFF221E1C),
    muted = Color(0xFF2E2926),
    line = Color(0xFF332E2B),
    ink = Color(0xFFF6F1EC),
    ink2 = Color(0xFFB3ACA5),
    ink3 = Color(0xFF7D766F),
    fill = Color(0xFFF6F1EC),
    onFill = Color(0xFF1E1B1A),
    darkCard = Color(0xFF2B2623),
    orange = SoftPalette.Orange,
    orangeSoft = Color(0xFF3A2418),
    yellow = SoftPalette.Yellow,
    ok = Color(0xFF56C596),
    okSoft = Color(0xFF1F3A2D),
    bad = Color(0xFFF07167),
    badSoft = Color(0xFF3E211D),
    glowAlpha = 0.14f,
)

val AmoledSoftColors = DarkSoftColors.copy(
    isAmoled = true,
    canvas = Color(0xFF000000),
    card = Color(0xFF161412),
    muted = Color(0xFF221E1C),
    line = Color(0xFF2C2724),
    darkCard = Color(0xFF1E1B19),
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
        fontWeight = FontWeight.Medium,
        fontSize = 72.sp,
        lineHeight = 72.sp,
        letterSpacing = (-3.6).sp,
        fontFeatureSettings = "tnum",
    )
    val heroNumberUnit = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.Medium,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        fontFeatureSettings = "tnum",
    )
    val wormholeCode = TextStyle(
        fontFamily = Jakarta,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = 0.8.sp,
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
        fontSize = 10.5.sp,
        lineHeight = 13.sp,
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
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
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

private fun softMaterialColorScheme(palette: SoftColors): ColorScheme = if (palette.isDark) {
    darkColorScheme(
        primary = palette.orange,
        onPrimary = Color.White,
        primaryContainer = palette.orangeSoft,
        onPrimaryContainer = palette.ink,
        secondary = SoftPalette.Lavender,
        onSecondary = SoftPalette.OnPastelInk,
        secondaryContainer = palette.muted,
        onSecondaryContainer = palette.ink,
        tertiary = SoftPalette.Mint,
        onTertiary = SoftPalette.OnPastelInk,
        background = palette.canvas,
        onBackground = palette.ink,
        surface = palette.card,
        onSurface = palette.ink,
        surfaceVariant = palette.muted,
        onSurfaceVariant = palette.ink2,
        surfaceContainerLowest = palette.canvas,
        surfaceContainerLow = palette.card,
        surfaceContainer = palette.card,
        surfaceContainerHigh = palette.muted,
        surfaceContainerHighest = palette.muted,
        outline = palette.line,
        outlineVariant = palette.line,
        error = palette.bad,
        onError = Color.White,
        errorContainer = palette.badSoft,
        onErrorContainer = palette.bad,
    )
} else {
    lightColorScheme(
        primary = palette.orange,
        onPrimary = Color.White,
        primaryContainer = palette.orangeSoft,
        onPrimaryContainer = SoftPalette.Orange,
        secondary = SoftPalette.Lavender,
        onSecondary = SoftPalette.OnPastelInk,
        secondaryContainer = palette.muted,
        onSecondaryContainer = palette.ink,
        tertiary = SoftPalette.Mint,
        onTertiary = SoftPalette.OnPastelInk,
        background = palette.canvas,
        onBackground = palette.ink,
        surface = palette.card,
        onSurface = palette.ink,
        surfaceVariant = palette.muted,
        onSurfaceVariant = palette.ink2,
        surfaceContainerLowest = palette.card,
        surfaceContainerLow = palette.canvas,
        surfaceContainer = palette.card,
        surfaceContainerHigh = palette.muted,
        surfaceContainerHighest = palette.muted,
        outline = palette.line,
        outlineVariant = palette.line,
        error = palette.bad,
        onError = Color.White,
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
