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
import app.nexsend.ui.design.LocalHapticsEnabled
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
    buildExtendedColors(ShowcaseLightColorScheme, isDark = false, isAmoled = false)
}

private val ShowcaseLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF1663FF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCEAFF),
    onPrimaryContainer = Color(0xFF0E2961),
    secondary = Color(0xFF3E68A8),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD9E6FF),
    onSecondaryContainer = Color(0xFF0E254D),
    tertiary = Color(0xFF0A7C64),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD6F5EE),
    onTertiaryContainer = Color(0xFF063D31),
    background = Color(0xFFF6F8FC),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFFAFCFF),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE3EAF6),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F6FC),
    surfaceContainer = Color(0xFFEBF1FA),
    surfaceContainerHigh = Color(0xFFE2EBF7),
    surfaceContainerHighest = Color(0xFFD8E4F3),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFFCBD5E1),
    error = Color(0xFFB91C1C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF5F1414)
)

private val ShowcaseDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF7CB0FF),
    onPrimary = Color(0xFF032152),
    primaryContainer = Color(0xFF173873),
    onPrimaryContainer = Color(0xFFDCEAFF),
    secondary = Color(0xFFA2C4FF),
    onSecondary = Color(0xFF0B2854),
    secondaryContainer = Color(0xFF213C6B),
    onSecondaryContainer = Color(0xFFE3EFFF),
    tertiary = Color(0xFF5EEAD4),
    onTertiary = Color(0xFF04302A),
    tertiaryContainer = Color(0xFF0D4F45),
    onTertiaryContainer = Color(0xFFCBFBF1),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFEBF1FA),
    surface = Color(0xFF11161F),
    onSurface = Color(0xFFEBF1FA),
    surfaceVariant = Color(0xFF1E2636),
    onSurfaceVariant = Color(0xFF9FB0C8),
    surfaceContainerLowest = Color(0xFF090C12),
    surfaceContainerLow = Color(0xFF141A24),
    surfaceContainer = Color(0xFF18202C),
    surfaceContainerHigh = Color(0xFF202A3A),
    surfaceContainerHighest = Color(0xFF293548),
    outline = Color(0xFF6B7E99),
    outlineVariant = Color(0xFF2E3B52),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2)
)

private fun applyAmoledBlack(base: ColorScheme): ColorScheme = base.copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF090A0E),
    surfaceContainer = Color(0xFF0F1117),
    surfaceContainerHigh = Color(0xFF161922),
    surfaceContainerHighest = Color(0xFF1E222D),
    surfaceVariant = Color(0xFF161922),
    outlineVariant = Color(0xFF262B38)
)

private fun buildExtendedColors(
    scheme: ColorScheme,
    isDark: Boolean,
    isAmoled: Boolean
): NexSendExtendedColors {
    return if (!isDark) {
        NexSendExtendedColors(
            isDark = false,
            isAmoled = false,
            radarField = scheme.surfaceContainerLow,
            radarRing = scheme.outlineVariant,
            tilePhotosBg = Color(0xFFE0ECFF),
            tilePhotosFg = Color(0xFF1448B8),
            tileVideosBg = Color(0xFFECE6FF),
            tileVideosFg = Color(0xFF5835D4),
            tileAudioBg = Color(0xFFD8F5EE),
            tileAudioFg = Color(0xFF0A7C64),
            tileDocsBg = Color(0xFFFEF1D6),
            tileDocsFg = Color(0xFF9A5206),
            tileAppsBg = Color(0xFFDCF7E6),
            tileAppsFg = Color(0xFF117440),
            tileArchivesBg = Color(0xFFE4ECF7),
            tileArchivesFg = Color(0xFF314873),
            heroReceiveBg = scheme.secondaryContainer,
            heroReceiveFg = scheme.onSecondaryContainer,
            successBg = Color(0xFFDCFCE7),
            successFg = Color(0xFF15803D),
            warningBg = Color(0xFFFEF3C7),
            warningFg = Color(0xFF92400E)
        )
    } else {
        NexSendExtendedColors(
            isDark = true,
            isAmoled = isAmoled,
            radarField = if (isAmoled) Color.Black else scheme.surfaceContainerLow,
            radarRing = scheme.outlineVariant,
            tilePhotosBg = if (isAmoled) Color(0xFF0D1424) else Color(0xFF182A4F),
            tilePhotosFg = Color(0xFF93C5FD),
            tileVideosBg = if (isAmoled) Color(0xFF141026) else Color(0xFF291E52),
            tileVideosFg = Color(0xFFC4B5FD),
            tileAudioBg = if (isAmoled) Color(0xFF0A1D1B) else Color(0xFF113835),
            tileAudioFg = Color(0xFF5EEAD4),
            tileDocsBg = if (isAmoled) Color(0xFF1E170C) else Color(0xFF3B2B15),
            tileDocsFg = Color(0xFFFCD34D),
            tileAppsBg = if (isAmoled) Color(0xFF0C1E15) else Color(0xFF153826),
            tileAppsFg = Color(0xFF86EFAC),
            tileArchivesBg = if (isAmoled) Color(0xFF111726) else Color(0xFF1E2942),
            tileArchivesFg = Color(0xFFBAE6FD),
            heroReceiveBg = scheme.secondaryContainer,
            heroReceiveFg = scheme.onSecondaryContainer,
            successBg = if (isAmoled) Color(0xFF0C2418) else Color(0xFF143A26),
            successFg = Color(0xFF4ADE80),
            warningBg = if (isAmoled) Color(0xFF241808) else Color(0xFF3F2A10),
            warningFg = Color(0xFFFBBF24)
        )
    }
}

/**
 * Material Design 3 typography with explicit `lineHeight`s across all text roles so 130%–200%
 * system font scaling never clips or overlaps.
 */
val NexSendTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 32.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    )
)

fun resolveIsDarkTheme(themeMode: String, systemDark: Boolean): Boolean =
    when (themeMode.trim().lowercase()) {
        "dark", "amoled" -> true
        "light" -> false
        else -> systemDark
    }

@Composable
fun NexSendTheme(
    themeMode: String,
    reduceMotionOverride: Boolean = false,
    enableHaptics: Boolean = true,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val context = LocalContext.current
    val normalized = themeMode.trim().lowercase()
    val isAmoled = normalized == "amoled"
    val isDark = resolveIsDarkTheme(themeMode, systemDark)
    val motionPolicy = rememberMotionPolicy(userReduceMotion = reduceMotionOverride)
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    // Default Android 12+ ("System" / "Dynamic") to Material You Dynamic Color,
    // and enforce true #000000 black background on AMOLED.
    val colorScheme = when {
        isAmoled -> {
            val baseDark = if (supportsDynamicColor) dynamicDarkColorScheme(context) else ShowcaseDarkColorScheme
            applyAmoledBlack(baseDark)
        }
        supportsDynamicColor && (normalized == "system" || normalized == "dynamic" || normalized.isEmpty()) -> {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        isDark -> ShowcaseDarkColorScheme
        else -> ShowcaseLightColorScheme
    }

    val extended = buildExtendedColors(colorScheme, isDark = isDark, isAmoled = isAmoled)

    CompositionLocalProvider(
        LocalNexSendColors provides extended,
        LocalMotionPolicy provides motionPolicy,
        LocalHapticsEnabled provides enableHaptics
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = NexSendTypography,
            content = content
        )
    }
}
