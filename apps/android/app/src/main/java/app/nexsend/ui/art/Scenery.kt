package app.nexsend.ui.art

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import app.nexsend.ui.theme.SoftSkin
import app.nexsend.ui.theme.soft

/*
 * The four landscapes, by day and by night: dunes for Paper, mountains over a lake for Mist, green
 * hills for Sage, snow for Snow. Each is a stack of paper sheets, far to near, on a scene 412
 * units wide. Heights are measured from the top of that scene; the land lies between 170 and 290.
 */

/** What a landscape is colored with. The sun, or the moon, is always the accent. */
@Immutable
data class SceneColors(
    val skin: SoftSkin,
    val dark: Boolean,
    val accent: Color,
    val canvas: Color,
) {
    internal val tones: SceneTones = SceneTones.of(skin, dark)

    /** The sky, from its top to the horizon. Pale where titles are read. */
    val skyTop: Color get() = mix(tones.skyHigh, canvas, 0.45f)
    val skyLow: Color get() = tones.skyLow
    val sunDisc: Color get() = mix(accent, tones.skyLow, if (dark) 0.08f else 0.12f)

    internal val key: String get() = "${skin.id}-$dark-${accent.value}-${canvas.value}"
}

@Composable
fun rememberSceneColors(): SceneColors {
    val s = soft
    return remember(s.skin, s.isDark, s.accent, s.canvas) { SceneColors(s.skin, s.isDark, s.accent, s.canvas) }
}

/** The sky's two colors and the three sheets, far, middle and near. */
internal class SceneTones(val skyHigh: Color, val skyLow: Color, val far: Color, val middle: Color, val near: Color) {
    companion object {
        private fun tones(a: Long, b: Long, c: Long, d: Long, e: Long) =
            SceneTones(Color(a), Color(b), Color(c), Color(d), Color(e))

        private val paperDay = tones(0xFFF7EAD3, 0xFFF1D6C0, 0xFFE8C9AC, 0xFFDDB08A, 0xFFCF9A72)
        private val paperNight = tones(0xFF0F0D0C, 0xFF33211C, 0xFF5A4034, 0xFF463127, 0xFF33231C)
        private val mistDay = tones(0xFFEAF0F6, 0xFFCFDDEA, 0xFFB9CBDC, 0xFF93ADC5, 0xFF6F8EAB)
        private val mistNight = tones(0xFF07090D, 0xFF182635, 0xFF2E455C, 0xFF223448, 0xFF182636)
        private val sageDay = tones(0xFFF2F4E4, 0xFFDCE6CC, 0xFFC2D3AE, 0xFF9DB98A, 0xFF789A69)
        private val sageNight = tones(0xFF070A07, 0xFF192A1D, 0xFF35553A, 0xFF29442E, 0xFF1D3121)
        private val snowDay = tones(0xFFF6F7F8, 0xFFE2E7EC, 0xFFD3DAE1, 0xFFBAC4CE, 0xFFA3AFBB)
        private val snowNight = tones(0xFF000000, 0xFF12161B, 0xFF2A3038, 0xFF20252C, 0xFF171B20)

        fun of(skin: SoftSkin, dark: Boolean): SceneTones = when (skin) {
            SoftSkin.Paper -> if (dark) paperNight else paperDay
            SoftSkin.Mist -> if (dark) mistNight else mistDay
            SoftSkin.Sage -> if (dark) sageNight else sageDay
            SoftSkin.Snow -> if (dark) snowNight else snowDay
        }
    }
}

/**
 * One part of a landscape that can move on its own.
 *
 * [depth] is 0 for what is far and 1 for what is near: near parts follow the page, far ones lag.
 * [drift] is how far the part wanders sideways by itself. A part with [trunk] is a group of trees
 * that sways about its foot, and keeps its proportions on a wide screen.
 */
internal class ScenePart(
    val top: Float,
    val bottom: Float,
    val depth: Float,
    val drift: Float = 0f,
    val trunk: ClosedFloatingPointRange<Float>? = null,
    val draw: DrawScope.() -> Unit,
)

private fun points(vararg v: Int): List<Offset> =
    List(v.size / 2) { Offset(v[it * 2].toFloat(), v[it * 2 + 1].toFloat()) }

