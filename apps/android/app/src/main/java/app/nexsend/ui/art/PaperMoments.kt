package app.nexsend.ui.art

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.soft
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

/*
 * The scenes and small events around the app: the landscape on an empty page, behind the name of
 * a device that wants to send, and inside the transfer dial; the plane that flies to a device or
 * to a browser; and the way small pictures arrive.
 */

private val Settle = CubicBezierEasing(0.16f, 0.84f, 0.24f, 1f)

/** A living landscape in a frame of its own, for the head of an empty page. */
@Composable
fun LandscapeBanner(modifier: Modifier = Modifier, height: Dp = 156.dp) {
    val colors = rememberSceneColors()
    val clock = rememberSceneClock()
    val still = rememberMotionStill()
    BoxWithConstraints(modifier.fillMaxWidth().height(height).clipToBounds()) {
        val px = LocalDensity.current.density
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val unit = (w / 370f / px).coerceIn(0.8f, 1.3f) * px
        val rise = rememberRise(still)
        val pose = remember(w, h, unit) {
            mutableStateOf(
                ScenePose(
                    ground = h + 24f * unit,
                    scrolled = 0f,
                    sunX = w - 54f * unit,
                    sunY = h - 88f * unit,
                    sunRadius = 23f * unit,
                    planeX = w * 0.47f,
                    planeY = h - 98f * unit,
                    planeSize = 0.46f * unit,
                    pan = 0f,
                ),
            )
        }
        LandscapeLayers(
            colors = colors,
            clock = clock,
            pose = pose,
            width = w,
            unit = unit,
            stretch = w / 370f,
            rise = { rise.value },
            page = false,
            trail = 136f,
            skyHeight = h + 60f * unit,
        )
    }
}

/** The landscape behind the device that wants to send, whose sun stands behind the device. */
@Composable
internal fun ArrivalScene(modifier: Modifier = Modifier) {
    val colors = rememberSceneColors()
    val clock = rememberSceneClock()
    val still = rememberMotionStill()
    BoxWithConstraints(modifier.clipToBounds()) {
        val px = LocalDensity.current.density
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val unit = (w / SCENE_WIDTH / px).coerceIn(0.84f, 1.2f) * px
        val rise = rememberRise(still)
        val pose = remember(w, h, unit) {
            mutableStateOf(
                ScenePose(
                    ground = h - 24f * unit,
                    scrolled = 0f,
                    sunX = w / 2,
                    sunY = h - 96f * unit,
                    sunRadius = 48f * unit,
                    planeX = w * 0.82f,
                    planeY = h - 118f * unit,
                    planeSize = 0.3f * unit,
                    pan = 0f,
                    lift = -12f * unit,
                ),
            )
        }
        LandscapeLayers(
            colors = colors,
            clock = clock,
            pose = pose,
            width = w,
            unit = unit,
            stretch = w / SCENE_WIDTH,
            rise = { rise.value },
            skyHeight = h + 40f * unit,
        )
    }
}

@Composable
internal fun rememberRise(still: Boolean): Animatable<Float, *> {
    val rise = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(Unit) { if (rise.value < 1f) rise.animateTo(1f, tween(1200, easing = Settle)) }
    return rise
}

// ---------------------------------------------------------------- the transfer dial

/** How far the sun of the dial starts below the middle, on the circle of 230 it is drawn on. */
private const val SUNRISE = 145f

/**
 * The land inside the dial. While files move there are only the land and the plane. When everything
 * has arrived the sun rises to the exact middle and carries the check mark.
 */
