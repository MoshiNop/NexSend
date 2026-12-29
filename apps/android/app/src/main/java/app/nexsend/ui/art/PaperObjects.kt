package app.nexsend.ui.art

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.soft
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * The pictures of the pages that have nothing to show yet. Each is one large object cut from paper
 * on a calm ground in the accent, and each does what its page is for: a plane circles an idle dial,
 * a letter slides out of its envelope, pages fan out while a clock runs backwards.
 *
 * A part that moves is drawn once into a layer of its own. A frame then only moves the layers.
 */

/** What an empty page is about. */
enum class PaperObject { Progress, ToSend, History, Devices, Files, Vault, Trash, Apps, Search }

/** Everything is drawn on a stage of this size, whose middle is the middle of the picture. */
private const val STAGE_W = 370f
private const val STAGE_H = 162f
private const val MID_X = 185f
private const val MID_Y = 82f

/** The paper the objects are cut from. They look the same by day and by night. */
@Immutable
private data class Papers(val accent: Color, val card: Color, val ink: Color, val dark: Boolean) {
    val page = if (dark) Color(0xFFF1ECE0) else Color.White
    val frame = if (dark) Color(0xFFB4B1A9) else Color(0xFF3A3835)
    val deep = mix(accent, Color.Black, 0.25f)
}

/** One unit of the stage in pixels, and the time. */
private class Stage(val unit: Float, val clock: SceneClock) {
    /** From 0 to 1 every [period] seconds. It starts, and rests without motion, at [rest]. */
    fun lap(period: Float, rest: Float): Float = if (clock.moving) clock.cycle(period, rest) else rest
}

/** The picture at the head of an empty page. */
@Composable
fun PaperObjectBanner(subject: PaperObject, modifier: Modifier = Modifier, height: Dp = 162.dp) {
    val s = soft
    val clock = rememberSceneClock()
    val still = rememberMotionStill()
    val papers = remember(s.accent, s.card, s.ink, s.isDark) { Papers(s.accent, s.card, s.ink, s.isDark) }
    val ground = s.accentSoft
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .clipToBounds()
            .drawBehind { drawRect(ground) },
    ) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        // Narrow cards crop the empty sides of the stage, never the object.
        val unit = min(w / 270f, h / STAGE_H)
        val stage = remember(unit, clock) { Stage(unit, clock) }
        val rise = rememberRise(still)
        Box(
            Modifier.area((w - STAGE_W * unit) / 2f, (h - STAGE_H * unit) / 2f, STAGE_W * unit, STAGE_H * unit),
        ) {
            // Three rings that breathe.
            Part(stage, 65f, -38f, 240f, 240f, move = {
                val breath = 1f + 0.03f * clock.swing(7f)
                val open = 0.72f + 0.28f * rise.value
                scaleX = breath * open
                scaleY = breath * open
                alpha = rise.value.coerceIn(0f, 1f)
            }) {
                dot(MID_X, MID_Y, 118f, papers.accent, 0.05f)
                dot(MID_X, MID_Y, 86f, papers.accent, 0.07f)
                dot(MID_X, MID_Y, 58f, papers.accent, 0.10f)
            }
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    val r = rise.value
                    translationY = (1f - r) * 22f * unit
                    alpha = (r * 1.6f).coerceIn(0f, 1f)
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
            ) {
                when (subject) {
                    PaperObject.Progress -> IdleDial(stage, papers)
                    PaperObject.ToSend -> Envelope(stage, papers)
                    PaperObject.History -> PagesAndClock(stage, papers)
                    PaperObject.Devices -> DevicesUnderGlass(stage, papers)
                    PaperObject.Files -> OpenFolder(stage, papers)
                    PaperObject.Vault -> Safe(stage, papers)
                    PaperObject.Trash -> Bin(stage, papers)
                    PaperObject.Apps -> AppTiles(stage, papers)
                    PaperObject.Search -> PageUnderGlass(stage, papers)
                }
            }
        }
    }
}

