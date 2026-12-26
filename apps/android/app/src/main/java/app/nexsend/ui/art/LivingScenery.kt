package app.nexsend.ui.art

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.nexsend.ui.theme.SoftSkin
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sin

/*
 * The landscape in motion. Every part is recorded once into a layer of its own, which the graphics
 * chip keeps as a finished picture; from then on a frame only moves those pictures. Nothing here is
 * composed, measured or drawn again while the page scrolls or the scene drifts.
 */

private val Glide = CubicBezierEasing(0.3f, 0f, 0.1f, 1f)
private val Settle = CubicBezierEasing(0.16f, 0.84f, 0.24f, 1f)

/** How much of the view's turn the sun follows. */
internal const val SUN_PAN = 0.08f

/** Where everything in the scene is, in pixels from the top left of the window. */
@Immutable
data class ScenePose(
    /** The line where the landscape ends and the page begins. */
    val ground: Float,
    /** How far the page has been scrolled away from its start. */
    val scrolled: Float,
    val sunX: Float,
    val sunY: Float,
    val sunRadius: Float,
    val planeX: Float,
    val planeY: Float,
    /** The size of the plane, as pixels for one of its units. */
    val planeSize: Float,
    /** How far the view is turned to the side. */
    val pan: Float,
    /** How far the land is raised above the page's edge. */
    val lift: Float = 0f,
    /** How much of the plane's trail is shown, from 0 to 1. */
    val trail: Float = 1f,
) {
    fun towards(o: ScenePose, t: Float) = ScenePose(
        ground + (o.ground - ground) * t,
        scrolled + (o.scrolled - scrolled) * t,
        sunX + (o.sunX - sunX) * t,
        sunY + (o.sunY - sunY) * t,
        sunRadius + (o.sunRadius - sunRadius) * t,
        planeX + (o.planeX - planeX) * t,
        planeY + (o.planeY - planeY) * t,
        planeSize + (o.planeSize - planeSize) * t,
        pan + (o.pan - pan) * t,
        lift + (o.lift - lift) * t,
        trail + (o.trail - trail) * t,
    )
}

/** A child of its own size at the top left, which takes no room and is moved by its layer. */
private fun Modifier.afloat(width: Float, height: Float): Modifier = layout { measurable, _ ->
    val placed = measurable.measure(
        Constraints.fixed(ceil(width).toInt().coerceAtLeast(1), ceil(height).toInt().coerceAtLeast(1)),
    )
    layout(0, 0) { placed.place(0, 0) }
}

/** One part, drawn once at the given size and then only moved. */
@Composable
private fun SceneLayer(
    width: Float,
    height: Float,
    move: GraphicsLayerScope.() -> Unit,
    kept: Boolean = true,
    draw: DrawScope.() -> Unit,
) {
    Spacer(
        Modifier
            .afloat(width, height)
            .graphicsLayer {
                // Kept as a picture by the graphics chip until its drawing changes.
                compositingStrategy = if (kept) CompositingStrategy.Offscreen else CompositingStrategy.ModulateAlpha
                transformOrigin = TransformOrigin(0f, 0f)
                move()
            }
            .drawBehind(draw),
    )
}

/**
 * A landscape that lives: the sun breathes, the plane floats on its trail, mist and light move over
 * the water, trees sway, stars twinkle and birds pass.
 *
 * @param width the width to fill, in pixels
 * @param unit pixels for one unit of the scene, upwards
 * @param stretch pixels for one unit of the scene, sideways
 * @param rise 0 before the scene has come up, 1 when it stands
 * @param page whether the page's own edge is drawn over the land
 * @param life whether birds, snow and shooting stars pass
 * @param trail how long the plane's dotted path is
 * @param sunInFront the sun stands before the land, plain, to carry a mark
 */