private val PaperFar = Ridge(points(0, 238, 70, 230, 140, 234, 210, 214, 280, 203, 340, 210, 412, 190), smooth = true)
private val PaperMiddle = Ridge(points(0, 252, 80, 246, 165, 252, 250, 226, 304, 214, 356, 230, 412, 224), smooth = true)
private val PaperNear = Ridge(points(0, 262, 64, 250, 118, 246, 190, 266, 270, 268, 340, 252, 412, 246), smooth = true)
private val MistFar =
    Ridge(points(0, 226, 48, 206, 86, 222, 142, 186, 188, 214, 236, 196, 290, 216, 344, 178, 412, 212), smooth = false)
private val MistMiddle = Ridge(
    points(0, 250, 60, 232, 104, 244, 170, 220, 214, 238, 262, 190, 290, 208, 318, 186, 372, 232, 412, 216),
    smooth = false,
)
private val MistLake = Ridge(points(0, 256, 90, 250, 180, 258, 280, 250, 412, 256), smooth = true)
private val SageFar = Ridge(points(0, 230, 70, 214, 150, 226, 230, 204, 310, 196, 412, 214), smooth = true)
private val SageMiddle = Ridge(points(0, 244, 80, 238, 160, 248, 250, 222, 320, 226, 412, 206), smooth = true)
private val SageNear = Ridge(points(0, 256, 90, 262, 180, 254, 290, 266, 412, 244), smooth = true)
private val SnowFar =
    Ridge(points(0, 222, 60, 200, 104, 218, 160, 192, 214, 214, 262, 200, 330, 176, 380, 204, 412, 190), smooth = false)
private val SnowMiddle =
    Ridge(points(0, 250, 70, 228, 118, 246, 180, 226, 232, 240, 292, 184, 322, 206, 348, 196, 412, 236), smooth = false)
private val SnowNear = Ridge(points(0, 258, 100, 254, 200, 264, 300, 256, 412, 252), smooth = true)

/** The line the page begins on, drawn around height 282. */
private val PageEdge = Ridge(points(0, 286, 110, 277, 230, 289, 330, 282, 412, 276), smooth = true)

internal const val PAGE_LINE = 282f

private fun land(ridge: Ridge, depth: Float, draw: DrawScope.() -> Unit) =
    ScenePart(top = ridge.top - 14f, bottom = 330f, depth = depth, draw = draw)

private fun firs(depth: Float, color: Color, dark: Boolean, vararg trees: Triple<Int, Int, Int>) = ScenePart(
    top = trees.minOf { it.second - it.third * 1.1f },
    bottom = trees.maxOf { it.second + it.third * 0.16f } + 1f,
    depth = depth,
    trunk = (trees.minOf { it.first - it.third * 0.4f })..(trees.maxOf { it.first + it.third * 0.4f }),
) { for ((x, y, h) in trees) fir(x.toFloat(), y.toFloat(), h.toFloat(), color, dark) }