@Composable
internal fun DialLandscape(progress: () -> Float, done: Boolean, live: Boolean, modifier: Modifier = Modifier) {
    val colors = rememberSceneColors()
    val still = rememberMotionStill()
    val clock = rememberSceneClock(running = live || done)
    val arrive by animateFloatAsState(
        targetValue = if (done) 1f else 0f,
        animationSpec = if (still) snap() else tween(1100, easing = Settle),
        label = "dial_done",
    )
    BoxWithConstraints(modifier.clip(CircleShape)) {
        val w = constraints.maxWidth.toFloat()
        // The dial is drawn on 300 units; the land inside it on a circle of 230.
        val u = w / 230f
        val pose = remember(w) {
            derivedStateOf {
                val p = progress().coerceIn(0f, 1f)
                val a = arrive
                val pan = (-150f - 26f * p) * u
                ScenePose(
                    ground = 236f * u,
                    scrolled = 0f,
                    // In the middle, whatever the view's turn moves the sun by.
                    sunX = 115f * u - pan * SUN_PAN,
                    sunY = (115f + SUNRISE * (1f - a)) * u,
                    sunRadius = (20f + 16f * a) * u,
                    planeX = 0f,
                    planeY = 0f,
                    planeSize = 0.01f,
                    pan = pan,
                )
            }
        }
        LandscapeLayers(
            colors = colors,
            clock = clock,
            pose = pose,
            width = w,
            unit = u,
            stretch = u,
            rise = { 1f },
            page = false,
            plane = false,
            skyHeight = 300f * u,
            life = false,
            sunInFront = done,
        )
        if (done) {
            val mark = remember { Path() }
            val whole = remember(w) {
                Path().apply {
                    // Its middle is the middle of the dial.
                    moveTo(99f * u, 116f * u)
                    lineTo(110f * u, 127f * u)
                    lineTo(131f * u, 104f * u)
                }
            }
            val measure = remember(whole) { PathMeasure().apply { setPath(whole, false) } }
            val ink = soft.onAccent
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val t = ((arrive - 0.55f) / 0.45f).coerceIn(0f, 1f)
                        if (t <= 0f) return@drawBehind
                        mark.rewind()
                        measure.getSegment(0f, measure.length * t, mark, true)
                        drawPath(mark, ink, style = Stroke(6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    },
            )
        }
    }
}

/** The plane that flies the ring of the dial, banking over as it passes the sides. */
@Composable
internal fun DialPlane(progress: () -> Float, live: Boolean, visible: Boolean, modifier: Modifier = Modifier) {
    val s = soft
    val clock = rememberSceneClock(running = live && visible)
    val shown by animateFloatAsState(if (visible) 1f else 0f, tween(500), label = "dial_plane")
    val accent = s.accent
    val dark = s.isDark
    BoxWithConstraints(modifier.fillMaxSize()) {
        val u = constraints.maxWidth / 300f
        PaperPicture(
            key = "plane-${accent.value}-$dark",
            size = with(LocalDensity.current) { (46f * u).toDp() },
            modifier = Modifier.graphicsLayer {
                val angle = progress().coerceIn(0f, 1f) * 2f * PI.toFloat() - PI.toFloat() / 2f
                val r = (133f + 1.6f * clock.swing(3.4f)) * u
                val side = size.width / 2f
                translationX = 150f * u + r * cos(angle) - side
                translationY = 150f * u + r * sin(angle) - side
                // Past a quarter turn the plane rolls over, so it never flies upside down.
                scaleY = (-sin(angle) * 7f).let { if (it >= 0f) it.coerceAtLeast(0.12f) else it.coerceAtMost(-0.12f) }
                    .coerceIn(-1f, 1f)
                rotationZ = angle * 180f / PI.toFloat() + 90f
                alpha = shown
            },
        ) { plane(32f, 32f, 0.56f, 44f, accent, dark) }
    }
}

