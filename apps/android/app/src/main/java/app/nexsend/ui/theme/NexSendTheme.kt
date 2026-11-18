package app.nexsend.ui.theme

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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.nexsend.R

/**
 * Clear Glass palette & typographic system:
 * - Living aurora sky-indigo light ground (`LightClear`) and midnight aurora dark ground (`DarkClear`),
 *   plus pure black OLED adaptation (`AmoledClear`) when the user picks AMOLED.
 * - Tonal pastel gradient cards (`LightTones` / `DarkTones`) with crisp white lit top-rim strokes.
 * - Expressive font pairing: Plus Jakarta Sans UI + hero display, Bricolage Grotesque screen titles,
 *   DM Serif Display collection titles, Fraunces serif accent, Doto dot-matrix punch.
 */
object Candy {
    val Tomato = Color(0xFFFF5B4F)
    val Tangerine = Color(0xFFFF9F0A)
    val Lemon = Color(0xFFFFC21A)
    val Lime = Color(0xFF34C759)
    val Mint = Color(0xFF00BFB3)
    val Sky = Color(0xFF0A84FF)
    val Grape = Color(0xFF5E5CE6)
    val Bubblegum = Color(0xFFFF4F8B)

    val Chip = Color(0xFFEEF27E)
    val InkBlue = Color(0xFF2C6DB5)

    val AccentCandidates = listOf(Sky, Grape, Bubblegum, Tomato, Tangerine, Lime, Mint)
}

enum class CardTone {
    Wash,
    Ice, Blush, Lavender, Honey, Sage, Peach,
    Blue, Violet, Rose, Moss, Gold, Dusk,
}

@Immutable
data class Tone(
    val fill: List<Color>,
    val shade: Color,
    val accent: Color,
    val edge: Color,
) {
    val darkTint: Boolean get() = shade == Color.White
}

@Immutable
data class ClearColors(
    val isDark: Boolean,
    val isAmoled: Boolean,
    val wall: List<Color>,
    val blooms: List<Pair<Color, Float>>,
    val ink: Color,
    val muted: Color,
    val glass: Color,
    val frost: Color,
    val hair: Color,
    val rim: Color,
    val tile: Color,
    val tones: Map<CardTone, Tone>,
    val tileColors: List<Color>,
)

val LightTones: Map<CardTone, Tone> = mapOf(
    CardTone.Wash to Tone(listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.24f)), Color(0xFFCBD8EA), Color(0xFF36455E), Color.White.copy(alpha = 0.72f)),
    CardTone.Ice to Tone(listOf(Color(0xFFCDEEF7), Color(0xFFADE0EE)), Color(0xFFA2C9DC), Color(0xFF147494), Color.White.copy(alpha = 0.78f)),
    CardTone.Blush to Tone(listOf(Color(0xFFFADBE2), Color(0xFFF3C5D0)), Color(0xFFE3B1BE), Color(0xFF9C3052), Color.White.copy(alpha = 0.78f)),
    CardTone.Lavender to Tone(listOf(Color(0xFFE8DEF8), Color(0xFFD6C9EE)), Color(0xFFC3B4DF), Color(0xFF514394), Color.White.copy(alpha = 0.78f)),
    CardTone.Honey to Tone(listOf(Color(0xFFFEECC4), Color(0xFFF9DD9E)), Color(0xFFE9CA8B), Color(0xFF8C6214), Color.White.copy(alpha = 0.78f)),
    CardTone.Sage to Tone(listOf(Color(0xFFDCF2E0), Color(0xFFC4E5CB)), Color(0xFFB3D5BA), Color(0xFF237039), Color.White.copy(alpha = 0.78f)),
    CardTone.Peach to Tone(listOf(Color(0xFFFDE0CE), Color(0xFFF7CBB1)), Color(0xFFE8B79D), Color(0xFFA0481E), Color.White.copy(alpha = 0.78f)),
    CardTone.Blue to Tone(listOf(Color(0xFF3A8CF2), Color(0xFF2166CC)), Color.White, Color.White, Color.White.copy(alpha = 0.34f)),
    CardTone.Violet to Tone(listOf(Color(0xFF9A66E0), Color(0xFF6B3EC0)), Color.White, Color.White, Color.White.copy(alpha = 0.34f)),
    CardTone.Rose to Tone(listOf(Color(0xFFF0557A), Color(0xFFC93055)), Color.White, Color.White, Color.White.copy(alpha = 0.34f)),
    CardTone.Moss to Tone(listOf(Color(0xFF3CA35E), Color(0xFF227B43)), Color.White, Color.White, Color.White.copy(alpha = 0.34f)),
    CardTone.Gold to Tone(listOf(Color(0xFFF7B924), Color(0xFFD9940B)), Color.White, Color.White, Color.White.copy(alpha = 0.34f)),
    CardTone.Dusk to Tone(listOf(Color(0xFFF58240), Color(0xFFD15C1C)), Color.White, Color.White, Color.White.copy(alpha = 0.34f)),
)