/**
 * One part of a picture: a layer over the given area of the stage. [draw] works in the units of the
 * stage and runs once; [move] runs on every frame. [origin] is the point it turns and scales about.
 */
@Composable
private fun Part(
    stage: Stage,
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    origin: Offset = Offset(x + w / 2f, y + h / 2f),
    move: (GraphicsLayerScope.() -> Unit)? = null,
    draw: DrawScope.() -> Unit,
) {
    val u = stage.unit
    Spacer(
        Modifier
            .area(x * u, y * u, w * u, h * u)
            .graphicsLayer {
                // Kept as a finished picture, so a frame does not draw its outlines again.
                compositingStrategy = CompositingStrategy.Offscreen
                transformOrigin = TransformOrigin((origin.x - x) / w, (origin.y - y) / h)
                move?.invoke(this)
            }
            .drawBehind {
                scale(u, Offset.Zero) { translate(-x, -y) { draw() } }
            },
    )
}

/** A child of exactly this size at this place in pixels, whatever room its parent has. */
private fun Modifier.area(x: Float, y: Float, w: Float, h: Float): Modifier = layout { measurable, _ ->
    val placed = measurable.measure(
        Constraints.fixed(ceil(w).toInt().coerceAtLeast(1), ceil(h).toInt().coerceAtLeast(1)),
    )
    layout(0, 0) { placed.place(x.roundToInt(), y.roundToInt()) }
}

/** Eased between places at given times. `path` holds time and place in turn, from time 0 to 1. */
private fun along(t: Float, path: FloatArray): Float {
    var i = 2
    while (i < path.size - 2 && t > path[i]) i += 2
    val from = path[i - 2]
    val span = path[i] - from
    val p = if (span <= 0f) 1f else ((t - from) / span).coerceIn(0f, 1f)
    return path[i - 1] + (path[i + 1] - path[i - 1]) * p * p * (3f - 2f * p)
}

private fun DrawScope.at(x: Float, y: Float, size: Float, block: DrawScope.() -> Unit) =
    translate(x, y) { scale(size, Offset.Zero, block) }

/** A written page on 64 units, with the label of its kind. */
private fun DrawScope.writtenPage(p: Papers, hue: Color) {
    fill("M15 7h26l11 11v39a4 4 0 0 1-4 4H15a4 4 0 0 1-4-4V11a4 4 0 0 1 4-4z", Color.Black, 0.12f)
    fill("M15 5h26l11 11v39a4 4 0 0 1-4 4H15a4 4 0 0 1-4-4V9a4 4 0 0 1 4-4z", p.page)
    line("M15 5h26l11 11v39a4 4 0 0 1-4 4H15a4 4 0 0 1-4-4V9a4 4 0 0 1 4-4z", Color.Black, 0.8f, 0.16f)
    fill("M41 5v8a3 3 0 0 0 3 3h8z", mix(hue, Color.White, 0.6f))
    line("M17 14h16M17 23h28M17 31h24M17 39h28", Color.Black, 2.4f, 0.2f)
    box(7f, 45f, 26f, 11f, 3.5f, hue)
}

/** A photo of hills on 64 units. */
private fun DrawScope.photoCard(p: Papers) {
    box(2f, 4f, 60f, 60f, 11f, Color.Black, 0.12f)
    box(2f, 2f, 60f, 60f, 11f, p.page)
    rounded(6f, 6f, 52f, 52f, 8f) {
        drawRect(Color(0xFFDCE6CC), Offset.Zero, androidx.compose.ui.geometry.Size(64f, 64f))
        dot(42f, 21f, 7f, Color(0xFFF2C14E))
        fill("M0 40Q18 26 34 38T64 32V64H0Z", Color(0xFF9DB98A))
        fill("M0 52Q30 40 64 54V64H0Z", Color(0xFF789A69))
    }
}

/** The looking glass, its lens centered on zero. */
private fun DrawScope.glass(p: Papers) {
    line("M14 14L30 30", p.frame, 8f)
    dot(0f, 0f, 19f, p.card, 0.42f)
    drawCircle(p.frame, 19f, Offset.Zero, style = Stroke(5f))
    line("M-10-6Q-6-13 2-13", Color.White, 3f, 0.7f)
}