/** Scraps of colored paper, thrown once when a transfer is complete. */
@Composable
internal fun PaperBurst(play: Boolean, modifier: Modifier = Modifier) {
    val s = soft
    val still = rememberMotionStill()
    // A page opened on a transfer that ended earlier has nothing to celebrate.
    val before = remember { play }
    val t = remember { Animatable(0f) }
    LaunchedEffect(play) {
        if (play && !before && !still) {
            delay(260)
            t.snapTo(0.001f)
            t.animateTo(1f, tween(2100, easing = LinearEasing))
        }
    }
    val scraps = remember(s.accent, s.isDark) {
        val tones = listOf(s.accent, s.butterInk, s.skyInk, s.mintInk, s.pinkInk, if (s.isDark) Color.White else s.accentSoft)
        List(34) { i ->
            val a = -PI.toFloat() * (0.08f + 0.84f * ((i * 37) % 34) / 33f)
            val v = 150f + (i * 53) % 130
            Scrap(cos(a) * v, sin(a) * v, 5f + (i * 7) % 6, 160f + (i * 91) % 420, tones[i % tones.size], i % 3)
        }
    }
    Spacer(
        modifier.drawBehind {
            val p = t.value
            if (p <= 0f || p >= 1f) return@drawBehind
            val u = size.minDimension / 300f
            val time = p * 2.1f
            val drag = (1f - kotlin.math.exp(-2.4f * time)) / 2.4f
            for (scrap in scraps) {
                val x = size.width / 2 + (scrap.vx * drag * 1.7f + sin(time * 4f + scrap.spin) * 5f) * u
                val y = size.height * 0.42f + (scrap.vy * drag * 1.7f + 74f * time * time * 0.62f) * u
                val w = scrap.size * u
                rotate(scrap.spin * time, Offset(x, y)) {
                    val fade = ((1f - p) * 4f).coerceAtMost(1f)
                    when (scrap.shape) {
                        0 -> drawRect(scrap.color, Offset(x - w, y - w / 2), Size(w * 2, w), fade)
                        1 -> drawCircle(scrap.color, w * 0.7f, Offset(x, y), fade)
                        else -> drawRect(scrap.color, Offset(x - w * 0.7f, y - w * 0.7f), Size(w * 1.4f, w * 1.4f), fade)
                    }
                }
            }
        },
    )
}

private class Scrap(val vx: Float, val vy: Float, val size: Float, val spin: Float, val color: Color, val shape: Int)

// ---------------------------------------------------------------- flights

/** This phone, a browser, and the plane that carries the files between them while the link is on. */
@Composable
fun WebLinkFlight(live: Boolean, name: String, modifier: Modifier = Modifier) {
    val s = soft
    val clock = rememberSceneClock(running = live)
    val accent = s.accent
    val dark = s.isDark
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.Bottom,
    ) {
        DevicePicture("Android", name, size = 66.dp)
        BoxWithConstraints(Modifier.weight(1f, fill = false).width(136.dp).height(62.dp)) {
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            val arc = remember(w, h) {
                Path().apply {
                    moveTo(w * 0.03f, h * 0.84f)
                    quadraticTo(w * 0.48f, -h * 0.34f, w * 0.97f, h * 0.78f)
                }
            }
            val measure = remember(arc) { PathMeasure().apply { setPath(arc, false) } }
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val gap = 7.dp.toPx()
                        drawPath(
                            arc,
                            accent,
                            if (live) 0.85f else 0.45f,
                            Stroke(
                                2.dp.toPx(),
                                cap = StrokeCap.Round,
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(0.1f, gap),
                                    if (live) -clock.cycle(0.55f) * gap else 0f,
                                ),
                            ),
                        )
                    },
            )
            PaperPicture(
                key = "plane-${accent.value}-$dark",
                size = 38.dp,
                modifier = Modifier.graphicsLayer {
                    // Resting on the middle of its way when nothing moves.
                    val flying = live && clock.moving
                    val lap = if (flying) clock.cycle(3.6f, 0.45f) else 0.5f
                    val t = (lap / 0.84f).coerceAtMost(1f).let { it * it * (3f - 2f * it) }
                    val at = measure.getPosition(measure.length * t)
                    val dir = measure.getTangent(measure.length * t)
                    val half = size.width / 2f
                    translationX = at.x - half
                    translationY = at.y - half
                    rotationZ = kotlin.math.atan2(dir.y, dir.x) * 180f / PI.toFloat() + 14f
                    val edge = kotlin.math.min(t * 8f, (1f - t) * 8f).coerceIn(0f, 1f)
                    alpha = if (flying) edge else 1f
                    scaleX = 0.7f + 0.3f * if (flying) edge else 1f
                    scaleY = scaleX
                },
            ) { plane(32f, 32f, 0.6f, 30f, accent, dark) }
        }
        DevicePicture("Browser", name, size = 78.dp)
    }
}

/**
 * The plane that leaves this phone for a device on the radar. It flies each time [target] names
 * another device, from the middle to [to], given as distances from the middle.
 */