val DarkTones: Map<CardTone, Tone> = mapOf(
    CardTone.Wash to Tone(listOf(Color(0xFF222848).copy(alpha = 0.62f), Color(0xFF171B34).copy(alpha = 0.46f)), Color(0xFF5668A8), Color(0xFFB0BCFF), Color.White.copy(alpha = 0.14f)),
    CardTone.Ice to Tone(listOf(Color(0xFF123244), Color(0xFF0A202E)), Color(0xFF2A97CC), Color(0xFF72D6EE), Color(0xFF38BDF8).copy(alpha = 0.24f)),
    CardTone.Blush to Tone(listOf(Color(0xFF3C192A), Color(0xFF280D1B)), Color(0xFFCF4878), Color(0xFFF49BB4), Color(0xFFF472B6).copy(alpha = 0.22f)),
    CardTone.Lavender to Tone(listOf(Color(0xFF291D48), Color(0xFF1A1132)), Color(0xFF836AE0), Color(0xFFC4B0F8), Color(0xFFA78BFA).copy(alpha = 0.24f)),
    CardTone.Honey to Tone(listOf(Color(0xFF3A2C0F), Color(0xFF261C08)), Color(0xFFCC992E), Color(0xFFF7CF68), Color(0xFFFBBF24).copy(alpha = 0.24f)),
    CardTone.Sage to Tone(listOf(Color(0xFF133622), Color(0xFF0B2214)), Color(0xFF32A05E), Color(0xFF7CE09C), Color(0xFF34D399).copy(alpha = 0.22f)),
    CardTone.Peach to Tone(listOf(Color(0xFF3F2114), Color(0xFF2A140B)), Color(0xFFD66E44), Color(0xFFF8AC86), Color(0xFFFB923C).copy(alpha = 0.22f)),
    CardTone.Blue to Tone(listOf(Color(0xFF2465CC), Color(0xFF174494)), Color.White, Color.White, Color(0xFF60A5FA).copy(alpha = 0.30f)),
    CardTone.Violet to Tone(listOf(Color(0xFF6B3EC0), Color(0xFF472491)), Color.White, Color.White, Color(0xFFA78BFA).copy(alpha = 0.30f)),
    CardTone.Rose to Tone(listOf(Color(0xFFC93055), Color(0xFF8E1B3A)), Color.White, Color.White, Color(0xFFF472B6).copy(alpha = 0.30f)),
    CardTone.Moss to Tone(listOf(Color(0xFF227B43), Color(0xFF13542C)), Color.White, Color.White, Color(0xFF34D399).copy(alpha = 0.30f)),
    CardTone.Gold to Tone(listOf(Color(0xFFCC8B08), Color(0xFF945E02)), Color.White, Color.White, Color(0xFFFBBF24).copy(alpha = 0.30f)),
    CardTone.Dusk to Tone(listOf(Color(0xFFCC5818), Color(0xFF94360B)), Color.White, Color.White, Color(0xFFFB923C).copy(alpha = 0.30f)),
)

val LightClear = ClearColors(
    isDark = false,
    isAmoled = false,
    wall = listOf(Color(0xFF9AB4DC), Color(0xFFB3C5E8), Color(0xFFA8BEE3)),
    blooms = listOf(
        Color(0xFFCDF2F3) to 0.62f,
        Color(0xFFD9C3F4) to 0.58f,
        Color(0xFFF7BEDD) to 0.36f,
        Color(0xFF8AA4D7) to 0.42f,
        Color(0xFFFFFFFF) to 0.20f,
    ),
    ink = Color(0xFF172033),
    muted = Color(0xFF172033).copy(alpha = 0.54f),
    glass = Color.White.copy(alpha = 0.26f),
    frost = Color(0xFFF3F6FC).copy(alpha = 0.82f),
    hair = Color(0xFF172033).copy(alpha = 0.08f),
    rim = Color.White.copy(alpha = 0.70f),
    tile = Color(0xFFE7EEF9),
    tones = LightTones,
    tileColors = listOf(Color(0xFFFF6D8A), Candy.Sky, Candy.Mint, Candy.Tangerine, Candy.Lime, Candy.Grape, Candy.Tomato, Candy.InkBlue),
)

