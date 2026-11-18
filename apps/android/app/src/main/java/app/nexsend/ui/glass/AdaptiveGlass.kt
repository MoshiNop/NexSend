package app.nexsend.ui.glass

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.Candy
import app.nexsend.ui.theme.ClearColors
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy

@Immutable
data class GlassLuminance(val brightness: Float) {
    val isDarkUnder: Boolean get() = brightness < 0.42f
    val isLightUnder: Boolean get() = brightness > 0.58f
    val isExtreme: Boolean get() = brightness < 0.18f || brightness > 0.85f
}

val LocalGlassLuminance = compositionLocalOf { GlassLuminance(0.75f) }

private val AdaptiveDarkInk = Color(0xFFEEF1FF)
private val AdaptiveLightInk = Color(0xFF172033)
private val AdaptiveDarkMuted = Color(0xFFEEF1FF).copy(alpha = 0.62f)
private val AdaptiveLightMuted = Color(0xFF172033).copy(alpha = 0.56f)

fun GlassLuminance.ink(clear: ClearColors): Color = when {
    clear.isDark || brightness < 0.42f -> AdaptiveDarkInk
    brightness > 0.56f -> AdaptiveLightInk
    else -> clear.ink
}

fun GlassLuminance.mutedInk(clear: ClearColors): Color = when {
    clear.isDark || brightness < 0.42f -> AdaptiveDarkMuted
    brightness > 0.56f -> AdaptiveLightMuted
    else -> clear.muted
}

fun GlassLuminance.inactiveIconColor(clear: ClearColors): Color = when {
    clear.isDark || brightness < 0.42f -> AdaptiveDarkInk.copy(alpha = 0.84f)
    brightness > 0.56f -> AdaptiveLightInk.copy(alpha = 0.74f)
    else -> clear.ink.copy(alpha = 0.78f)
}

fun GlassLuminance.activeIconColor(clear: ClearColors): Color = when {
    clear.isDark || brightness < 0.42f -> Color(0xFF72BAFF)
    else -> Candy.InkBlue
}

fun GlassLuminance.pillColor(clear: ClearColors): Color = when {
    clear.isAmoled -> Color(0xFF1F2336).copy(alpha = 0.94f)
    clear.isDark || brightness < 0.42f -> Color(0xFF22273E).copy(alpha = 0.86f)
    else -> Color.White.copy(alpha = 0.82f)
}

fun GlassLuminance.glassTintColor(
    clear: ClearColors,
    style: GlassStyle = GlassSettings.style,
): Color {
    val tint = style.tintOpacity
    if (clear.isAmoled) {
        val alpha = (0.16f + tint * 1.35f).coerceIn(0.16f, 0.84f)
        return Color(0xFF0E101A).copy(alpha = alpha)
    }
    if (clear.isDark) {
        val alpha = (0.06f + tint * 1.15f).coerceIn(0.06f, 0.72f)
        return Color(0xFF14182E).copy(alpha = alpha)
    }
    val darkBase = Color(0xFF1A1E3A)
    val lightBase = Color.White
    val t = ((brightness - 0.3f) / 0.4f).coerceIn(0f, 1f)
    val base = lerp(darkBase, lightBase, t)
    val baseBoost = if (brightness < 0.42f) 0.06f else 0.02f
    val alpha = (baseBoost + tint * 1.18f).coerceIn(0.03f, 0.72f)
    return base.copy(alpha = alpha)
}

fun GlassLuminance.rimColor(): Color = when {
    brightness < 0.42f -> Color.White.copy(alpha = 0.24f)
    else -> Color.White.copy(alpha = 0.68f)
}

fun GlassLuminance.blendMode(clear: ClearColors): BlendMode =
    if (clear.isDark || brightness < 0.42f) BlendMode.Plus else BlendMode.SrcOver

fun BackdropEffectScope.adaptiveGlassEffects(
    style: GlassStyle,
    luminance: GlassLuminance,
    blur: Dp = style.blur,
) {
    if (style.vibrancy) vibrancy()
    val satBoost = if (luminance.isExtreme) 1.05f else style.saturation
    if (satBoost != 1f || style.contrast != 1f) {
        colorControls(saturation = satBoost, contrast = style.contrast)
    }
    if (blur > 0.dp) blur(blur.toPx())
    if (style.lensHeight > 0.dp && style.refraction > 0.dp) {
        lens(
            refractionHeight = style.lensHeight.toPx(),
            refractionAmount = style.refraction.toPx(),
            chromaticAberration = style.dispersion,
        )
    }
}