@Composable
internal fun FlightTo(target: String?, to: Pair<Dp, Dp>?, modifier: Modifier = Modifier) {
    val s = soft
    val still = rememberMotionStill()
    val t = remember { Animatable(1f) }
    val before = remember { arrayOf(target) }
    LaunchedEffect(target) {
        val changed = before[0] != target
        before[0] = target
        if (target != null && changed && !still) {
            t.snapTo(0f)
            t.animateTo(1f, tween(820, easing = CubicBezierEasing(0.4f, 0f, 0.3f, 1f)))
        }
    }
    val accent = s.accent
    val dark = s.isDark
    val end = to ?: return
    PaperPicture(
        key = "plane-${accent.value}-$dark",
        size = 38.dp,
        modifier = modifier.graphicsLayer {
            val p = t.value
            val x = end.first.toPx()
            val y = end.second.toPx()
            // A curve to the right of the straight way there.
            val bow = sin(p * PI.toFloat()) * 0.22f
            translationX = x * p - y * bow
            translationY = y * p + x * bow
            val turn = cos(p * PI.toFloat()) * PI.toFloat() * 0.22f
            val dx = x - y * turn
            val dy = y + x * turn
            rotationZ = kotlin.math.atan2(dy, dx) * 180f / PI.toFloat()
            alpha = if (p >= 1f) 0f else kotlin.math.min(1f, kotlin.math.min(p * 8f, (1f - p) * 5f))
            val size = 0.7f + 0.5f * sin(p * PI.toFloat())
            scaleX = size
            scaleY = size
        },
    ) { plane(32f, 32f, 0.6f, 44f, accent, dark) }
}

// ---------------------------------------------------------------- how small pictures arrive

/** Lets a small picture land: it drops in, a beat after the one before it, and settles. */
@Composable
fun Modifier.landing(index: Int = 0, tilt: Float = 0f): Modifier {
    val still = rememberMotionStill()
    val t = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (t.value < 1f) {
            delay(90L + index * 55L)
            t.animateTo(1f, spring(dampingRatio = 0.56f, stiffness = Spring.StiffnessMediumLow))
        }
    }
    return graphicsLayer {
        val p = t.value
        alpha = (p * 2.4f).coerceIn(0f, 1f)
        val size = 0.55f + 0.45f * p
        scaleX = size
        scaleY = size
        translationY = (1f - p) * -16.dp.toPx()
        rotationZ = tilt + (1f - p) * (if (index % 2 == 0) -16f else 14f)
    }
}

/** A slow float for a picture that rests on a tile. */
fun Modifier.floating(clock: SceneClock, phase: Float = 0f, tilt: Float = 0f): Modifier = graphicsLayer {
    transformOrigin = TransformOrigin.Center
    rotationZ = tilt + 2.2f * clock.swing(5.2f, phase)
    translationY = 2.2f * density * clock.swing(4.1f, phase + 0.3f)
}

/** A picture with small parts that keep it alive, placed over the bottom corner of a tile. */
@Composable
fun FilePile(modifier: Modifier = Modifier, clock: SceneClock, size: Dp = 46.dp) {
    Box(modifier.size(width = size * 1.75f, height = size * 1.7f)) {
        FileKindCover(
            FileKind.Photo,
            "b",
            Modifier
                .align(Alignment.TopEnd)
                .landing(1)
                .floating(clock, 0.1f, 5f),
            size,
        )
        FileKindCover(
            FileKind.Video,
            "",
            Modifier
                .align(Alignment.BottomStart)
                .landing(2)
                .floating(clock, 0.55f, -7f),
            size,
        )
    }
}

/** A laptop with a phone in front of it. */
@Composable
fun DevicePair(modifier: Modifier = Modifier, clock: SceneClock, size: Dp = 74.dp) {
    val s = soft
    val dark = s.isDark
    Box(modifier.size(width = size * 1.35f, height = size)) {
        PaperPicture(
            "pair-laptop-${s.skyInk.value}-$dark",
            size,
            Modifier.align(Alignment.TopEnd).landing(1),
        ) { device(DeviceKind.Laptop, s.skyInk, dark) }
        PaperPicture(
            "pair-phone-${s.accent.value}-$dark",
            size * 0.68f,
            Modifier
                .align(Alignment.BottomStart)
                .offset(x = 6.dp)
                .landing(2)
                .floating(clock, 0.4f),
        ) { device(DeviceKind.Phone, s.accent, dark) }
    }
}
