package app.nexsend.ui.glass

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastCoerceIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

object LastTouch {
    @Volatile var x: Float = 0f
    @Volatile var y: Float = 0f
    @Volatile var timeMs: Long = 0L

    fun record(x: Float, y: Float) {
        this.x = x
        this.y = y
        timeMs = SystemClock.uptimeMillis()
    }

    fun recent(): Offset? =
        if (timeMs > 0L && SystemClock.uptimeMillis() - timeMs < 800L) Offset(x, y) else null
}

private const val PressGlowShader = """
uniform float2 size;
layout(color) uniform half4 color;
uniform float radius;
uniform float2 position;

half4 main(float2 coord) {
    float dist = distance(position, coord);
    float intensity = smoothstep(radius, radius * 0.25, dist);
    return color * intensity;
}
"""

internal class InteractiveHighlight(
    val animationScope: CoroutineScope,
    val position: (size: Size, offset: Offset) -> Offset = { _, offset -> offset },
) {
    private val pressProgressAnim = Animatable(0f)
    private val pressOffsetAnim = Animatable(Offset.Zero, Offset.VectorConverter)
    private val positionAnim = Animatable(Offset.Zero, Offset.VectorConverter)

    private var startPosition = Offset.Zero
    private var size: Size = Size.Zero

    val pressProgress: Float get() = pressProgressAnim.value
    val offset: Offset get() = positionAnim.value - startPosition

    private val shader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        RuntimeShader(PressGlowShader)
    } else {
        null
    }

    val modifier: Modifier = Modifier.pointerInput(animationScope) {
        while (true) {
            coroutineScope {
                var job: Job? = null
                awaitPointerEventScope {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val downPos = down.position
                    val firstOffset = position(
                        Size(this.size.width.toFloat(), this.size.height.toFloat()),
                        downPos,
                    )
                    job = launch { press(firstOffset) }

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                        if (change == null || !change.pressed) {
                            job?.cancel()
                            launch { release() }
                            break
                        }
                        if (change.position != downPos) {
                            val next = position(
                                Size(this.size.width.toFloat(), this.size.height.toFloat()),
                                change.position,
                            )
                            launch { drag(next) }
                        }
                    }
                }
            }
        }
    }

    val drawBehindModifier: Modifier = Modifier.drawBehind {
        this@InteractiveHighlight.size = size
        val progress = pressProgress
        if (progress > 0f && size.minDimension > 0f) {
            drawAt(progress, pressOffsetAnim.value)
        }
    }

    fun DrawScope.drawAt(progress: Float, origin: Offset) {
        if (progress <= 0f || size.minDimension <= 0f) return
        val maxDim = size.maxDimension
        if (maxDim <= 0f) return
        val glow = Color.White.copy(alpha = 0.24f * progress)
        if (shader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val radius = (size.minDimension * 1.45f).coerceAtLeast(maxDim * 0.52f)
            shader.setFloatUniform("size", size.width, size.height)
            shader.setColorUniform("color", glow.toArgb())
            shader.setFloatUniform("radius", radius)
            shader.setFloatUniform(
                "position",
                origin.x.fastCoerceIn(0f, size.width),
                origin.y.fastCoerceIn(0f, size.height),
            )
            drawRect(ShaderBrush(shader), blendMode = BlendMode.Plus)
        } else {
            drawCircle(
                color = glow,
                radius = maxDim * 0.45f,
                center = origin,
                blendMode = BlendMode.Plus,
            )
        }
    }

    private suspend fun press(origin: Offset) {
        startPosition = origin
        pressOffsetAnim.snapTo(origin)
        positionAnim.snapTo(origin)
        pressProgressAnim.animateTo(1f, spring(dampingRatio = 0.92f, stiffness = 700f))
    }

    private suspend fun drag(to: Offset) {
        positionAnim.snapTo(to)
        pressOffsetAnim.snapTo(to)
    }

    private suspend fun release() {
        pressProgressAnim.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 460f))
        positionAnim.animateTo(startPosition, spring(dampingRatio = 0.72f, stiffness = 460f))
    }
}

