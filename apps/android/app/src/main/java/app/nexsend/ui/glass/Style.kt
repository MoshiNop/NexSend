package app.nexsend.ui.glass

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.ClearColors
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle

@Immutable
data class GlassStyle(
    val name: String,
    val subtitle: String,
    val tintOpacity: Float,
    val specular: Float,
    val blur: Dp,
    val refraction: Dp,
    val lensHeight: Dp,
    val dispersion: Boolean,
    val saturation: Float = 1f,
    val contrast: Float = 1f,
    val vibrancy: Boolean = true,
) {
    companion object {
        val Default = GlassStyle(
            name = "Clear",
            subtitle = "Crisp edge magnification",
            tintOpacity = 0.14f,
            specular = 1.0f,
            blur = 14.dp,
            refraction = 18.dp,
            lensHeight = 14.dp,
            dispersion = true,
            saturation = 1.15f,
        )
        val Frosted = GlassStyle(
            name = "Frosted",
            subtitle = "Milky diffusion over content",
            tintOpacity = 0.42f,
            specular = 0.80f,
            blur = 28.dp,
            refraction = 8.dp,
            lensHeight = 8.dp,
            dispersion = false,
            saturation = 1.05f,
            contrast = 0.96f,
        )
        val MenuFrost = GlassStyle(
            name = "MenuFrost",
            subtitle = "Readable frosted menu pane",
            tintOpacity = 0.72f,
            specular = 0.95f,
            blur = 22.dp,
            refraction = 12.dp,
            lensHeight = 12.dp,
            dispersion = true,
        )
        val MenuFrostDark = GlassStyle(
            name = "MenuFrostDark",
            subtitle = "Readable dark frosted menu pane",
            tintOpacity = 0.56f,
            specular = 0.90f,
            blur = 22.dp,
            refraction = 12.dp,
            lensHeight = 12.dp,
            dispersion = true,
        )
        val Crystal = GlassStyle(
            name = "Crystal",
            subtitle = "Ultra-clear optical refraction",
            tintOpacity = 0.03f,
            specular = 1.25f,
            blur = 2.dp,
            refraction = 26.dp,
            lensHeight = 18.dp,
            dispersion = true,
            saturation = 1.35f,
            contrast = 1.08f,
        )
        val Lite = GlassStyle(
            name = "Soft blur",
            subtitle = "Translucent tint without shader",
            tintOpacity = 0.30f,
            specular = 0.48f,
            blur = 0.dp,
            refraction = 0.dp,
            lensHeight = 0.dp,
            dispersion = false,
            vibrancy = false,
        )
        val Presets = listOf(Default, Frosted, Crystal, Lite)
    }
}

enum class Wallpaper(val label: String, val subtitle: String) {
    Aurora("Aurora", "Gliding light"),
    Liquid("Liquid", "Glossy waves"),
    Custom("Photo", "Your picture"),
}

object GlassSettings {
    private const val PREF_NAME = "nexsend_ui_prefs"
    private const val KEY_GLASS = "glass_preset"
    private const val KEY_WALLPAPER = "wallpaper"
    private const val KEY_CUSTOM_WALLPAPER = "wallpaper_custom_uri"

    var style by mutableStateOf(GlassStyle.Default)
    var wallpaper by mutableStateOf(Wallpaper.Aurora)
    var customWallpaperUri by mutableStateOf<String?>(null)
    var wallpaperTint: Color? by mutableStateOf(null)

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.getString(KEY_GLASS, null)?.let { saved ->
            style = GlassStyle.Presets.firstOrNull { it.name.equals(saved, ignoreCase = true) } ?: GlassStyle.Default
        }
        prefs.getString(KEY_WALLPAPER, null)?.let { saved ->
            wallpaper = Wallpaper.entries.firstOrNull { it.name.equals(saved, ignoreCase = true) } ?: Wallpaper.Aurora
        }
        customWallpaperUri = prefs.getString(KEY_CUSTOM_WALLPAPER, null)
    }

    fun selectStyle(context: Context, value: GlassStyle) {
        style = value
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_GLASS, value.name).apply()
    }

    fun selectWallpaper(context: Context, value: Wallpaper, uri: Uri? = null) {
        wallpaper = value
        val editor = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_WALLPAPER, value.name)
        if (uri != null) {
            customWallpaperUri = uri.toString()
            editor.putString(KEY_CUSTOM_WALLPAPER, customWallpaperUri)
        }
        editor.apply()
    }
}

val glassShaderAvailable: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

fun BackdropEffectScope.glassEffects(style: GlassStyle, blur: Dp = style.blur) {
    if (style.vibrancy) vibrancy()
    if (style.saturation != 1f || style.contrast != 1f) {
        colorControls(saturation = style.saturation, contrast = style.contrast)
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

fun glassTint(style: GlassStyle, clear: ClearColors, surface: Color, opacityScale: Float = 1f): Color {
    val opacity = (style.tintOpacity * opacityScale).coerceIn(0f, 1f)
    if (surface != Color.Unspecified) {
        val alpha = if (surface.alpha < 0.99f) (surface.alpha * opacityScale).coerceIn(0f, 1f)
        else opacity.coerceAtLeast(0.10f)
        return surface.copy(alpha = alpha)
    }
    val wallTint = GlassSettings.wallpaperTint
    val base = if (clear.isAmoled) {
        Color(0xFF101320)
    } else if (clear.isDark) {
        wallTint?.let { lerp(Color(0xFF1A1E3A), it, 0.28f) } ?: Color(0xFF1A1E3A)
    } else {
        wallTint?.let { lerp(Color.White, it, 0.22f) } ?: Color.White
    }
    val minOpacity = when {
        clear.isAmoled -> 0.16f
        clear.isDark -> 0.06f
        else -> 0.03f
    }
    val amoledBoost = if (clear.isAmoled) opacity * 1.45f + 0.12f else opacity
    return base.copy(alpha = amoledBoost.coerceIn(minOpacity, 0.86f))
}

fun glassHighlight(style: GlassStyle, clear: ClearColors): () -> Highlight? = {
    if (style.specular <= 0.01f) null
    else {
        val blend = if (clear.isDark) BlendMode.Plus else BlendMode.SrcOver
        Highlight(
            width = 1.dp,
            alpha = (0.48f * style.specular).coerceAtMost(0.65f),
            style = HighlightStyle.Default(
                color = Color.White.copy(alpha = style.specular.coerceIn(0f, 1f)),
                blendMode = blend,
            ),
        )
    }
}