val DarkClear = ClearColors(
    isDark = true,
    isAmoled = false,
    wall = listOf(Color(0xFF0A0B1E), Color(0xFF14123A), Color(0xFF0B1030)),
    blooms = listOf(
        Color(0xFF1E6FD9) to 0.46f,
        Color(0xFF7C3AED) to 0.52f,
        Color(0xFFD62C86) to 0.26f,
        Color(0xFF3B4FD8) to 0.42f,
        Color(0xFFA5B4FF) to 0.07f,
    ),
    ink = Color(0xFFEEF1FF),
    muted = Color(0xFFEEF1FF).copy(alpha = 0.58f),
    glass = Color(0xFFC9D2FF).copy(alpha = 0.11f),
    frost = Color(0xFF1A1B3C).copy(alpha = 0.90f),
    hair = Color.White.copy(alpha = 0.10f),
    rim = Color.White.copy(alpha = 0.26f),
    tile = Color(0xFF282B54),
    tones = DarkTones,
    tileColors = listOf(Color(0xFFFF6D8A), Candy.Sky, Candy.Mint, Candy.Tangerine, Candy.Lime, Candy.Grape, Candy.Tomato, Candy.InkBlue),
)

val AmoledClear = DarkClear.copy(
    isAmoled = true,
    wall = listOf(Color.Black, Color.Black, Color.Black),
    blooms = emptyList(),
    glass = Color(0xFF151722).copy(alpha = 0.76f),
    frost = Color(0xFF0C0E18).copy(alpha = 0.94f),
    rim = Color.White.copy(alpha = 0.20f),
    tile = Color(0xFF141624),
)

fun CardTone.resolve(c: ClearColors): Tone = c.tones[this] ?: c.tones.getValue(CardTone.Wash)

val Jakarta = FontFamily(
    Font(R.font.jakarta, FontWeight.Light),
    Font(R.font.jakarta, FontWeight.Normal),
    Font(R.font.jakarta, FontWeight.Medium),
    Font(R.font.jakarta, FontWeight.SemiBold),
    Font(R.font.jakarta, FontWeight.Bold),
    Font(R.font.jakarta, FontWeight.ExtraBold),
    Font(R.font.jakarta_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.jakarta_italic, FontWeight.SemiBold, FontStyle.Italic),
)

val Doto = FontFamily(Font(R.font.doto, FontWeight.Bold))

val Serif = FontFamily(
    Font(R.font.dm_serif, FontWeight.Normal),
    Font(R.font.dm_serif_italic, FontWeight.Normal, FontStyle.Italic),
)

val Fraunces = FontFamily(
    Font(R.font.fraunces, FontWeight.SemiBold),
    Font(R.font.fraunces, FontWeight.Bold),
)

val Bricolage = FontFamily(
    Font(R.font.bricolage, FontWeight.Bold),
    Font(R.font.bricolage, FontWeight.ExtraBold),
)

object ClearType {
    val hero = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-0.8).sp)
    val heading = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 29.sp, letterSpacing = (-0.4).sp)
    val group = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 25.sp, letterSpacing = (-0.3).sp)
    val card = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 22.sp, letterSpacing = (-0.2).sp)
    val item = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 21.sp)
    val body = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp)
    val sub = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
    val chip = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, lineHeight = 16.sp)
    val label = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 15.sp, letterSpacing = 0.2.sp)
    val hint = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Normal, fontSize = 11.sp, lineHeight = 14.sp)
    val fine = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Normal, fontSize = 9.5.sp, lineHeight = 11.5.sp)
    val num = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum")

    val action = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Medium, fontSize = 12.5.sp, lineHeight = 16.sp)
    val cardHeadline = TextStyle(fontFamily = Jakarta, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 23.sp, letterSpacing = (-0.4).sp)
    val shelfName = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Normal, fontSize = 24.sp, lineHeight = 28.sp)
    val bricolage = TextStyle(fontFamily = Bricolage, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, lineHeight = 28.sp, letterSpacing = (-0.6).sp)
    val dotoHeadline = TextStyle(fontFamily = Doto, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 23.sp, letterSpacing = 0.2.sp)
}

fun TextStyle.glowing(isDark: Boolean): TextStyle =
    if (isDark) this else copy(shadow = Shadow(color = Color.White.copy(alpha = 0.55f), offset = Offset(0f, 3f), blurRadius = 18f))

val LocalClearColors = staticCompositionLocalOf { LightClear }

val clear: ClearColors
    @Composable @ReadOnlyComposable get() = LocalClearColors.current