@Composable
internal fun LandscapeLayers(
    colors: SceneColors,
    clock: SceneClock,
    pose: State<ScenePose>,
    width: Float,
    unit: Float,
    stretch: Float,
    rise: () -> Float,
    page: Boolean = true,
    plane: Boolean = true,
    skyHeight: Float,
    life: Boolean = true,
    sunInFront: Boolean = false,
    trail: Float = 80f,
) {
    val parts = remember(colors) { sceneParts(colors) }
    val left = -Ridge.MARGIN
    val span = SCENE_WIDTH + Ridge.MARGIN * 2

    // Sky. It hangs from the horizon, so its palest part stays behind the title.
    SceneLayer(width, skyHeight, { translationY = pose.value.ground - skyHeight + 12f * unit }, kept = false) {
        drawRect(
            Brush.verticalGradient(
                0f to colors.skyTop,
                0.35f to colors.skyTop,
                1f to mix(colors.skyTop, colors.skyLow, 0.86f),
            ),
        )
    }

    if (colors.dark) {
        val starsHeight = 216f * unit
        for (group in 0 until STAR_GROUPS) {
            SceneLayer(
                width,
                starsHeight,
                {
                    val p = pose.value
                    translationY = p.ground - starsHeight - 70f * unit + p.scrolled * 0.45f
                    translationX = p.pan * 0.1f
                    alpha = 0.72f + 0.28f * clock.swing(4.2f + group * 1.7f, group / 3f)
                },
                kept = false,
            ) {
                scale(size.width / SCENE_WIDTH, unit, Offset.Zero) { stars(group, 210f) }
            }
        }
        if (colors.skin == SoftSkin.Snow) {
            for (band in 0..1) {
                val h = 230f * unit
                SceneLayer(
                    span * stretch,
                    h,
                    {
                        val p = pose.value
                        translationX = left * stretch + p.pan * 0.15f +
                            clock.swing(19f + band * 6f, band * 0.4f) * 22f * unit
                        translationY = p.ground - 288f * unit + p.scrolled * 0.4f
                        scaleY = 1f + 0.1f * clock.swing(9f + band * 4f, band * 0.3f)
                        alpha = 0.8f + 0.2f * clock.swing(7f + band * 3f, band * 0.5f)
                    },
                ) {
                    scale(stretch, unit, Offset.Zero) { translate(-left, 0f) { aurora(colors.accent, band) } }
                }
            }
        }
        if (life) ShootingStar(clock, pose, width, unit)
    }

    // The sun: its rings breathe, the disc rises with the scene.
    val sunBox = 7.4f * BASE_SUN * unit
    val sunMove: GraphicsLayerScope.(Float) -> Unit = { breath ->
        val p = pose.value
        val size = p.sunRadius / (BASE_SUN * unit) * breath
        transformOrigin = TransformOrigin.Center
        scaleX = size
        scaleY = size
        translationX = p.sunX - sunBox / 2 + p.pan * SUN_PAN
        translationY = p.sunY - sunBox / 2 + p.scrolled * 0.35f + (1f - rise()) * 110f * unit
    }
    SceneLayer(sunBox, sunBox, { sunMove(1f + 0.035f * clock.swing(7f)) }) {
        sunHalo(center, BASE_SUN * unit, colors.accent)
    }
    val disc: @Composable () -> Unit = {
        SceneLayer(sunBox, sunBox, { sunMove(1f) }) {
            sunDisc(center, BASE_SUN * unit, if (sunInFront) colors.accent else colors.sunDisc, colors.dark)
        }
    }
    if (!sunInFront) disc()

    if (life && !colors.dark && colors.skin != SoftSkin.Snow) Birds(clock, pose, width, unit)

    if (plane) {
        PlaneTrail(colors, clock, pose, unit, trail, rise)
        PlaneLayer(colors, clock, pose, width, unit, rise)
    }

    parts.forEachIndexed { i, part ->
        val h = (part.bottom - part.top) * unit
        // Far parts come up first and least; each nearer one follows from lower down.
        val from = (26f + 22f * i) * unit
        val trunk = part.trunk
        if (trunk != null) {
            val foot = (trunk.start + trunk.endInclusive) / 2f
            val w = (trunk.endInclusive - trunk.start + 6f) * unit
            SceneLayer(
                w,
                h,
                {
                    val p = pose.value
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    rotationZ = 0.9f * clock.swing(5.5f, foot / 300f) + 0.35f * clock.swing(2.3f, foot / 170f)
                    translationX = foot * stretch - w / 2 + p.pan * part.depth
                    translationY = p.ground - p.lift + (part.top - PAGE_LINE) * unit +
                        p.scrolled * (1f - part.depth) * LAG + (1f - rise()) * from
                },
            ) {
                scale(unit, unit, Offset.Zero) { translate(-(trunk.start - 3f), -part.top) { part.draw(this) } }
            }
        } else {
            SceneLayer(
                span * stretch,
                h,
                {
                    val p = pose.value
                    translationX = left * stretch + p.pan * part.depth +
                        if (part.drift > 0f) clock.swing(23f, part.depth) * part.drift * unit else 0f
                    translationY = p.ground - p.lift + (part.top - PAGE_LINE) * unit +
                        p.scrolled * (1f - part.depth) * LAG + (1f - rise()) * from
                    if (part.drift in 1f..20f) alpha = 0.8f + 0.2f * clock.swing(3.1f)
                },
            ) {
                scale(stretch, unit, Offset.Zero) { translate(-left, -part.top) { part.draw(this) } }
            }
        }
    }

    if (sunInFront) disc()

    if (life && colors.skin == SoftSkin.Snow) Snowfall(colors, clock, pose, width, unit)

    if (page) {
        val top = PAGE_LINE - 16f
        val strip = 48f * unit
        val move: GraphicsLayerScope.() -> Unit = {
            val p = pose.value
            translationX = left * stretch + p.pan
            translationY = p.ground - 16f * unit
        }
        // Paper beneath the sheet, for the land that lags behind while the page scrolls.
        SceneLayer(
            span * stretch,
            330f * unit,
            {
                move()
                translationY += strip - 4f * unit
            },
            kept = false,
        ) { drawRect(colors.canvas) }
        SceneLayer(span * stretch, strip, move) {
            scale(stretch, unit, Offset.Zero) { translate(-left, -top) { pageEdge(colors) } }
        }
    }
}