/** The parts of a landscape, far to near, without the sky, the sun and the page. */
internal fun sceneParts(colors: SceneColors): List<ScenePart> {
    val t = colors.tones
    val dark = colors.dark
    return when (colors.skin) {
        SoftSkin.Paper -> listOf(
            land(PaperFar, 0.3f) { sheet(PaperFar, t.far, dark) },
            land(PaperMiddle, 0.55f) {
                sheet(PaperMiddle, t.middle, dark, from = 210f) {
                    fill(
                        "M304 205C284 236 330 246 304 272C288 292 330 330 330 420H480V190Z",
                        Color.Black,
                        if (dark) 0.22f else 0.09f,
                    )
                }
            },
            land(PaperNear, 0.8f) {
                sheet(PaperNear, t.near, dark, from = 240f, to = mix(t.near, t.far, 0.4f)) {
                    fill(
                        "M118 238C96 262 140 272 116 300C104 320 130 360 130 420H290C240 380 250 300 190 262Z",
                        Color.Black,
                        if (dark) 0.22f else 0.09f,
                    )
                }
            },
        )

        SoftSkin.Mist -> listOf(
            land(MistFar, 0.25f) { sheet(MistFar, t.far, dark) },
            // The mist that lies between the ranges and drifts along them.
            ScenePart(top = 206f, bottom = 268f, depth = 0.4f, drift = 26f) {
                drawRect(
                    Brush.verticalGradient(
                        0f to t.skyLow.copy(alpha = 0f),
                        0.3f to t.skyLow.copy(alpha = 0.5f),
                        1f to t.skyLow.copy(alpha = 0.42f),
                        startY = 206f,
                        endY = 268f,
                    ),
                    Offset(-80f, 206f),
                    Size(600f, 62f),
                )
                for ((x, y, w) in listOf(Triple(20, 214, 120), Triple(196, 220, 150), Triple(330, 212, 110))) {
                    box(x.toFloat(), y.toFloat(), w.toFloat(), 7f, 3.5f, t.skyHigh, if (dark) 0.14f else 0.42f)
                }
            },
            land(MistMiddle, 0.5f) {
                sheet(MistMiddle, t.middle, dark) {
                    fill(
                        "M262 180L270 214L258 232L280 262L274 420H300L296 250L306 214L290 208ZM318 180L326 212" +
                            "L316 228L340 262V420H430V200L372 232ZM170 214L178 238L168 262V420H240L214 238Z",
                        Color.Black,
                        if (dark) 0.24f else 0.13f,
                    )
                    fill(
                        "M262 186L252 203L260 201L265 209L272 199L280 202ZM318 182L306 199L314 197L321 206L329 196L336 203Z",
                        Color.White,
                        if (dark) 0.55f else 0.9f,
                    )
                }
            },
            land(MistLake, 0.75f) {
                sheet(MistLake, mix(t.near, t.skyLow, 0.35f), dark, from = 250f)
            },
            // Light on the water, which slides on its own.
            ScenePart(top = 258f, bottom = 294f, depth = 0.75f, drift = 14f) {
                val glints = listOf(210 to 120, 40 to 90, 260 to 70, 120 to 130, 230 to 150)
                val heights = listOf(262, 268, 274, 281, 290)
                glints.forEachIndexed { i, (x, w) ->
                    drawLine(
                        Color.White,
                        Offset(x.toFloat(), heights[i].toFloat()),
                        Offset((x + w).toFloat(), heights[i].toFloat()),
                        1.6f,
                        StrokeCap.Round,
                        alpha = if (dark) 0.12f else 0.55f,
                    )
                }
            },
        )

        SoftSkin.Sage -> {
            val small = mix(t.middle, t.far, 0.3f)
            listOf(
                land(SageFar, 0.3f) { sheet(SageFar, t.far, dark) },
                firs(0.3f, small, dark, Triple(196, 214, 20), Triple(210, 212, 26), Triple(226, 208, 20)),
                firs(0.3f, small, dark, Triple(372, 208, 24), Triple(388, 210, 30), Triple(402, 214, 22)),
                land(SageMiddle, 0.55f) {
                    sheet(SageMiddle, t.middle, dark, from = 210f) {
                        for (i in 0 until 5) {
                            line(
                                "M${170 + i * 30} 420C${210 + i * 30} 330 ${250 + i * 22} 270 ${262 + i * 26} 200",
                                Color.Black,
                                2f,
                                if (dark) 0.18f else 0.06f,
                            )
                        }
                    }
                },
                firs(0.6f, t.near, dark, Triple(40, 246, 27), Triple(56, 244, 35), Triple(74, 246, 24)),
                firs(0.6f, t.near, dark, Triple(340, 232, 40), Triple(358, 226, 54), Triple(378, 224, 42)),
                land(SageNear, 0.8f) {
                    sheet(SageNear, t.near, dark, from = 246f, to = mix(t.near, t.far, 0.4f))
                },
            )
        }

        SoftSkin.Snow -> {
            val tree = Color(if (dark) 0xFF39424C else 0xFF8694A1)
            val drift = if (dark) t.near else Color(0xFFE6EAEE)
            listOf(
                land(SnowFar, 0.25f) { sheet(SnowFar, t.far, dark) },
                land(SnowMiddle, 0.5f) {
                    sheet(SnowMiddle, t.middle, dark) {
                        fill(
                            "M292 178L300 212L288 236L312 262V420H430V236L348 196L322 206Z" +
                                "M70 222L78 246L70 270V420H140L118 246ZM180 220L188 244V420H250L232 240Z",
                            Color.Black,
                            if (dark) 0.26f else 0.11f,
                        )
                        fill(
                            "M292 180L268 206L280 204L286 216L296 203L306 214L316 201ZM70 226L54 234L66 236L74 242" +
                                "L82 235L92 236ZM180 224L166 231L178 233L186 239L200 231Z",
                            Color.White,
                            if (dark) 0.7f else 0.95f,
                        )
                    }
                },
                firs(0.65f, tree, dark, Triple(22, 262, 30), Triple(36, 264, 40), Triple(52, 264, 26)),
                firs(0.65f, tree, dark, Triple(356, 258, 36), Triple(372, 256, 48), Triple(390, 258, 34)),
                land(SnowNear, 0.8f) {
                    sheet(SnowNear, drift, dark, from = 250f, to = if (dark) t.near else Color(0xFFF4F5F6))
                },
            )
        }
    }
}