/** A layer that holds the looking glass and carries it along a path. */
@Composable
private fun Glass(stage: Stage, p: Papers, period: Float, rest: Float, xs: FloatArray, ys: FloatArray) =
    Part(stage, -26f, -26f, 66f, 66f, move = {
        val t = stage.lap(period, rest)
        translationX = along(t, xs) * stage.unit
        translationY = along(t, ys) * stage.unit
        rotationZ = 4f * stage.clock.swing(period / 2f)
    }) { glass(p) }

// ---------------------------------------------------------------- the objects

/** A plane circles an idle dial, and the pause mark in the middle pulses. */
@Composable
private fun IdleDial(stage: Stage, p: Papers) {
    Part(stage, 125f, 22f, 120f, 120f) {
        for (i in 0 until 48) {
            val a = i / 48f * 2f * PI.toFloat()
            drawLine(
                p.ink,
                Offset(MID_X + cos(a) * 46f, MID_Y + sin(a) * 46f),
                Offset(MID_X + cos(a) * 53f, MID_Y + sin(a) * 53f),
                strokeWidth = 2f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                alpha = 0.28f,
            )
        }
    }
    Part(stage, 170f, 66f, 30f, 32f, move = { alpha = 0.7f + 0.3f * stage.clock.swing(2.4f) }) {
        line("M178 72v20M192 72v20", p.accent, 6f)
    }
    Part(stage, MID_X - 28f, MID_Y - 28f, 56f, 56f, move = {
        val a = stage.lap(7f, 0.08f) * 2f * PI.toFloat()
        translationX = sin(a) * 50f * stage.unit
        translationY = -cos(a) * 50f * stage.unit
        rotationZ = a * 180f / PI.toFloat()
    }) { plane(MID_X, MID_Y, 0.42f, 44f, p.accent, p.dark) }
}

private val LETTER = floatArrayOf(0f, 30f, 0.15f, 30f, 0.45f, -16f, 0.75f, -16f, 1f, 30f)

/** A letter slides out of its envelope, and back. */
@Composable
private fun Envelope(stage: Stage, p: Papers) {
    Part(stage, 124f, 30f, 122f, 114f) {
        ground(MID_X, 56f, 137f, p.dark)
        fill("M130 74L185 36L240 74Z", p.deep)
    }
    Part(stage, 138f, 38f, 94f, 78f, move = { translationY = along(stage.lap(5f, 0.55f), LETTER) * stage.unit }) {
        box(142f, 42f, 86f, 70f, 5f, p.page)
        box(142f, 42f, 86f, 70f, 5f, Color.Black, 0.14f, stroke = 1f)
        line("M154 58h38M154 68h58M154 78h50", Color.Black, 3f, 0.18f)
        dot(214f, 57f, 6f, p.accent, 0.85f)
    }
    Part(stage, 126f, 70f, 118f, 70f) {
        fill("M130 74V128a7 7 0 0 0 7 7H233a7 7 0 0 0 7-7V74L185 108Z", p.accent)
        line("M133 133L178 104M237 133L192 104", Color.Black, 2f, 0.18f)
    }
}

private val FAN = floatArrayOf(0f, 0f, 0.4f, 1f, 0.7f, 1f, 1f, 0f)