private const val BASE_SUN = 40f

/** How much of a scroll the farthest land keeps back. */
private const val LAG = 0.42f

/** Three birds that cross the sky now and then. */
@Composable
private fun Birds(clock: SceneClock, pose: State<ScenePose>, width: Float, unit: Float) {
    val wing = remember { Path() }
    val h = 60f * unit
    SceneLayer(
        90f * unit,
        h,
        {
            val p = pose.value
            // A crossing takes most of the cycle; the rest of it the sky is empty.
            val t = clock.cycle(34f, 0.3f)
            translationX = -90f * unit + (width + 120f * unit) * (t / 0.8f)
            translationY = p.ground - (172f + 14f * sin(t * 9f)) * unit + p.scrolled * 0.4f
            alpha = if (!clock.moving || t > 0.8f) 0f else 0.5f * p.trail * min(1f, min(t * 12f, (0.8f - t) * 12f))
        },
        kept = false,
    ) {
        if (!clock.moving) return@SceneLayer
        val t = clock.seconds
        for ((i, at) in BirdPlaces.withIndex()) {
            val flap = sin(t * (6.2f - i * 0.5f) + i * 1.9f) * if (sin(t * 0.9f + i) > -0.2f) 1f else 0.25f
            val s = (5.4f - i * 0.7f) * unit
            val x = at.x * unit
            val y = at.y * unit
            wing.rewind()
            wing.moveTo(x - s, y - flap * s * 0.55f)
            wing.quadraticTo(x - s * 0.45f, y - s * 0.4f, x, y)
            wing.quadraticTo(x + s * 0.45f, y - s * 0.4f, x + s, y - flap * s * 0.55f)
            drawPath(wing, Color(0xFF2B2A27), 0.7f, Stroke(1.3f * unit, cap = StrokeCap.Round))
        }
    }
}

private val BirdPlaces = listOf(Offset(66f, 22f), Offset(48f, 32f), Offset(30f, 20f))

