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

@Immutable
data class NexSendExtendedColors(
    val isDark: Boolean,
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

private val WarmLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF3A6494),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD5E3F7),
    onPrimaryContainer = Color(0xFF102A47),
    secondary = Color(0xFFB84F35),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF6D9CF),
    onSecondaryContainer = Color(0xFF4A190C),
    tertiary = Color(0xFF56735B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD8EAD9),
    onTertiaryContainer = Color(0xFF162C1A),
    background = Color(0xFFEAE3D9),
    onBackground = Color(0xFF1C1915),
    surface = Color(0xFFF5F0E8),
    onSurface = Color(0xFF1C1915),
    surfaceVariant = Color(0xFFE2DAD0),
    onSurfaceVariant = Color(0xFF524B42),
    surfaceContainerLowest = Color(0xFFFCF9F5),
    surfaceContainerLow = Color(0xFFF3EDE4),
    surfaceContainer = Color(0xFFEDE5DA),
    surfaceContainerHigh = Color(0xFFE4DDD1),
    surfaceContainerHighest = Color(0xFFDAD2C5),
    outline = Color(0xFF7D7469),
    outlineVariant = Color(0xFFC9C0B4),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B)
)

private val WarmDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF9ECAFF),
    onPrimary = Color(0xFF00325A),
    primaryContainer = Color(0xFF1E4876),
    onPrimaryContainer = Color(0xFFD5E3F7),
    secondary = Color(0xFFFFB4A0),
    onSecondary = Color(0xFF5C1B09),
    secondaryContainer = Color(0xFF7B311D),
    onSecondaryContainer = Color(0xFFFFDAD0),
    tertiary = Color(0xFFB2CEB5),
    onTertiary = Color(0xFF1E3623),
    tertiaryContainer = Color(0xFF344D39),
    onTertiaryContainer = Color(0xFFCDEBD0),
    background = Color(0xFF13161B),
    onBackground = Color(0xFFECE7DF),
    surface = Color(0xFF1B1F26),
    onSurface = Color(0xFFECE7DF),
    surfaceVariant = Color(0xFF282E38),
    onSurfaceVariant = Color(0xFFC8C0B4),
    surfaceContainerLowest = Color(0xFF0F1216),
    surfaceContainerLow = Color(0xFF171B21),
    surfaceContainer = Color(0xFF1F242C),
    surfaceContainerHigh = Color(0xFF272D37),
    surfaceContainerHighest = Color(0xFF313844),
    outline = Color(0xFF938B80),
    outlineVariant = Color(0xFF444A54),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC)
)

private val AmoledDarkColorScheme: ColorScheme = WarmDarkColorScheme.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF0B0E12),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0B0E12),
    surfaceContainer = Color(0xFF12161D),
    surfaceContainerHigh = Color(0xFF1A2029),
    surfaceContainerHighest = Color(0xFF222934)
)

private fun lightExtendedColors() = NexSendExtendedColors(
    isDark = false,
    radarField = Color(0xFFF1EAE0),
    radarRing = Color(0xFFD6CEC2),
    tilePhotosBg = Color(0xFFD6E4F3),
    tilePhotosFg = Color(0xFF143150),
    tileVideosBg = Color(0xFFF3DDD6),
    tileVideosFg = Color(0xFF531E10),
    tileAudioBg = Color(0xFFDCEADF),
    tileAudioFg = Color(0xFF173620),
    tileDocsBg = Color(0xFFE5DFD5),
    tileDocsFg = Color(0xFF2C261E),
    tileAppsBg = Color(0xFFECE4D2),
    tileAppsFg = Color(0xFF3B2E16),
    tileArchivesBg = Color(0xFFDFDFEA),
    tileArchivesFg = Color(0xFF232442),
    heroReceiveBg = Color(0xFFF4EDE4),
    heroReceiveFg = Color(0xFF1D1A16),
    successBg = Color(0xFFD4EAD9),
    successFg = Color(0xFF133A1D),
    warningBg = Color(0xFFF6E3C6),
    warningFg = Color(0xFF4A2E07)
)

private fun darkExtendedColors() = NexSendExtendedColors(
    isDark = true,
    radarField = Color(0xFF182230),
    radarRing = Color(0xFF33445A),
    tilePhotosBg = Color(0xFF1E344D),
    tilePhotosFg = Color(0xFFD6E8FF),
    tileVideosBg = Color(0xFF45241C),
    tileVideosFg = Color(0xFFFFD8CD),
    tileAudioBg = Color(0xFF1E3727),
    tileAudioFg = Color(0xFFCDEED7),
    tileDocsBg = Color(0xFF2E2A25),
    tileDocsFg = Color(0xFFF1E8DC),
    tileAppsBg = Color(0xFF382E1C),
    tileAppsFg = Color(0xFFF8E5BD),
    tileArchivesBg = Color(0xFF27293D),
    tileArchivesFg = Color(0xFFDCDFFF),
    heroReceiveBg = Color(0xFF242B35),
    heroReceiveFg = Color(0xFFECE7DF),
    successBg = Color(0xFF1B3B25),
    successFg = Color(0xFFC4F1CE),
    warningBg = Color(0xFF412F12),
    warningFg = Color(0xFFFBE0B1)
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
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val context = LocalContext.current
    val normalized = themeMode.lowercase()
    val isDark = resolveIsDarkTheme(themeMode, systemDark)

    val colorScheme = when {
        normalized == "amoled" -> AmoledDarkColorScheme
        (normalized == "system" || normalized == "dynamic") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        isDark -> WarmDarkColorScheme
        else -> WarmLightColorScheme
    }

    val extended = if (isDark) darkExtendedColors() else lightExtendedColors()

    CompositionLocalProvider(LocalNexSendColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = NexSendTypography,
            content = content
        )
    }
}