/**
 * Legacy semantic palette alias retained alongside `clear` so domain widgets (e.g. file category
 * badges, radar rings, status banners) read crisp Clear tokens in both light and dark modes.
 */
@Immutable
data class NexSendExtendedColors(
    val isDark: Boolean,
    val isAmoled: Boolean,
    val radarField: Color,
    val radarRing: Color,
    val tilePhotosBg: Color,
    val tilePhotosFg: Color,
    val tileVideosBg: Color,
    val tileVideosFg: Color,
    val tileAudioBg: Color,
    val tileAudioFg: Color,
    val tileDocsBg: Color,
    val tileDocsFg: Color,
    val tileAppsBg: Color,
    val tileAppsFg: Color,
    val tileArchivesBg: Color,
    val tileArchivesFg: Color,
    val heroReceiveBg: Color,
    val heroReceiveFg: Color,
    val successBg: Color,
    val successFg: Color,
    val warningBg: Color,
    val warningFg: Color,
)

private val ShowcaseExtendedLight = NexSendExtendedColors(
    isDark = false,
    isAmoled = false,
    radarField = Color(0xFFCDEEF7),
    radarRing = Candy.Sky.copy(alpha = 0.24f),
    tilePhotosBg = Candy.Bubblegum.copy(alpha = 0.14f),
    tilePhotosFg = Color(0xFFB41E5A),
    tileVideosBg = Candy.Sky.copy(alpha = 0.14f),
    tileVideosFg = Color(0xFF0A5AC2),
    tileAudioBg = Candy.Tangerine.copy(alpha = 0.15f),
    tileAudioFg = Color(0xFFA0481E),
    tileDocsBg = Candy.Grape.copy(alpha = 0.14f),
    tileDocsFg = Color(0xFF473EB0),
    tileAppsBg = Candy.Lime.copy(alpha = 0.15f),
    tileAppsFg = Color(0xFF1A7336),
    tileArchivesBg = Candy.Mint.copy(alpha = 0.15f),
    tileArchivesFg = Color(0xFF0C7470),
    heroReceiveBg = LightTones.getValue(CardTone.Honey).fill.first(),
    heroReceiveFg = LightTones.getValue(CardTone.Honey).accent,
    successBg = Color(0xFFDCF2E0),
    successFg = Color(0xFF1C6F35),
    warningBg = Color(0xFFFEECC4),
    warningFg = Color(0xFF8C5314),
)

private val ShowcaseExtendedDark = NexSendExtendedColors(
    isDark = true,
    isAmoled = false,
    radarField = Color(0xFF123244),
    radarRing = Color(0xFF60A5FA).copy(alpha = 0.28f),
    tilePhotosBg = Candy.Bubblegum.copy(alpha = 0.20f),
    tilePhotosFg = Color(0xFFF9A8D4),
    tileVideosBg = Candy.Sky.copy(alpha = 0.22f),
    tileVideosFg = Color(0xFF93C5FD),
    tileAudioBg = Candy.Tangerine.copy(alpha = 0.20f),
    tileAudioFg = Color(0xFFFDBA74),
    tileDocsBg = Candy.Grape.copy(alpha = 0.22f),
    tileDocsFg = Color(0xFFC4B5FD),
    tileAppsBg = Candy.Lime.copy(alpha = 0.20f),
    tileAppsFg = Color(0xFF86EFAC),
    tileArchivesBg = Candy.Mint.copy(alpha = 0.20f),
    tileArchivesFg = Color(0xFF5EEAD4),
    heroReceiveBg = DarkTones.getValue(CardTone.Honey).fill.first(),
    heroReceiveFg = DarkTones.getValue(CardTone.Honey).accent,
    successBg = Color(0xFF133622),
    successFg = Color(0xFF7CE09C),
    warningBg = Color(0xFF3A2C0F),
    warningFg = Color(0xFFF7CF68),
)

val LocalNexSendColors = staticCompositionLocalOf { ShowcaseExtendedLight }

val NexSendTypography = Typography(
    displaySmall = ClearType.hero,
    headlineMedium = ClearType.heading,
    titleLarge = ClearType.group,
    titleMedium = ClearType.card,
    titleSmall = ClearType.item,
    bodyLarge = ClearType.item,
    bodyMedium = ClearType.body,
    bodySmall = ClearType.sub,
    labelLarge = ClearType.chip,
    labelMedium = ClearType.label,
    labelSmall = ClearType.hint,
)