/** Snow that falls and drifts over the land, thinning out towards the title. */
@Composable
private fun Snowfall(colors: SceneColors, clock: SceneClock, pose: State<ScenePose>, width: Float, unit: Float) {
    val h = 150f * unit
    SceneLayer(
        width,
        h,
        {
            val p = pose.value
            translationY = p.ground - h - 4f * unit + p.scrolled * 0.2f
        },
        kept = false,
    ) {
        val t = clock.seconds
        for (i in 0 until 26) {
            val fall = (t * (0.055f + (i % 5) * 0.012f) + i * 0.173f) % 1f
            val x = ((i * 61 + 23) % 412) / 412f * size.width +
                sin(t * (0.5f + (i % 3) * 0.2f) + i) * 9f * unit
            val fade = min(1f, min(fall * 3f, (1f - fall) * 6f))
            drawCircle(
                Color.White,
                (0.9f + (i % 4) * 0.5f) * unit,
                Offset(x, fall * h),
                (if (colors.dark) 0.6f else 0.95f) * fade,
            )
        }
    }
}

/** A shooting star, every so often, high on the left. */
@Composable
private fun ShootingStar(clock: SceneClock, pose: State<ScenePose>, width: Float, unit: Float) {
    val length = 58f * unit
    SceneLayer(
        length,
        3f * unit,
        {
            val p = pose.value
            val round = clock.cycle(13f, 0.35f)
            val t = round / 0.075f
            transformOrigin = TransformOrigin(1f, 0.5f)
            rotationZ = 24f
            translationX = width * 0.34f + t * 130f * unit - length
            translationY = p.ground - 236f * unit + t * 58f * unit
            alpha = if (!clock.moving || t > 1f) 0f else sin(t * 3.1416f) * 0.9f
        },
        kept = false,
    ) {
        drawLine(
            Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0f), Color.White)),
            Offset(0f, center.y),
            Offset(size.width, center.y),
            1.6f * unit,
            StrokeCap.Round,
        )
    }
}

/** The dotted path the plane has left behind it, whose dots keep flowing away. */
@Composable
private fun PlaneTrail(
    colors: SceneColors,
    clock: SceneClock,
    pose: State<ScenePose>,
    unit: Float,
    length: Float,
    rise: () -> Float,
) {
    // Drawn for the plane at its usual size; the layer sizes it to the plane it follows.
    val base = 0.42f
    val w = length * unit
    val h = length * 0.4f * unit
    val path = remember(unit, length) {
        Path().apply {
            moveTo(2f * unit, length * 0.1f * unit)
            quadraticTo(length * 0.5f * unit, length * 0.62f * unit, (length - 26f) * unit, 2f * unit)
        }
    }
    SceneLayer(
        w,
        h,
        {
            val p = pose.value
            val size = p.planeSize / (base * unit)
            transformOrigin = TransformOrigin(1f, 0f)
            scaleX = size
            scaleY = size
            translationX = p.planeX - w + p.pan * 0.3f
            translationY = p.planeY + 14f * unit * size + p.scrolled * 0.25f
            alpha = 0.8f * p.trail * ((rise() - 0.55f) / 0.45f).coerceIn(0f, 1f)
        },
        kept = false,
    ) {
        val gap = 6.4f * unit
        val dots = PathEffect.dashPathEffect(floatArrayOf(0.1f, gap), clock.cycle(1.1f) * gap)
        drawPath(path, colors.accent, style = Stroke(2f * unit, cap = StrokeCap.Round, pathEffect = dots))
    }
}