/** Pages fan out while the clock beside them runs backwards. */
@Composable
private fun PagesAndClock(stage: Stage, p: Papers) {
    val foot = Offset(168f, 140f)
    Part(stage, 110f, 134f, 120f, 12f) { ground(170f, 54f, 141f, p.dark) }
    Part(stage, 134f, 38f, 100f, 102f, foot, { rotationZ = 18f * along(stage.lap(6f, 0.5f), FAN) }) {
        at(136f, 40f, 1.5f) { writtenPage(p, Hues.stone) }
    }
    Part(stage, 126f, 40f, 100f, 102f, foot, { rotationZ = 9f * along(stage.lap(6f, 0.5f), FAN) }) {
        at(128f, 41f, 1.5f) { writtenPage(p, Hues.azure) }
    }
    Part(stage, 118f, 42f, 100f, 102f) { at(120f, 42f, 1.5f) { writtenPage(p, Hues.pine) } }
    val hub = Offset(228f, 101f)
    Part(stage, 190f, 64f, 76f, 78f) {
        dot(hub.x, hub.y + 3f, 33.5f, Color.Black, 0.12f)
        dot(hub.x, hub.y, 31f, p.page)
        drawCircle(p.accent, 31f, hub, style = Stroke(5f))
        line("M228 76v4M228 122v4M203 101h4M249 101h4", Color.Black, 2.4f, 0.3f)
    }
    val hand = Color(0xFF1C1B19)
    Part(stage, 202f, 75f, 52f, 52f, hub, { rotationZ = -360f * stage.lap(24f, 0f) }) {
        line("M228 101H241", if (p.dark) Hues.claret else p.accent, 3.6f)
    }
    Part(stage, 202f, 75f, 52f, 52f, hub, { rotationZ = -360f * stage.lap(4f, 0f) }) {
        line("M228 101V82", hand, 3.6f)
        dot(hub.x, hub.y, 3.2f, hand)
    }
}

private val LOOK_X = floatArrayOf(0f, 120f, 0.3f, 172f, 0.6f, 256f, 0.8f, 190f, 1f, 120f)
private val LOOK_Y = floatArrayOf(0f, 76f, 0.3f, 46f, 0.6f, 84f, 0.8f, 112f, 1f, 76f)

/** A looking glass goes from a laptop to a phone, with waves between the two. */
@Composable
private fun DevicesUnderGlass(stage: Stage, p: Papers) {
    Part(stage, 80f, 40f, 224f, 96f) {
        at(82f, 42f, 1.45f) { device(DeviceKind.Laptop, Hues.azure, p.dark) }
        at(212f, 46f, 1.35f) { device(DeviceKind.Phone, Hues.pine, p.dark) }
    }
    val waves = listOf("M188 74q9 13 0 26", "M199 66q15 21 0 42", "M210 58q20 29 0 58")
    waves.forEachIndexed { i, wave ->
        Part(stage, 182f, 52f, 44f, 70f, move = {
            // Each wave lights up a moment after the one before it.
            val t = stage.lap(2.4f, (1f - i * 0.125f) % 1f)
            alpha = if (!stage.clock.moving) 0.6f else 0.14f + 0.86f * (1f - kotlin.math.abs(t - 0.2f) / 0.2f).coerceIn(0f, 1f)
        }) { line(wave, p.accent, 3f) }
    }
    Glass(stage, p, 8f, 0.14f, LOOK_X, LOOK_Y)
}

private val POP_PHOTO = floatArrayOf(0f, 0f, 0.14f, -34f, 0.42f, -34f, 0.56f, 0f, 1f, 0f)
private val POP_PAGE = floatArrayOf(0f, 0f, 0.44f, 0f, 0.6f, -30f, 0.86f, -30f, 1f, 0f)

/** A photo and a page look out of an open folder in turn. */
@Composable
private fun OpenFolder(stage: Stage, p: Papers) {
    val back = mix(Hues.ochre, Color.White, 0.18f)
    val front = mix(Hues.ochre, Color.White, 0.45f)
    Part(stage, 118f, 40f, 134f, 104f) {
        ground(MID_X, 62f, 139f, p.dark)
        at(121f, 34f, 2f) {
            fill("M8 16a5 5 0 0 1 5-5h11l5 6h22a5 5 0 0 1 5 5v28a5 5 0 0 1-5 5H13a5 5 0 0 1-5-5z", back)
        }
    }
    Part(stage, 140f, 58f, 62f, 66f, move = {
        translationY = along(stage.lap(7f, 0.28f), POP_PHOTO) * stage.unit
        rotationZ = -5f
    }) { at(143f, 60f, 0.88f) { photoCard(p) } }
    Part(stage, 178f, 54f, 58f, 70f, move = {
        translationY = along(stage.lap(7f, 0.28f), POP_PAGE) * stage.unit
        rotationZ = 6f
    }) { at(178f, 58f, 0.92f) { writtenPage(p, p.accent) } }
    Part(stage, 118f, 78f, 134f, 70f) {
        at(121f, 34f, 2f) {
            fill("M6 29a4 4 0 0 1 4-4.5H54A4 4 0 0 1 58 29L55.5 50.5a5 5 0 0 1-5 4.5H13.5a5 5 0 0 1-5-4.5Z", front)
            line("M10 27H54", Color.White, 1.4f, 0.5f)
        }
    }
}