fun GraphicsLayerScope.liquidPressTransform(
    progress: Float,
    offset: Offset,
    swell: Float = 0.06f,
    follow: Float = 0.08f,
    longPressBloom: Float = 0f,
    bloomAtZero: Float = 0.24f,
    jiggle: Float = 0f,
    anchor: Offset? = null,
) {
    if (size.minDimension <= 0f || (progress <= 0.0001f && longPressBloom <= 0.0001f && jiggle <= 0.0001f)) return
    val centerX = size.width * 0.5f
    val centerY = size.height * 0.5f
    val maxScale = (size.width / (size.width - 4f.coerceAtMost(size.width * 0.1f))).coerceIn(1f, 1.08f)
    val base = 1f + swell * progress + bloomAtZero * longPressBloom

    val jiggleX = if (jiggle > 0.0001f) sin(jiggle * PI * 3.0).toFloat() * exp(-jiggle * 2.5f) * 0.045f else 0f
    val jiggleY = if (jiggle > 0.0001f) cos(jiggle * PI * 3.0).toFloat() * exp(-jiggle * 2.5f) * 0.045f else 0f

    scaleX = (base + jiggleX).coerceIn(0.85f, maxScale + bloomAtZero)
    scaleY = (base - jiggleY).coerceIn(0.85f, maxScale + bloomAtZero)

    val normX = (offset.x / (size.width * 0.5f).coerceAtLeast(1f)).fastCoerceIn(-2f, 2f)
    val normY = (offset.y / (size.height * 0.5f).coerceAtLeast(1f)).fastCoerceIn(-2f, 2f)
    translationX = tanh(normX) * size.width * follow
    translationY = tanh(normY) * size.height * follow

    if (anchor != null && (abs(anchor.x - centerX) > 1f || abs(anchor.y - centerY) > 1f)) {
        val biasX = ((anchor.x - centerX) / size.width.coerceAtLeast(1f)).fastCoerceIn(-0.4f, 0.4f)
        val biasY = ((anchor.y - centerY) / size.height.coerceAtLeast(1f)).fastCoerceIn(-0.4f, 0.4f)
        translationX += biasX * 2f * progress
        translationY += biasY * 2f * progress
    }
}

@Stable
class JellyPress(
    val progress: Animatable<Float, *>,
    val jiggle: Animatable<Float, *>,
    val bloom: Animatable<Float, *>,
    val dragOffset: Animatable<Offset, *>,
) {
    var downMs by mutableLongStateOf(0L)
}

@Composable
fun rememberJellyPress(): JellyPress = remember {
    JellyPress(
        progress = Animatable(0f),
        jiggle = Animatable(0f),
        bloom = Animatable(0f),
        dragOffset = Animatable(Offset.Zero, Offset.VectorConverter),
    )
}

fun Modifier.jellyGlassPress(
    jelly: JellyPress,
    scope: CoroutineScope,
    interactionSource: MutableInteractionSource? = null,
    enabled: Boolean = true,
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = pointerInput(enabled, onClick, onLongPress) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val downTime = SystemClock.uptimeMillis()
        jelly.downMs = downTime
        val downInteraction = PressInteraction.Press(down.position)
        interactionSource?.let { src -> scope.launch { src.emit(downInteraction) } }

        val pressJob = scope.launch {
            jelly.jiggle.snapTo(0f)
            jelly.progress.animateTo(1f, spring(dampingRatio = 0.88f, stiffness = 620f))
        }

        val longJob = if (onLongPress != null) {
            scope.launch {
                delay(420L)
                jelly.bloom.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 360f))
                onLongPress()
            }
        } else null

        val up = waitForUpOrCancellation()
        longJob?.cancel()
        pressJob.cancel()

        val held = SystemClock.uptimeMillis() - downTime
        scope.launch {
            val needHold = (GlassMotion.MinPressMillis - held).coerceAtLeast(0L)
            if (needHold > 0L) delay(needHold)
            launch { jelly.bloom.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 420f)) }
            launch { jelly.dragOffset.animateTo(Offset.Zero, spring(dampingRatio = 0.6f, stiffness = 380f)) }
            launch { jelly.progress.animateTo(0f, spring(dampingRatio = 0.6f, stiffness = 460f)) }
            jelly.jiggle.snapTo(0f)
            jelly.jiggle.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 320f))
        }

        if (up != null) {
            interactionSource?.let { src -> scope.launch { src.emit(PressInteraction.Release(downInteraction)) } }
            LastTouch.record(up.position.x, up.position.y)
            onClick()
        } else {
            interactionSource?.let { src -> scope.launch { src.emit(PressInteraction.Cancel(downInteraction)) } }
        }
    }
}