/** The plane: it glides in from the left when the app opens, then floats where it belongs. */
@Composable
private fun PlaneLayer(
    colors: SceneColors,
    clock: SceneClock,
    pose: State<ScenePose>,
    width: Float,
    unit: Float,
    rise: () -> Float,
) {
    val base = 0.42f * unit
    val side = 108f * base
    SceneLayer(
        side,
        side,
        {
            val p = pose.value
            val away = 1f - rise()
            // Every so often the plane dips and climbs again, as if it met some wind.
            val gust = clock.cycle(17f, 0.2f).let { t -> if (clock.moving && t < 0.16f) sin(t / 0.16f * 6.2832f) else 0f }
            transformOrigin = TransformOrigin.Center
            scaleX = p.planeSize / base
            scaleY = p.planeSize / base
            rotationZ = 4f - 3.4f * clock.swing(6f, 0.1f) + away * 26f - gust * 9f
            translationX = p.planeX - side / 2 + p.pan * 0.3f +
                (3.4f * clock.swingAcross(6f) + gust * 5f) * unit - away * (p.planeX + width * 0.2f)
            translationY = p.planeY - side / 2 + p.scrolled * 0.25f +
                (4.2f * clock.swing(6f) + gust * 9f) * unit + sin(away * 3.1416f) * 60f * unit
        },
    ) {
        translate(center.x, center.y) { scale(base, base, Offset.Zero) { planeShape(colors.accent, colors.dark) } }
    }
}

// ---------------------------------------------------------------- the scenery behind the pages

/** The pages the scenery stands behind, each looking a little further along the same land. */
enum class SceneryPage(internal val look: Float, internal val large: Boolean = false) {
    Home(0f, large = true),
    Files(-34f),
    Transfer(-62f),
    Connect(-92f),
    Settings(-122f),
    Network(-140f),
}

val LocalSceneryPage = staticCompositionLocalOf { SceneryPage.Home }
val LocalScenery = staticCompositionLocalOf<SceneryHost?> { null }

/**
 * Ties the scenery to the list on the page in front of it. The landscape stands under the first
 * item of that list, which is the page's title, and leaves with it when the list is scrolled.
 */
@Stable
class SceneryHost {
    internal val lists = mutableStateMapOf<SceneryPage, LazyListState>()
    internal val titleEnds = mutableStateMapOf<SceneryPage, Float>()

    /** The top of the pages, below the header, in pixels. */
    var pageTop by mutableFloatStateOf(0f)

    /** The left edge of the page's text, in pixels. */
    var pageStart by mutableFloatStateOf(0f)

    /** Reported by the title: where its longest line ends, so the sun keeps clear of it. */
    fun titleEndsAt(page: SceneryPage, x: Float) {
        if (titleEnds[page] != x) titleEnds[page] = x
    }

    /** The height of each of the first items, as they were last seen. */
    private val heights = Array(SceneryPage.entries.size) { IntArray(TRACKED) }

    /**
     * How far below the top of the page the title ends, and how far the list has been scrolled.
     * Null when the list has not been laid out; far above the screen when the title is long gone.
     */
    internal fun titleBottom(page: SceneryPage): Pair<Float, Float>? {
        val info = lists[page]?.layoutInfo ?: return null
        val first = info.visibleItemsInfo.firstOrNull() ?: return null
        val seen = heights[page.ordinal]
        for (item in info.visibleItemsInfo) if (item.index < TRACKED) seen[item.index] = item.size
        if (first.index >= TRACKED) return GONE to -GONE
        var top = first.offset.toFloat()
        for (i in 0 until first.index) {
            if (seen[i] == 0) return GONE to -GONE
            top -= seen[i] + info.mainAxisItemSpacing
        }
        return (top + info.beforeContentPadding + seen[0]) to -top
    }

    private companion object {
        const val TRACKED = 6
        const val GONE = -100_000f
    }
}

/** The list state for a page, known to the scenery behind it. */
@Composable
fun rememberSceneryListState(): LazyListState {
    val state = rememberLazyListState()
    val host = LocalScenery.current
    val page = LocalSceneryPage.current
    DisposableEffect(host, page, state) {
        host?.lists?.set(page, state)
        onDispose { if (host?.lists?.get(page) === state) host.lists.remove(page) }
    }
    return state
}

private class PageMove(val from: ScenePose?, val progress: Animatable<Float, *>)

private class LastPose { var value: ScenePose? = null }

