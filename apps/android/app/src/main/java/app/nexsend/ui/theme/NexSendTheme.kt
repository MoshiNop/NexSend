package app.nexsend.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

import app.nexsend.ui.design.LocalMotionPolicy
import app.nexsend.ui.design.rememberMotionPolicy

@Immutable
data class NexSendExtendedColors(
    val isDark: Boolean,
    val isAmoled: Boolean = false,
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
    val warningFg: Color
)

val LocalNexSendColors = staticCompositionLocalOf {
    lightExtendedColors()
}

private val ShowcaseLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF1663FF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCEAFF),
    onPrimaryContainer = Color(0xFF0E2961),
    secondary = Color(0xFF4A8CFF),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8F1FF),
    onSecondaryContainer = Color(0xFF12367A),
    tertiary = Color(0xFF0A7C64),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD6F5EE),
    onTertiaryContainer = Color(0xFF063D31),
    background = Color(0xFFEEF4FF),
    onBackground = Color(0xFF0F1B33),
    surface = Color(0xFFF7FAFF),
    onSurface = Color(0xFF0F1B33),
    surfaceVariant = Color(0xFFE3ECFD),
    onSurfaceVariant = Color(0xFF4C5E7D),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F8FF),
    surfaceContainer = Color(0xFFEAF1FF),
    surfaceContainerHigh = Color(0xFFDFEAFF),
    surfaceContainerHighest = Color(0xFFD3E2FF),
    outline = Color(0xFF7B93BC),
    outlineVariant = Color(0xFFCCDCFA),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF5F1414)
)

private val ShowcaseDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF4F93FF),
    onPrimary = Color(0xFF03193F),
    primaryContainer = Color(0xFF16336B),
    onPrimaryContainer = Color(0xFFDCEAFF),
    secondary = Color(0xFF7BB1FF),
    onSecondary = Color(0xFF07224E),
    secondaryContainer = Color(0xFF1D3E78),
    onSecondaryContainer = Color(0xFFE3EFFF),
    tertiary = Color(0xFF5EEAD4),
    onTertiary = Color(0xFF04302A),
    tertiaryContainer = Color(0xFF0D4F45),
    onTertiaryContainer = Color(0xFFCBFBF1),
    background = Color(0xFF080E1E),
    onBackground = Color(0xFFEFF4FF),
    surface = Color(0xFF101A33),
    onSurface = Color(0xFFEFF4FF),
    surfaceVariant = Color(0xFF1A284A),
    onSurfaceVariant = Color(0xFF9AB0D4),
    surfaceContainerLowest = Color(0xFF060B18),
    surfaceContainerLow = Color(0xFF0D152B),
    surfaceContainer = Color(0xFF131E3C),
    surfaceContainerHigh = Color(0xFF1B2950),
    surfaceContainerHighest = Color(0xFF233564),
    outline = Color(0xFF5F78A8),
    outlineVariant = Color(0xFF283C6C),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2)
)

private val AmoledDarkColorScheme: ColorScheme = ShowcaseDarkColorScheme.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF060608),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF07070A),
    surfaceContainer = Color(0xFF0C0D12),
    surfaceContainerHigh = Color(0xFF13151C),
    surfaceContainerHighest = Color(0xFF1B1E28),
    outlineVariant = Color(0xFF232736)
)

private fun lightExtendedColors() = NexSendExtendedColors(
    isDark = false,
    radarField = Color(0xFFE8F1FF),
    radarRing = Color(0xFFBFD7FF),
    tilePhotosBg = Color(0xFFDDEAFF),
    tilePhotosFg = Color(0xFF1448B8),
    tileVideosBg = Color(0xFFEAE5FF),
    tileVideosFg = Color(0xFF5835D4),
    tileAudioBg = Color(0xFFD6F5EE),
    tileAudioFg = Color(0xFF0A7C64),
    tileDocsBg = Color(0xFFFEF1D6),
    tileDocsFg = Color(0xFFA45B08),
    tileAppsBg = Color(0xFFDCF7E6),
    tileAppsFg = Color(0xFF117440),
    tileArchivesBg = Color(0xFFE3EAF7),
    tileArchivesFg = Color(0xFF314873),
    heroReceiveBg = Color(0xFFF4F8FF),
    heroReceiveFg = Color(0xFF0F1B33),
    successBg = Color(0xFFDCFCE7),
    successFg = Color(0xFF15803D),
    warningBg = Color(0xFFFEF3C7),
    warningFg = Color(0xFFB45309)
)

private fun darkExtendedColors() = NexSendExtendedColors(
    isDark = true,
    radarField = Color(0xFF121D3A),
    radarRing = Color(0xFF28437C),
    tilePhotosBg = Color(0xFF172C57),
    tilePhotosFg = Color(0xFF93C5FD),
    tileVideosBg = Color(0xFF2C1E59),
    tileVideosFg = Color(0xFFC4B5FD),
    tileAudioBg = Color(0xFF113936),
    tileAudioFg = Color(0xFF5EEAD4),
    tileDocsBg = Color(0xFF3F2D15),
    tileDocsFg = Color(0xFFFCD34D),
    tileAppsBg = Color(0xFF153B27),
    tileAppsFg = Color(0xFF86EFAC),
    tileArchivesBg = Color(0xFF1F2B47),
    tileArchivesFg = Color(0xFFBAE6FD),
    heroReceiveBg = Color(0xFF142142),
    heroReceiveFg = Color(0xFFEFF4FF),
    successBg = Color(0xFF143A26),
    successFg = Color(0xFF4ADE80),
    warningBg = Color(0xFF3F2A10),
    warningFg = Color(0xFFFBBF24)
)

private fun amoledExtendedColors() = darkExtendedColors().copy(
    isDark = true,
    isAmoled = true,
    radarField = Color(0xFF05070B),
    radarRing = Color(0xFF1C2538),
    heroReceiveBg = Color(0xFF0A0C12)
)

val NexSendTypography = Typography(
    displaySmall = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium)
)

fun resolveIsDarkTheme(themeMode: String, systemDark: Boolean): Boolean =
    when (themeMode.lowercase()) {
        "dark", "amoled" -> true
        "light" -> false
        else -> systemDark
    }

@Composable
fun NexSendTheme(
    themeMode: String,
    reduceMotionOverride: Boolean = false,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val context = LocalContext.current
    val normalized = themeMode.lowercase()
    val isDark = resolveIsDarkTheme(themeMode, systemDark)
    val motionPolicy = rememberMotionPolicy(userReduceMotion = reduceMotionOverride)

    val colorScheme = when {
        normalized == "amoled" -> AmoledDarkColorScheme
        normalized == "dynamic" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        isDark -> ShowcaseDarkColorScheme
        else -> ShowcaseLightColorScheme
    }

    val extended = when {
        normalized == "amoled" -> amoledExtendedColors()
        isDark -> darkExtendedColors()
        else -> lightExtendedColors()
    }

    CompositionLocalProvider(
        LocalNexSendColors provides extended,
        LocalMotionPolicy provides motionPolicy
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = NexSendTypography,
            content = content
        )
    }
}