fun GraphicsLayerScope.jellyGlassTransform(jelly: JellyPress, reduceMotion: Boolean) {
    if (reduceMotion) return
    liquidPressTransform(
        progress = jelly.progress.value,
        offset = jelly.dragOffset.value,
        swell = 0.06f,
        longPressBloom = jelly.bloom.value,
        jiggle = jelly.jiggle.value,
    )
}

@Stable
class LiquidStretchState(
    val offsetX: Animatable<Float, *> = Animatable(0f),
    val offsetY: Animatable<Float, *> = Animatable(0f),
    val scaleX: Animatable<Float, *> = Animatable(1f),
    val scaleY: Animatable<Float, *> = Animatable(1f),
)

@Composable
fun rememberLiquidStretchState(): LiquidStretchState = remember { LiquidStretchState() }

@Stable
class DampedDragAnimation(
    val scope: CoroutineScope,
    val initialValue: Float,
    val valueRange: ClosedFloatingPointRange<Float>,
    val visibilityThreshold: Float = 0.001f,
    val initialScale: Float = 1f,
    val pressedScale: Float = 1.15f,
    val onDragStarted: DampedDragAnimation.(position: Offset) -> Unit = {},
    val onDragStopped: DampedDragAnimation.() -> Unit = {},
    val onDrag: DampedDragAnimation.(size: IntSize, dragAmount: Offset) -> Unit = { _, _ -> },
) {
    private val valueAnim = Animatable(initialValue)
    private val progressAnim = Animatable(0f)
    private val velocityAnim = Animatable(0f)

    val value: Float get() = valueAnim.value
    val progress: Float get() = progressAnim.value
    val targetValue: Float get() = valueAnim.targetValue
    val velocity: Float get() = velocityAnim.value
    val scaleX: Float get() = initialScale + (pressedScale - initialScale) * progress
    val scaleY: Float get() = initialScale + (pressedScale - initialScale) * progress

    var isDragging by mutableStateOf(false)
        private set

    fun updateValue(value: Float) {
        val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
        if (!isDragging) {
            scope.launch {
                valueAnim.animateTo(clamped, GlassMotion.settle())
            }
        }
    }

    fun snapValue(value: Float) {
        val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
        scope.launch {
            valueAnim.snapTo(clamped)
        }
    }

    val modifier: Modifier = Modifier.pointerInput(valueRange) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            isDragging = true
            onDragStarted(down.position)
            scope.launch { progressAnim.animateTo(1f, Fluid.pressIn()) }

            var lastPos = down.position
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull()
                if (change == null || !change.pressed) {
                    break
                }
                val delta = change.position - lastPos
                lastPos = change.position
                if (delta != Offset.Zero) {
                    onDrag(size, delta)
                    scope.launch {
                        velocityAnim.snapTo(delta.x)
                    }
                }
            }

            isDragging = false
            onDragStopped()
            scope.launch {
                progressAnim.animateTo(0f, Fluid.pressOut())
                velocityAnim.animateTo(0f, Fluid.follow())
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun GlassTouchTracker(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    @Suppress("DEPRECATION")
    Box(
        modifier.pointerInteropFilter { event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP) {
                LastTouch.record(event.rawX, event.rawY)
            }
            false
        },
    ) {
        content()
    }
}