/** The scenery behind the whole app. Moving to another page turns the view along the land. */
@Composable
fun PageScenery(host: SceneryHost, page: SceneryPage, modifier: Modifier = Modifier) {
    val colors = rememberSceneColors()
    val still = rememberMotionStill()
    val density = LocalDensity.current
    var width by remember { mutableFloatStateOf(0f) }

    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { width = it.width.toFloat() }
            .testTag("page_scenery"),
    ) {
        if (width <= 0f) return@Box
        val px = density.density
        val stretch = width / SCENE_WIDTH
        val unit = (stretch / px).coerceIn(0.84f, 1.3f) * px

        // The scene comes up once, when the app opens.
        var shown by rememberSaveable { mutableStateOf(false) }
        val rise = remember { Animatable(if (shown || still) 1f else 0f) }
        LaunchedEffect(Unit) {
            shown = true
            if (rise.value < 1f) rise.animateTo(1f, tween(1500, easing = Settle))
        }

        val last = remember { LastPose() }
        val move = remember(page) {
            PageMove(last.value, Animatable(if (last.value == null || still) 1f else 0f))
        }
        LaunchedEffect(move) {
            if (move.progress.value < 1f) move.progress.animateTo(1f, tween(720, easing = Glide))
        }

        val pose = remember(page, move, width, unit) {
            derivedStateOf {
                val at = host.titleBottom(page)
                val target = if (at == null) {
                    last.value ?: standing(host, page, width, unit, px, 100f * px, 0f)
                } else {
                    standing(host, page, width, unit, px, at.first, at.second)
                }
                val t = move.progress.value
                val now = if (t >= 1f || move.from == null) target else move.from.towards(target, t)
                now.also { last.value = it }
            }
        }
        val visible by remember(pose) { derivedStateOf { pose.value.ground > -20f * unit } }
        val clock = rememberSceneClock(running = visible)

        if (visible) {
            Crossfade(targetState = colors, animationSpec = tween(if (still) 0 else 650), label = "scenery") { shownColors ->
                Box(Modifier.fillMaxSize()) {
                    LandscapeLayers(
                        colors = shownColors,
                        clock = clock,
                        pose = pose,
                        width = width,
                        unit = unit,
                        stretch = stretch,
                        rise = { rise.value },
                        skyHeight = 560f * unit,
                    )
                }
            }
        }
    }
}

/** Where the scene stands behind a page whose title ends [title] pixels below the page's top. */
private fun standing(
    host: SceneryHost,
    page: SceneryPage,
    width: Float,
    unit: Float,
    px: Float,
    title: Float,
    scrolled: Float,
): ScenePose {
    val titleBottom = (host.pageTop + title).coerceAtLeast(-300f * unit)
    // On Home the land ends at the tiles; elsewhere it ends just under the control below the title.
    val ground = titleBottom + if (page.large) 14f * px else 78f * px
    val radius = (if (page.large) 40f else 26f) * unit
    val above = (if (page.large) 124f else 98f) * unit
    val usual = width - (if (page.large) 106f else 94f) * unit
    // The sun keeps clear of the title: beside it where there is room, otherwise below it.
    val end = host.titleEnds[page]?.let { host.pageStart + it } ?: 0f
    val beside = end + radius + 12f * px
    val fits = beside <= width + radius * 0.25f
    // The plane keeps clear of the title too, and its trail fades where the title needs the room.
    val glide = maxOf(usual - (if (page.large) 70f else 68f) * unit, end + 30f * px)
        .coerceAtMost(width - 74f * unit)
    // On Home the trail hangs over the second line of the title, which only a wide screen allows.
    val room = if (page.large) width - 380f * px else glide - 54f * unit - end
    return ScenePose(
        ground = ground,
        scrolled = scrolled.coerceIn(0f, 700f * unit),
        sunX = if (fits) maxOf(usual, beside) else usual,
        sunY = if (fits) ground - above else ground - above * 0.62f,
        sunRadius = radius,
        planeX = glide,
        planeY = ground - (if (page.large) 188f else 132f) * unit,
        planeSize = (if (page.large) 0.42f else 0.28f) * unit,
        pan = page.look * unit * 0.42f,
        lift = if (page.large) 18f * unit else 0f,
        trail = (1f + room / (8f * px)).coerceIn(0f, 1f),
    )
}