private val COMBINATION = floatArrayOf(0f, 0f, 0.1f, 0f, 0.35f, 230f, 0.5f, 150f, 0.75f, 360f, 1f, 360f)

/** The wheel of a safe turns to its combination. */
@Composable
private fun Safe(stage: Stage, p: Papers) {
    Part(stage, 124f, 24f, 122f, 122f) {
        ground(MID_X, 56f, 139f, p.dark)
        box(143f, 130f, 14f, 9f, 2f, p.frame)
        box(213f, 130f, 14f, 9f, 2f, p.frame)
        box(134f, 28f, 102f, 104f, 14f, p.frame)
        box(142f, 36f, 86f, 88f, 9f, mix(p.accent, if (p.dark) Color.Black else Color.White, 0.10f))
        box(142f, 36f, 86f, 88f, 9f, Color.White, 0.22f, stroke = 1.4f)
        line("M231 52v14M231 94v14", p.accent, 4f)
    }
    val hub = Offset(MID_X, 80f)
    Part(stage, 155f, 50f, 60f, 60f, hub, { rotationZ = along(stage.lap(6f, 0.82f), COMBINATION) }) {
        dot(hub.x, hub.y + 2f, 25f, Color.Black, 0.14f)
        dot(hub.x, hub.y, 25f, p.page)
        line("M185 61V80M168.5 89.5L185 80M201.5 89.5L185 80", p.accent, 5.4f)
        dot(hub.x, hub.y, 5.6f, p.accent)
    }
}

private val LID = floatArrayOf(0f, 0f, 0.3f, 0f, 0.42f, 34f, 0.62f, 34f, 0.74f, 0f, 1f, 0f)
private val TOSS_X = floatArrayOf(0f, 82f, 0.55f, 176f, 0.66f, 182f, 1f, 182f)
private val TOSS_Y = floatArrayOf(0f, 40f, 0.22f, 14f, 0.45f, 26f, 0.66f, 92f, 1f, 92f)

/** The bin opens its lid for a ball of paper. */
@Composable
private fun Bin(stage: Stage, p: Papers) {
    Part(stage, 134f, 52f, 102f, 90f) {
        ground(MID_X, 46f, 137f, p.dark)
        fill("M146 58H224L222 66H148Z", mix(p.frame, Color.Black, 0.4f))
    }
    Part(stage, -14f, -14f, 28f, 28f, move = {
        val t = stage.lap(6f, 0.9f)
        translationX = along(t, TOSS_X) * stage.unit
        translationY = along(t, TOSS_Y) * stage.unit
        rotationZ = 420f * t
        alpha = if (!stage.clock.moving) 0f else min(t * 12f, ((0.7f - t) * 20f)).coerceIn(0f, 1f)
    }) {
        fill("M-9-4L-3-10L5-8L10-1L7 7L-1 10L-8 6Z", p.accent)
        line("M-9-4L0-2L5-8M0-2L7 7M0-2L-8 6", Color.White, 1f, 0.5f)
    }
    Part(stage, 140f, 58f, 90f, 80f) {
        fill("M147 62H223L216 130a7 7 0 0 1-7 6H161a7 7 0 0 1-7-6Z", mix(p.page, p.frame, 0.25f))
        fill("M196 62H223L216 130a7 7 0 0 1-7 6H192Z", Color.Black, 0.07f)
        line("M168 78L171 120M185 78V120M202 78L199 120", Color.Black, 4f, 0.2f)
    }
    Part(stage, 134f, 36f, 102f, 26f, Offset(228f, 58f), { rotationZ = along(stage.lap(6f, 0.9f), LID) }) {
        box(172f, 40f, 26f, 12f, 5f, p.frame)
        box(140f, 48f, 90f, 12f, 5f, p.frame)
        line("M146 51H222", Color.White, 1.4f, 0.25f)
    }
}