/** The page itself: the front sheet, in the color of the canvas, that the landscape sinks behind. */
internal fun DrawScope.pageEdge(colors: SceneColors) {
    val shadows = if (colors.dark) 0.2f else 0.05f
    translate(top = -5f) { drawPath(PageEdge.body, Color.Black, shadows) }
    translate(top = -2f) { drawPath(PageEdge.body, Color.Black, shadows * 1.3f) }
    drawPath(PageEdge.body, colors.canvas)
    drawPath(
        PageEdge.edge,
        Color.White,
        if (colors.dark) 0.1f else 0.5f,
        Stroke(1.2f),
    )
}

/** The stars of one of [STAR_GROUPS] groups. The groups brighten and fade in turn. */
internal fun DrawScope.stars(group: Int, depth: Float) {
    for (i in 0 until 40) {
        if (i % STAR_GROUPS != group) continue
        val x = (i * 97 + 31) % 412
        val y = (i * 53 + 17) % 190
        dot(x.toFloat(), y / 190f * depth, if (i % 5 == 0) 1.5f else 0.8f, Color.White, 0.24f + (i % 4) * 0.16f)
    }
}

internal const val STAR_GROUPS = 3

internal fun DrawScope.aurora(accent: Color, band: Int) {
    if (band == 0) {
        fill("M-70 150C80 60 170 170 260 96S380 70 490 40V110C370 130 330 120 270 160S90 130-70 220Z", accent, 0.14f)
    } else {
        fill("M-70 110C90 40 190 130 280 70S390 50 490 10V60C370 90 330 80 280 110S90 90-70 170Z", accent, 0.11f)
    }
}

/** The rings of light around the sun, out to 3.6 times its radius. */
internal fun DrawScope.sunHalo(center: Offset, r: Float, color: Color) {
    drawCircle(color, r * 3.6f, center, 0.04f)
    drawCircle(color, r * 2.6f, center, 0.065f)
    drawCircle(color, r * 1.75f, center, 0.1f)
}

internal fun DrawScope.sunDisc(center: Offset, r: Float, disc: Color, dark: Boolean) {
    drawCircle(disc, r, center)
    val x = center.x
    val y = center.y
    // The light side, a crescent along the upper left.
    withTransform({
        translate(x, y)
        scale(r, r, Offset.Zero)
    }) { fill("M-1 0A1 1 0 0 1 .5-.866A1.3 1.3 0 0 0-1 0Z", Color.White, 0.2f) }
    if (dark) {
        drawCircle(Color.Black, r * 0.16f, Offset(x + r * 0.34f, y + r * 0.22f), 0.07f)
        drawCircle(Color.Black, r * 0.1f, Offset(x + r * 0.06f, y + r * 0.56f), 0.07f)
        drawCircle(Color.Black, r * 0.08f, Offset(x + r * 0.5f, y - r * 0.26f), 0.06f)
    }
}

/** A whole landscape in one drawing, for pictures that stand still. Units are those of the scene. */
internal fun DrawScope.stillScene(
    colors: SceneColors,
    sun: Offset = Offset(306f, 176f),
    sunRadius: Float = 40f,
    sunColor: Color = colors.accent,
) {
    drawRect(
        Brush.verticalGradient(0f to colors.skyTop, 0.72f to colors.skyLow, startY = 0f, endY = 380f),
        Offset(-70f, -200f),
        Size(560f, 720f),
    )
    if (colors.dark) for (g in 0 until STAR_GROUPS) stars(g, 190f)
    if (colors.dark && colors.skin == SoftSkin.Snow) {
        aurora(colors.accent, 0)
        aurora(colors.accent, 1)
    }
    sunHalo(sun, sunRadius, sunColor)
    sunDisc(sun, sunRadius, mix(sunColor, colors.skyLow, if (colors.dark) 0.08f else 0.12f), colors.dark)
    for (part in sceneParts(colors)) part.draw(this)
}