private val ClearShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private fun clearMaterialScheme(c: ClearColors, accent: Color): ColorScheme =
    if (c.isDark) {
        darkColorScheme(
            primary = accent,
            onPrimary = Color.White,
            primaryContainer = accent.copy(alpha = 0.22f),
            onPrimaryContainer = Color.White,
            secondary = Candy.Grape,
            onSecondary = Color.White,
            secondaryContainer = Color(0xFF291D48),
            onSecondaryContainer = Color(0xFFC4B0F8),
            tertiary = Candy.Mint,
            onTertiary = Color.White,
            background = if (c.isAmoled) Color.Black else c.wall.first(),
            onBackground = c.ink,
            surface = if (c.isAmoled) Color.Black else Color(0xFF141634),
            onSurface = c.ink,
            surfaceVariant = c.tile,
            onSurfaceVariant = c.muted,
            surfaceContainerLowest = if (c.isAmoled) Color.Black else Color(0xFF0E1028),
            surfaceContainerLow = if (c.isAmoled) Color(0xFF0A0B12) else Color(0xFF16193A),
            surfaceContainer = if (c.isAmoled) Color(0xFF121420) else Color(0xFF1D2044),
            surfaceContainerHigh = if (c.isAmoled) Color(0xFF1A1D2D) else Color(0xFF262A52),
            outline = c.hair,
            outlineVariant = c.rim,
            error = Color(0xFFF87171),
            onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = Color.White,
            primaryContainer = Color(0xFFCDEEF7),
            onPrimaryContainer = Color(0xFF147494),
            secondary = Candy.Grape,
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFE8DEF8),
            onSecondaryContainer = Color(0xFF514394),
            tertiary = Candy.Mint,
            onTertiary = Color.White,
            background = c.wall.first(),
            onBackground = c.ink,
            surface = Color(0xFFF3F6FC),
            onSurface = c.ink,
            surfaceVariant = c.tile,
            onSurfaceVariant = c.muted,
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFF3F6FC),
            surfaceContainer = Color(0xFFE7EEF9),
            surfaceContainerHigh = Color(0xFFDDE6F5),
            outline = c.hair,
            outlineVariant = c.rim,
            error = Color(0xFFD92D20),
            onError = Color.White,
        )
    }

fun resolveIsDarkTheme(themeMode: String, systemDark: Boolean): Boolean =
    when (themeMode.trim()) {
        "Light" -> false
        "Dark", "Amoled" -> true
        else -> systemDark
    }

@Composable
fun NexSendTheme(
    themeMode: String = "System",
    accent: Color = Candy.Sky,
    reduceMotionOverride: Boolean = false,
    enableHaptics: Boolean = true,
    systemDark: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(context) {
        app.nexsend.ui.glass.GlassSettings.load(context)
        app.nexsend.ui.glass.MotionSettings.load(context)
    }
    val motionPolicy = app.nexsend.ui.glass.rememberMotionPolicy(context, userReduceMotion = reduceMotionOverride)
    val trimmedMode = themeMode.trim()
    val darkTheme = resolveIsDarkTheme(trimmedMode, systemDark)
    val isAmoled = trimmedMode.equals("Amoled", ignoreCase = true)
    val useDynamic = (trimmedMode.isEmpty() || trimmedMode == "System" || trimmedMode == "Dynamic") &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val clearColors = when {
        isAmoled -> AmoledClear
        darkTheme -> DarkClear
        else -> LightClear
    }
    val extendedColors = if (darkTheme) {
        ShowcaseExtendedDark.copy(isAmoled = isAmoled)
    } else {
        ShowcaseExtendedLight
    }

    val baseScheme = clearMaterialScheme(clearColors, accent)
    val colorScheme = if (useDynamic) {
        val dyn = runCatching {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }.getOrNull()
        if (dyn != null) {
            baseScheme.copy(
                primary = dyn.primary,
                onPrimary = dyn.onPrimary,
                secondary = dyn.secondary,
            )
        } else {
            baseScheme
        }
    } else {
        baseScheme
    }

    app.nexsend.ui.glass.ProvideGlassHaptics(enabled = enableHaptics) {
        app.nexsend.ui.glass.ProvideMotionPolicy(motionPolicy) {
            CompositionLocalProvider(
                LocalClearColors provides clearColors,
                LocalNexSendColors provides extendedColors,
                app.nexsend.ui.glass.LocalGlassLuminance provides app.nexsend.ui.glass.GlassLuminance(
                    if (clearColors.isDark) 0.16f else 0.82f,
                ),
            ) {
                MaterialTheme(
                    colorScheme = colorScheme,
                    typography = NexSendTypography,
                    shapes = ClearShapes,
                    content = content,
                )
            }
        }
    }
}