/** App tiles turn over one after another. */
@Composable
private fun AppTiles(stage: Stage, p: Papers) {
    Part(stage, 120f, 134f, 130f, 10f) { ground(MID_X, 50f, 139f, p.dark) }
    val hues = listOf(p.accent, Hues.azure, Hues.pine, Hues.ochre)
    hues.forEachIndexed { i, hue ->
        val x = 134f + (i % 2) * 54f
        val y = 26f + (i / 2) * 54f
        Part(stage, x - 2f, y - 2f, 52f, 54f, move = {
            // One full turn in the first third of its lap, then a rest.
            val t = (stage.lap(5f, (0.94f - i * 0.12f)) * 3f).coerceAtMost(1f)
            val turn = t * t * (3f - 2f * t)
            scaleX = if (stage.clock.moving) cos(turn * 2f * PI.toFloat()).let { kotlin.math.abs(it).coerceAtLeast(0.06f) } else 1f
        }) {
            box(x, y + 2f, 48f, 48f, 14f, Color.Black, 0.14f)
            box(x, y, 48f, 48f, 14f, mix(hue, Color.White, 0.12f))
            box(x + 0.7f, y + 0.7f, 46.6f, 46.6f, 13.4f, Color.White, 0.3f, stroke = 1.2f)
            at(x, y, 1f) {
                when (i) {
                    0 -> line("M15 28L22 35L35 17", Color.White, 4.6f, 0.92f)
                    1 -> {
                        drawCircle(Color.White, 10f, Offset(24f, 24f), 0.92f, Stroke(4.4f))
                        dot(24f, 24f, 3f, Color.White, 0.92f)
                    }
                    2 -> drawPath(PaperPaths.of("M18 14L35 24L18 34Z"), Color.White, 0.92f, Fill)
                    else -> line("M15 18H33M15 24H33M15 30H26", Color.White, 4.2f, 0.92f)
                }
            }
        }
    }
}

private val READ_X = floatArrayOf(0f, 160f, 0.22f, 214f, 0.4f, 160f, 0.62f, 214f, 0.8f, 178f, 1f, 160f)
private val READ_Y = floatArrayOf(0f, 58f, 0.22f, 58f, 0.4f, 82f, 0.62f, 82f, 0.8f, 104f, 1f, 58f)

/** A looking glass reads a page line by line. */
@Composable
private fun PageUnderGlass(stage: Stage, p: Papers) {
    Part(stage, 128f, 18f, 110f, 126f) {
        ground(MID_X, 48f, 141f, p.dark)
        at(125f, 18f, 1.9f) {
            fill("M15 5h26l11 11v43a4 4 0 0 1-4 4H15a4 4 0 0 1-4-4V9a4 4 0 0 1 4-4z", p.page)
            line("M15 5h26l11 11v43a4 4 0 0 1-4 4H15a4 4 0 0 1-4-4V9a4 4 0 0 1 4-4z", Color.Black, 0.7f, 0.16f)
            fill("M41 5v8a3 3 0 0 0 3 3h8z", mix(p.accent, Color.White, 0.6f))
            line("M18 14h15M18 23h27M18 31h22M18 39h27M18 47h16", Color.Black, 2.2f, 0.2f)
            line("M18 31h12", p.accent, 2.2f)
        }
    }
    Glass(stage, p, 9f, 0.22f, READ_X, READ_Y)
}
