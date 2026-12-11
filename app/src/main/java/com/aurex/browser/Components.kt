package com.aurex.browser

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.zIndex
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.max
import kotlin.math.sin
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

// ── Drag handle + drag-to-reorder row (YouTube-style card drag) ──────────────

/**
 * A card row that is picked up after a long press and reorders vertically.
 * The parent owns the list: this composable only reports the move, so a single
 * reorder can never be applied twice. One shared [ReorderState] lets every
 * sibling card shift out of the way while a card is held, so the list feels
 * like physical cards being swapped instead of a text row being dragged.
 */
class ReorderState {
    var activeIndex by mutableIntStateOf(-1)
    var targetIndex by mutableIntStateOf(-1)
    var dragOffset by mutableFloatStateOf(0f)
    internal var rowHeight by mutableFloatStateOf(54f)

    internal fun reset() {
        activeIndex = -1
        targetIndex = -1
        dragOffset = 0f
    }
}

/**
 * Apple iOS 27 fluid vertical drag-to-reorder row:
 *  - Lifted row always floats on top (`zIndex = 24f`) with soft elevation, scale, and zero clipping.
 *  - Passes a dedicated `handleModifier` to [content] so dragging vertically on the `≡` grip starts
 *    INSTANTLY (zero long-press wait), while long-pressing anywhere on the row also works!
 *  - Exact pitch calculation (`rowHeight + itemSpacing`) + list-bounds clamping prevents drift.
 *  - Neighbor rows glide smoothly out of the way with spring physics + `Hx.TICK` on every slot crossed.
 */
@Composable
fun <T> DragReorderRow(
    item: T,
    index: Int,
    items: List<T>,
    onReorder: (from: Int, to: Int) -> Unit,
    state: ReorderState = remember { ReorderState() },
    itemSpacing: Dp = 6.dp,
    modifier: Modifier = Modifier,
    content: @Composable (item: T, dragging: Boolean, handleModifier: Modifier) -> Unit
) {
    val view = LocalView.current
    val localDensity = androidx.compose.ui.platform.LocalDensity.current
    val spacingPx = with(localDensity) { itemSpacing.toPx() }
    val step = (state.rowHeight + spacingPx).coerceAtLeast(1f)
    val dragging = state.activeIndex == index
    val active = state.activeIndex
    val target = state.targetIndex
    val currentOnReorder by rememberUpdatedState(onReorder)

    val shiftTarget = when {
        active < 0 || dragging -> 0f
        index > active && index <= target -> -step
        index < active && index >= target -> step
        else -> 0f
    }
    val shiftState = androidx.compose.animation.core.animateFloatAsState(
        shiftTarget,
        spring(dampingRatio = 0.78f, stiffness = 580f),
        label = "cardShift"
    )
    val scaleState = androidx.compose.animation.core.animateFloatAsState(
        if (dragging) 1.032f else 1f,
        spring(dampingRatio = 0.68f, stiffness = 500f),
        label = "cardPickup"
    )

    fun startDrag() {
        state.activeIndex = index
        state.targetIndex = index
        state.dragOffset = 0f
        performDragStart(view)
    }

    fun stepDrag(dy: Float) {
        val minOff = -index * step - step * 0.20f
        val maxOff = (items.lastIndex - index).coerceAtLeast(0) * step + step * 0.20f
        state.dragOffset = (state.dragOffset + dy).coerceIn(minOff, maxOff)
        val moved = (state.dragOffset / step).roundToInt()
        val newTarget = (index + moved).coerceIn(0, items.lastIndex.coerceAtLeast(0))
        if (newTarget != state.targetIndex) {
            performPress(view)
            state.targetIndex = newTarget
        }
    }

    fun endDrag() {
        val from = state.activeIndex
        val to = state.targetIndex
        state.reset()
        Haptics.fire(view, Hx.DRAG_END)
        if (from >= 0 && to >= 0 && from != to && items.isNotEmpty()) {
            currentOnReorder(from, to)
        }
    }

    // Immediate vertical drag on the dedicated `≡` grip handle (0ms delay!)
    val handleModifier = Modifier.pointerInput(index, items.size, step) {
        detectVerticalDragGestures(
            onDragStart = { startDrag() },
            onDragCancel = { state.reset() },
            onDragEnd = { endDrag() },
            onVerticalDrag = { change, dragAmount ->
                change.consume()
                stepDrag(dragAmount)
            }
        )
    }

    // Secondary: long-press anywhere on the row also lifts and drags
    val longPressDragModifier = Modifier.pointerInput(index, items.size, step) {
        detectDragGesturesAfterLongPress(
            onDragStart = { startDrag() },
            onDragCancel = { state.reset() },
            onDragEnd = { endDrag() },
            onDrag = { change, dragAmount ->
                change.consume()
                stepDrag(dragAmount.y)
            }
        )
    }

    Box(
        modifier = Modifier
            .zIndex(if (dragging) 24f else 0f)
            .then(longPressDragModifier)
            .graphicsLayer {
                translationY = if (dragging) state.dragOffset else shiftState.value
                val sc = scaleState.value
                scaleX = sc
                scaleY = sc
                shadowElevation = if (dragging) 20.dp.toPx() else 0f
            }
            .then(modifier)
            .onGloballyPositioned {
                if (it.size.height > 0) state.rowHeight = it.size.height.toFloat()
            }
    ) {
        content(item, dragging, handleModifier)
    }
}

// ── Buttons ── Neumorphism + Liquid Glass mix ────────────────────────────────

@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    iconSize: Dp = 20.dp,
    tint: Color = TextPrimary,
    filled: Boolean = true,
    accent: Boolean = false,
    enabled: Boolean = true,
    badge: String? = null,
    onLongClick: (() -> Unit)? = null
) {
    val style = LocalGlassStyle.current
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val bg = when {
            accent -> Modifier.tintedGlass(CircleShape, style.accent, swell = 0.08f)
            filled -> Modifier.glassTile(CircleShape, 0.14f)
            else -> Modifier
        }
        GlowPress(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxSize().then(bg),
            shape = CircleShape,
            enabled = enabled,
            glassBody = accent
        ) {
            Icon(
                icon, contentDescription,
                tint = if (accent) onAccent(style.accent) else tint.copy(alpha = if (enabled) 1f else 0.38f),
                modifier = Modifier.size(iconSize)
            )
        }
        if (badge != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
                    .heightIn(min = 16.dp)
                    .widthIn(min = 16.dp)
                    .background(style.accent, Capsule)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    badge, color = onAccent(style.accent), fontSize = 9.sp,
                    fontWeight = FontWeight.Bold, lineHeight = 10.sp
                )
            }
        }
    }
}

@Composable
fun GlassPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    accent: Boolean = false,
    accentColor: Color? = null,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null
) {
    val style = LocalGlassStyle.current
    val color = accentColor ?: style.accent
    val filledAccent = accent || accentColor != null
    val fg = if (filledAccent) onAccent(color) else TextPrimary
    val bg = if (filledAccent) {
        Modifier.tintedGlass(Capsule, color, swell = 0.045f)
    } else {
        Modifier.glassTile(Capsule, 0.12f)
    }
    GlowPress(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.then(bg),
        shape = Capsule,
        enabled = enabled,
        glassBody = filledAccent
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(17.dp))
            Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

// ── Toggle ── Neumorphic Apple-style Switch ──────────────────────────────────

// Liquid-glass switch (iOS 26 style): 51x31 track, system green when on, a white pill thumb that
// turns into a bigger clear glass lens while it is pressed and while it travels.
private val SwitchGreen = Color(0xFF34C759)
private val SwitchGreenDark = Color(0xFF30D158)

/**
 * The shared glass "lens" of the switch and the slider: a clear capsule with a soft depth shadow outside,
 * a faint body gradient, a top specular streak, a two-tone rim and a thin warm / cool colour fringe on the
 * edges (the cheap stand-in for real refraction). [amount] 0..1 fades and strengthens it.
 */
private fun DrawScope.drawGlassLens(cx: Float, cy: Float, w: Float, h: Float, amount: Float, dark: Boolean, low: Boolean, lensPath: Path = Path()) {
    val a = amount.coerceIn(0f, 1f)
    if (a < 0.01f) return
    val l = cx - w / 2f
    val t = cy - h / 2f
    val cr = CornerRadius(h / 2f)
    val lens = lensPath.apply { reset(); addRoundRect(RoundRect(l, t, l + w, t + h, cr)) }
    // depth shadow, only outside the lens so the glass stays clear
    if (!low) clipPath(lens, ClipOp.Difference) {
        val base = if (dark) 0.20f else 0.085f
        for (i in 1..3) {
            val g = i * 1.6.dp.toPx()
            drawRoundRect(
                Color.Black.copy(alpha = base / i * a),
                Offset(l - g, t - g + 2.2.dp.toPx()), Size(w + g * 2f, h + g * 2f), CornerRadius(h / 2f + g)
            )
        }
    }
    // body: clear glass, a little frosted at the top and bottom
    drawRoundRect(
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = (if (dark) 0.20f else 0.55f) * a),
            0.45f to Color(0xFF8E8E93).copy(alpha = (if (dark) 0.02f else 0.05f) * a),
            1f to Color.White.copy(alpha = (if (dark) 0.14f else 0.32f) * a)
        ),
        Offset(l, t), Size(w, h), cr
    )
    // top specular streak
    drawRoundRect(
        Color.White.copy(alpha = (if (dark) 0.42f else 0.85f) * a),
        Offset(l + h * 0.46f, t + 1.6.dp.toPx()), Size((w - h * 0.92f).coerceAtLeast(1f), 1.4.dp.toPx()),
        CornerRadius(1.dp.toPx())
    )
    // colour fringe: warm on the right edge, cool on the left (low-end phones skip it)
    if (!low) {
        val f = 1.1.dp.toPx()
        drawRoundRect(
            Brush.horizontalGradient(listOf(Color.Transparent, Color(0xFFFFB02E).copy(alpha = 0.55f * a), Color(0xFFFF4D7D).copy(alpha = 0.45f * a)), startX = l, endX = l + w),
            Offset(l + f * 0.7f, t - f * 0.4f), Size(w, h), cr, style = Stroke(1.2.dp.toPx())
        )
        drawRoundRect(
            Brush.horizontalGradient(listOf(Color(0xFF2EC8FF).copy(alpha = 0.50f * a), Color(0xFF7A6CFF).copy(alpha = 0.30f * a), Color.Transparent), startX = l, endX = l + w),
            Offset(l - f * 0.7f, t + f * 0.4f), Size(w, h), cr, style = Stroke(1.2.dp.toPx())
        )
    }
    // rim
    drawRoundRect(
        Brush.verticalGradient(
            0f to (if (dark) Color.White.copy(alpha = 0.60f * a) else Color.White.copy(alpha = 0.98f * a)),
            1f to (if (dark) Color.White.copy(alpha = 0.14f * a) else Color(0xFF8E8E93).copy(alpha = 0.42f * a))
        ),
        Offset(l, t), Size(w, h), cr, style = Stroke(0.9.dp.toPx())
    )
}

/** Visual only - the parent (GlassSwitchRow / a menu row) handles the tap. */
@Composable
fun GlassToggle(checked: Boolean) {
    val dark = LocalPalette.current.dark
    val low = PerfTier.low
    // Watches the finger without consuming it, so the parent's tap handling is untouched.
    var pressed by remember { mutableStateOf(false) }
    val pState = animateFloatAsState(
        if (checked) 1f else 0f,
        spring(dampingRatio = 0.8f, stiffness = 700f),
        label = "switchP"
    )
    val pressState = animateFloatAsState(
        if (pressed) 1f else 0f,
        spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "switchPress"
    )
    val lensPath = remember { Path() }
    val onColor = if (dark) SwitchGreenDark else SwitchGreen
    val offTrack = Color(0xFF787880).copy(alpha = if (dark) 0.36f else 0.24f)
    Box(
        Modifier
            .size(width = 51.dp, height = 31.dp)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        pressed = e.changes.any { it.pressed }
                    }
                }
            }
    ) {
        Canvas(Modifier.matchParentSize()) {
            val p = pState.value
            val pc = p.coerceIn(0f, 1f)
            val lensAmt = max(pressState.value.coerceIn(0f, 1f), sin(Math.PI * pc).toFloat().coerceIn(0f, 1f) * 0.9f)
            val track = androidx.compose.ui.graphics.lerp(offTrack, onColor, pc)
            val w = size.width
            val h = size.height
            drawRoundRect(track, Offset.Zero, Size(w, h), CornerRadius(h / 2f))
            val pillW = 33.dp.toPx()
            val pillH = 27.dp.toPx()
            val inset = 2.dp.toPx()
            val cx = inset + pillW / 2f + (w - inset * 2f - pillW) * p
            val cy = h / 2f
            val sh = (1f - lensAmt * 0.6f).coerceIn(0f, 1f)
            if (!low) drawRoundRect(
                Color.Black.copy(alpha = 0.13f * sh), Offset(cx - pillW / 2f - 0.5.dp.toPx(), cy - pillH / 2f + 1.4.dp.toPx()),
                Size(pillW + 1.dp.toPx(), pillH + 0.5.dp.toPx()), CornerRadius(pillH / 2f)
            )
            drawRoundRect(Color.Black.copy(alpha = 0.06f * sh), Offset(cx - pillW / 2f - 0.5.dp.toPx(), cy - pillH / 2f - 0.5.dp.toPx()), Size(pillW + 1.dp.toPx(), pillH + 1.dp.toPx()), CornerRadius(pillH / 2f))
            drawRoundRect(Color.White, Offset(cx - pillW / 2f, cy - pillH / 2f), Size(pillW, pillH), CornerRadius(pillH / 2f))
            val lw = pillW + 11.dp.toPx() * lensAmt
            val lh = pillH + 7.dp.toPx() * lensAmt
            val loX = lw / 2f - 2.dp.toPx(); val hiX = (w - lw / 2f + 2.dp.toPx()).coerceAtLeast(loX); val lcx = cx.coerceIn(loX, hiX)
            drawGlassLens(lcx, cy, lw, lh, lensAmt, dark, low, lensPath)
        }
    }
}

// ── Slider ── Liquid-glass slider: blue fill, grey rest, clear glass lens thumb ──────────────


/** Horizontal room kept free at both ends so the grown lens never leaves the slider's bounds. */
private val LensPad = 21.dp

/**
 * Liquid-glass slider (iOS 26 style): a thick bar with a blue fill, a white pill thumb with a small blue
 * dot at rest, and - while held - a clear glass lens that grows out of the pill, magnifies the bar inside
 * it, has a coloured edge fringe, and pulls the blue fill into a small liquid bulge at its edge.
 *
 * @param bufferedFraction  Optional 0..1 secondary fill drawn behind the main fill - used in the
 *                          video player to show how much of the stream is buffered. Pass 0 (the
 *                          default) for a plain slider without a buffer bar.
 */
@Composable
fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    bufferedFraction: Float = 0f,
    segments: List<Triple<Float, Float, Color>> = emptyList(),
    touchHeight: Dp = 44.dp,
    onValueChangeFinished: (() -> Unit)? = null,
    onValueChangeCancelled: (() -> Unit)? = null
) {
    val view = LocalView.current
    val dark = LocalPalette.current.dark
    val SliderBlue = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val low = PerfTier.low
    val span = remember(valueRange) {
        (valueRange.endInclusive - valueRange.start).takeIf { it != 0f } ?: 1f
    }
    val fraction by remember(value, valueRange, span) {
        derivedStateOf { ((value - valueRange.start) / span).coerceIn(0f, 1f) }
    }
    val bufFrac = bufferedFraction.coerceIn(0f, 1f)
    val onChangeNow by rememberUpdatedState(onValueChange)
    val onFinishedNow by rememberUpdatedState(onValueChangeFinished)
    val onCancelledNow by rememberUpdatedState(onValueChangeCancelled)

    // While dragging the lens is glued to the finger; after release a spring catches up.
    var dragging by remember { mutableStateOf(false) }
    val thumbFractionState = animateFloatAsState(
        targetValue = fraction,
        animationSpec = if (dragging)
            spring(dampingRatio = 1f, stiffness = 6000f)
        else
            spring(dampingRatio = 0.75f, stiffness = 600f),
        label = "sliderThumb"
    )
    val growState = animateFloatAsState(
        if (dragging) 1f else 0f,
        spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "sliderGrow"
    )
    val bulgePath = remember { Path() }
    val clipLensPath = remember { Path() }
    val drawLensPath = remember { Path() }

    val trackGrey = if (dark) Color.White.copy(alpha = 0.24f) else Color(0xFF0F172A).copy(alpha = 0.14f)
    val bufferGrey = if (dark) Color.White.copy(alpha = 0.36f) else Color(0xFFB4B9C0)

    // Map a touch x to a value. The lens centre travels between [pad, width - pad].
    var lastBucket by remember { mutableStateOf(Int.MIN_VALUE) }
    var atEnd by remember { mutableStateOf(false) }
    fun padFor(widthPx: Float, fullPadPx: Float, minPadPx: Float): Float =
        minOf(fullPadPx, widthPx * 0.16f).coerceAtLeast(minPadPx)

    fun update(x: Float, width: Float, pad: Float, emitStepHaptics: Boolean) {
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        val f = ((x - pad) / usable).coerceIn(0f, 1f)
        val snapped = if (steps > 0) (f * (steps + 1)).roundToInt().toFloat() / (steps + 1) else f
        // Mechanical iOS 27 haptics: crisp LRA tick per step (or 5% scrub), firmer threshold at 0% / 100%
        val bucket = if (steps > 0) (f * (steps + 1)).roundToInt() else (f * 20f).roundToInt()
        val end = f <= 0f || f >= 1f
        if (emitStepHaptics) {
            if (end && !atEnd) Haptics.fire(view, Hx.THRESHOLD)
            else if (bucket != lastBucket && lastBucket != Int.MIN_VALUE && !end) Haptics.fire(view, Hx.TICK)
        }
        lastBucket = bucket
        atEnd = end
        onChangeNow(valueRange.start + snapped * span)
    }

    // Touch target matches button height (default 44 dp) around the iOS 27 Liquid Glass bar & lens
    Box(
        modifier
            .height(touchHeight)
            .pointerInput(valueRange, steps) {
                val fullPad = LensPad.toPx()
                val minPad = 10.dp.toPx()
                detectTapGestures { off ->
                    val w = size.width.toFloat()
                    val pad = padFor(w, fullPad, minPad)
                    update(off.x, w, pad, emitStepHaptics = false)
                    Haptics.fire(view, if (atEnd) Hx.THRESHOLD else Hx.TAP)
                    onFinishedNow?.invoke()
                }
            }
            .pointerInput(valueRange, steps) {
                val fullPad = LensPad.toPx()
                val minPad = 10.dp.toPx()
                detectHorizontalDragGestures(
                    onDragStart = { off ->
                        dragging = true
                        lastBucket = Int.MIN_VALUE
                        atEnd = false
                        val w = size.width.toFloat()
                        val pad = padFor(w, fullPad, minPad)
                        update(off.x, w, pad, emitStepHaptics = false)
                        Haptics.fire(view, Hx.DRAG_START)
                    },
                    onDragEnd = {
                        dragging = false
                        lastBucket = Int.MIN_VALUE
                        Haptics.fire(view, Hx.DRAG_END)
                        onFinishedNow?.invoke()
                    },
                    onDragCancel = {
                        dragging = false
                        lastBucket = Int.MIN_VALUE
                        if (onCancelledNow != null) onCancelledNow?.invoke()
                        else onFinishedNow?.invoke()
                    }
                ) { change: PointerInputChange, _ ->
                    val w = size.width.toFloat()
                    val pad = padFor(w, fullPad, minPad)
                    update(change.position.x, w, pad, emitStepHaptics = true)
                    change.consume()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxWidth().height(touchHeight)) {
            // Liquid-glass slider: thick bar, white pill thumb at rest that grows into a clear glass lens
            // while held (the bar is magnified inside it) and the blue fill bulges into the lens edge.
            val grow = growState.value
            val g = grow.coerceIn(0f, 1.12f)
            val ga = grow.coerceIn(0f, 1f)
            val pad = padFor(size.width, LensPad.toPx(), 10.dp.toPx())
            val usable = (size.width - pad * 2f).coerceAtLeast(1f)
            val cy = size.height / 2f
            val thumbX = pad + usable * thumbFractionState.value
            val barH = 6.dp.toPx()
            val trackL = pad
            val trackR = (size.width - pad).coerceAtLeast(trackL + 1f)
            val barR = CornerRadius(barH / 2f)
            drawRoundRect(trackGrey, Offset(trackL, cy - barH / 2f), Size(trackR - trackL, barH), barR)
            if (bufFrac > 0.002f) {
                val bx = trackL + (trackR - trackL) * bufFrac
                drawRoundRect(bufferGrey, Offset(trackL, cy - barH / 2f), Size(bx - trackL, barH), barR)
            }
            drawRoundRect(
                SliderBlue,
                Offset(trackL, cy - barH / 2f),
                Size((thumbX - trackL).coerceAtLeast(0f), barH),
                barR
            )
            if (segments.isNotEmpty()) {
                val trackW = trackR - trackL
                val minSegW = 4.dp.toPx()
                for ((sFrac, eFrac, segColor) in segments) {
                    val sx = trackL + trackW * sFrac.coerceIn(0f, 1f)
                    val ex = trackL + trackW * eFrac.coerceIn(0f, 1f)
                    val sw = (ex - sx).coerceAtLeast(minSegW).coerceAtMost(trackR - sx)
                    if (sw > 0f) {
                        drawRoundRect(segColor.copy(alpha = 0.98f), Offset(sx, cy - barH / 2f), Size(sw, barH), barR)
                    }
                }
            }

            val restW = 30.dp.toPx(); val restH = 20.dp.toPx()
            val lensW = 42.dp.toPx(); val lensH = 32.dp.toPx()
            val w = restW + (lensW - restW) * g
            val h = restH + (lensH - restH) * g
            val left = thumbX - w / 2f

            // liquid bulge where the blue fill runs into the lens
            val flareLen = 10.dp.toPx() * ga
            if (ga > 0.02f && left - trackL > flareLen) {
                val fh = barH * (1f + 0.95f * ga)
                val x0 = left - flareLen
                val bulge = bulgePath.apply {
                    reset()
                    moveTo(x0, cy - barH / 2f)
                    cubicTo(x0 + flareLen * 0.55f, cy - barH / 2f, left - flareLen * 0.30f, cy - fh / 2f, left + 2.dp.toPx(), cy - fh / 2f)
                    lineTo(left + 2.dp.toPx(), cy + fh / 2f)
                    cubicTo(left - flareLen * 0.30f, cy + fh / 2f, x0 + flareLen * 0.55f, cy + barH / 2f, x0, cy + barH / 2f)
                    close()
                }
                drawPath(bulge, SliderBlue)
            }

            // resting thumb: white pill with a small blue dot
            val restA = (1f - ga).coerceIn(0f, 1f)
            if (restA > 0.01f) {
                val rl = thumbX - w / 2f; val rt = cy - h / 2f
                if (!low) drawRoundRect(Color.Black.copy(alpha = 0.14f * restA), Offset(rl - 0.5.dp.toPx(), rt + 1.5.dp.toPx()), Size(w + 1.dp.toPx(), h + 0.5.dp.toPx()), CornerRadius(h / 2f))
                drawRoundRect(Color.Black.copy(alpha = (if (dark) 0.08f else 0.15f) * restA), Offset(rl - 0.6.dp.toPx(), rt - 0.6.dp.toPx()), Size(w + 1.2.dp.toPx(), h + 1.2.dp.toPx()), CornerRadius(h / 2f))
                drawRoundRect(Color.White.copy(alpha = restA), Offset(rl, rt), Size(w, h), CornerRadius(h / 2f))
                drawCircle(SliderBlue.copy(alpha = restA), 2.2.dp.toPx(), Offset(thumbX, cy))
            }

            // held: the bar is magnified inside the glass lens
            if (ga > 0.02f) {
                val lens = clipLensPath.apply { reset(); addRoundRect(RoundRect(left, cy - h / 2f, left + w, cy + h / 2f, CornerRadius(h / 2f))) }
                clipPath(lens) {
                    val mh = barH * (1f + 0.45f * ga)
                    drawRoundRect(trackGrey.copy(alpha = trackGrey.alpha * ga), Offset(left, cy - mh / 2f), Size(w, mh), CornerRadius(mh / 2f))
                    val fw = (thumbX - left).coerceAtLeast(0f)
                    drawRect(SliderBlue.copy(alpha = ga), Offset(left, cy - mh / 2f), Size(fw, mh))
                    if (segments.isNotEmpty()) {
                        val trackW = trackR - trackL
                        val minSegW = 4.dp.toPx()
                        for ((sFrac, eFrac, segColor) in segments) {
                            val sx = trackL + trackW * sFrac.coerceIn(0f, 1f)
                            val ex = trackL + trackW * eFrac.coerceIn(0f, 1f)
                            val sw = (ex - sx).coerceAtLeast(minSegW).coerceAtMost(trackR - sx)
                            if (sw > 0f && sx + sw > left && sx < left + w) {
                                drawRect(segColor.copy(alpha = ga), Offset(sx, cy - mh / 2f), Size(sw, mh))
                            }
                        }
                    }
                }
            }
            drawGlassLens(thumbX, cy, w, h, ga, dark, low, drawLensPath)
        }
    }
}

// ── Segmented / Chips ────────────────────────────────────────────────────────

/**
 * Adaptive segmented control — labels wrap to their text width so the pill
 * stays compact on short labels (e.g. "Tabs") and expands for longer ones.
 * The selection indicator cross-fades in with an accent bloom instead of an
 * abrupt background swap, matching the liquid glass motion language.
 */
@Composable
fun GlassSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (options.isEmpty()) return
    val style = LocalGlassStyle.current
    val dark = style.dark
    val count = options.size
    val clamped = selected.coerceIn(0, count - 1)
    // Continuous spring-driven droplet pill that stretches subtly mid-flight like iOS 26.
    val animIndexState = animateFloatAsState(
        targetValue = clamped.toFloat(),
        animationSpec = AurexMotion.SpringFluid,
        label = "segSlide"
    )
    val thumbFill = remember(dark, style.accent) {
        if (dark) {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.24f),
                0.5f to Color(0xFF636366).copy(alpha = 0.62f),
                1f to Color(0xFF48484A).copy(alpha = 0.68f)
            )
        } else {
            Brush.verticalGradient(
                0f to Color.White,
                1f to androidx.compose.ui.graphics.lerp(Color.White, style.accent, 0.06f)
            )
        }
    }
    val thumbRim = remember(dark, style.accent) {
        if (dark) {
            Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.42f),
                1f to Color.White.copy(alpha = 0.10f)
            )
        } else {
            Brush.verticalGradient(
                0f to style.accent.copy(alpha = 0.34f),
                1f to style.accent.copy(alpha = 0.22f)
            )
        }
    }
    val containerMod = if (dark) {
        Modifier.liquidGlass(Capsule, 0.90f, 0f, optical = true)
    } else {
        Modifier
            .clip(Capsule)
            .background(Color(0xFF0F172A).copy(alpha = 0.085f), Capsule)
            .border(0.75.dp, Color(0xFF0F172A).copy(alpha = 0.09f), Capsule)
    }
    val segView = LocalView.current
    BoxWithConstraints(
        modifier
            .height(42.dp)
            .animateContentSize(spring(dampingRatio = 0.80f, stiffness = 440f))
            .then(containerMod)
            .padding(3.5.dp)
    ) {
        val segWidth = maxWidth / count
        val segHeight = maxHeight
        Box(
            Modifier
                .width(segWidth)
                .height(segHeight)
                .graphicsLayer {
                    val idx = animIndexState.value
                    val travelFrac = abs(idx - idx.roundToInt()) * 2f
                    val stretch = 1f + sin(travelFrac * Math.PI).toFloat().coerceIn(0f, 1f) * 0.09f
                    translationX = segWidth.toPx() * idx
                    scaleX = stretch
                    scaleY = 1f - (stretch - 1f) * 0.35f
                }
                .shadow(
                    elevation = if (dark) 5.dp else 4.dp,
                    shape = Capsule,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (dark) 0.32f else 0.14f),
                    spotColor = Color.Black.copy(alpha = if (dark) 0.40f else 0.20f)
                )
                .clip(Capsule)
                .background(thumbFill)
                .border(if (dark) 0.75.dp else 1.dp, thumbRim, Capsule)
        )
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            options.forEachIndexed { i, label ->
                val active = clamped == i
                val textColor = when {
                    !dark && active -> style.accent
                    !dark -> TextSecondary
                    active -> TextPrimary
                    else -> TextPrimary.copy(alpha = 0.74f)
                }
                GlowPress(
                    onClick = {
                        if (i != clamped) Haptics.fire(segView, Hx.TICK)
                        onSelect(i)
                    },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    shape = Capsule,
                    haptic = false
                ) {
                    Text(
                        label,
                        color = textColor,
                        fontSize = 13.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

// ── Settings / rows ──────────────────────────────────────────────────────────

// ── Visual bits ──────────────────────────────────────────────────────────────

/** Pure Compose vector Icon (zero Material3 overhead, identical size/tint behavior). */
@Composable
fun Icon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalPalette.current.textPrimary
) {
    val filter = if (tint == Color.Unspecified) null else ColorFilter.tint(tint)
    Image(
        painter = rememberVectorPainter(imageVector),
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = ContentScale.Fit,
        colorFilter = filter
    )
}

/** Lightweight 120 FPS pure-Canvas loading spinner (replaces Material3 CircularProgressIndicator). */
@Composable
fun CircularProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = LocalGlassStyle.current.accent,
    strokeWidth: Dp = 2.5.dp
) {
    val inf = rememberInfiniteTransition(label = "aurexSpin")
    val angle = inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(820, easing = LinearEasing)),
        label = "aurexSpinAngle"
    )
    Box(
        modifier
            .size(28.dp)
            .drawWithCache {
                val sw = strokeWidth.toPx()
                val inset = sw * 0.5f
                val arcSize = Size((size.width - sw).coerceAtLeast(1f), (size.height - sw).coerceAtLeast(1f))
                val tl = Offset(inset, inset)
                val trackCol = color.copy(alpha = 0.18f)
                val st = Stroke(width = sw, cap = StrokeCap.Round)
                onDrawBehind {
                    drawArc(color = trackCol, startAngle = 0f, sweepAngle = 360f, useCenter = false, topLeft = tl, size = arcSize, style = st)
                    drawArc(color = color, startAngle = angle.value, sweepAngle = 250f, useCenter = false, topLeft = tl, size = arcSize, style = st)
                }
            }
    )
}

@Composable
fun GlassProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp
) {
    val style = LocalGlassStyle.current
    // Smooth glide between updates instead of jumping; a 1 % download still shows a round dot.
    val pState = animateFloatAsState(
        progress.coerceIn(0f, 1f), tween(450, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "progress"
    )
    val trackColor = if (LocalPalette.current.dark) Color.White.copy(alpha = 0.10f)
                     else Color(0xFF787880).copy(alpha = 0.22f)
    val fillColors = remember(style.accent) {
        listOf(style.accent.copy(alpha = 0.82f), style.accent, androidx.compose.ui.graphics.lerp(style.accent, Color.White, 0.30f))
    }
    Canvas(modifier.fillMaxWidth().height(height)) {
        val p = pState.value
        val h = size.height
        val cr = CornerRadius(h / 2)
        drawRoundRect(trackColor, cornerRadius = cr)
        if (p > 0.002f) {
            val w = maxOf(h, size.width * p)
            drawRoundRect(
                Brush.horizontalGradient(fillColors, endX = w),
                size = Size(w, h),
                cornerRadius = cr
            )
            // soft glass highlight along the top edge of the fill
            if (h >= 6f) drawRoundRect(
                Color.White.copy(alpha = 0.22f),
                topLeft = androidx.compose.ui.geometry.Offset(h * 0.4f, h * 0.14f),
                size = Size(maxOf(0f, w - h * 0.8f), h * 0.26f),
                cornerRadius = CornerRadius(h * 0.13f)
            )
        }
    }
}

private val DAYBREAK_ICON_FILLS = listOf(
    Brush.verticalGradient(listOf(Color(0xFF4DA3FF), Color(0xFF0A6CFF))),
    Brush.verticalGradient(listOf(Color(0xFFFF6B5E), Color(0xFFF0322A))),
    Brush.verticalGradient(listOf(Color(0xFFFFB340), Color(0xFFFF8A00))),
    Brush.verticalGradient(listOf(Color(0xFF5DDB7E), Color(0xFF22B14C))),
    Brush.verticalGradient(listOf(Color(0xFF5AD2E8), Color(0xFF1E9DB8))),
    Brush.verticalGradient(listOf(Color(0xFF6C6F7A), Color(0xFF3A3C45))),
    Brush.verticalGradient(listOf(Color(0xFF7F7DF0), Color(0xFF4745C9))),
    Brush.verticalGradient(listOf(Color(0xFFC77DF0), Color(0xFF9340C9))),
    Brush.verticalGradient(listOf(Color(0xFFFF7A9C), Color(0xFFF0305F)))
)
private val SITE_BADGE_SHEEN = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.24f),
    0.45f to Color.Transparent,
    1f to Color.Black.copy(alpha = 0.12f)
)

private val DARK_GLASS_ICON_PLATE = Brush.verticalGradient(
    0f to Color(0xFF343D5C).copy(alpha = 0.64f),
    0.5f to Color(0xFF242B43).copy(alpha = 0.72f),
    1f to Color(0xFF181D30).copy(alpha = 0.82f)
)
private val LIGHT_GLASS_ICON_PLATE = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.88f),
    1f to Color(0xFFEEF3FE).copy(alpha = 0.74f)
)
private val GLASS_ICON_TOP_SHEEN = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.16f),
    0.45f to Color.Transparent
)

@Composable
fun SiteBadge(host: String, size: Dp = 38.dp, letter: String? = null, bitmap: Bitmap? = null) {
    val ctx = LocalContext.current
    val dark = LocalPalette.current.dark
    val cleanHost = host.lowercase().removePrefix("www.").trim()
    val colorIdx = remember(cleanHost) {
        var sum = 0
        for (i in cleanHost.indices) sum += cleanHost[i].code
        abs(sum) % DAYBREAK_ICON_FILLS.size
    }
    val fillBrush = DAYBREAK_ICON_FILLS[colorIdx]
    val shape = remember(size) { RoundedCornerShape(size * 0.26f) }
    val innerShape = remember(size) { RoundedCornerShape(size * 0.16f) }
    val favVer = Favicons.version
    var entry by remember(cleanHost, bitmap, favVer) {
        mutableStateOf(
            if (bitmap != null && !bitmap.isRecycled) FaviconEntry(bitmap, bitmap, FaviconKind.ADAPTIVE_GLYPH)
            else Favicons.cachedEntry(cleanHost)
        )
    }
    LaunchedEffect(cleanHost, bitmap, favVer) {
        if (bitmap != null && !bitmap.isRecycled) {
            entry = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                Favicons.classifyExisting(bitmap)
            }
        } else if (entry == null) {
            entry = Favicons.loadEntry(ctx, cleanHost)
        }
    }
    val curEntry = entry
    val rawBmp = curEntry?.bitmapFor(dark)
    val imgBmp = remember(rawBmp) { rawBmp?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val fullBleed = curEntry?.kind == FaviconKind.FULL_BLEED

    val plateBrush: Brush? = when {
        imgBmp == null -> null
        fullBleed -> null
        dark -> DARK_GLASS_ICON_PLATE
        else -> LIGHT_GLASS_ICON_PLATE
    }
    val rimBrush = remember(dark, fullBleed, imgBmp != null) {
        when {
            imgBmp == null -> Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.44f), Color.White.copy(alpha = 0.14f)))
            fullBleed -> Brush.verticalGradient(listOf(Color.White.copy(alpha = if (dark) 0.26f else 0.72f), Color.White.copy(alpha = if (dark) 0.08f else 0.18f)))
            dark -> Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.09f)))
            else -> Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.96f), Color(0xFF28325A).copy(alpha = 0.12f)))
        }
    }
    val elevMod = if (!PerfTier.low) {
        Modifier.shadow(
            elevation = if (dark) 6.dp else 5.dp,
            shape = shape,
            clip = false,
            ambientColor = if (dark) Color.Black.copy(alpha = 0.36f) else Color(0xFF1E2A5E).copy(alpha = 0.12f),
            spotColor = if (dark) Color.Black.copy(alpha = 0.54f) else Color(0xFF1E2A5E).copy(alpha = 0.20f)
        )
    } else Modifier

    Box(
        Modifier
            .size(size)
            .then(elevMod)
            .clip(shape)
            .then(
                when {
                    imgBmp != null && plateBrush != null -> Modifier.background(plateBrush).background(GLASS_ICON_TOP_SHEEN)
                    imgBmp != null -> Modifier
                    else -> Modifier.background(fillBrush).background(SITE_BADGE_SHEEN)
                }
            )
            .border(if (dark) 0.90.dp else 1.0.dp, rimBrush, shape),
        contentAlignment = Alignment.Center
    ) {
        if (imgBmp != null) {
            Image(
                bitmap = imgBmp,
                contentDescription = null,
                modifier = if (fullBleed) Modifier.fillMaxSize().clip(shape)
                           else Modifier.size(size * 0.64f).clip(innerShape),
                contentScale = if (fullBleed) ContentScale.Crop else ContentScale.Fit,
                filterQuality = if (PerfTier.low) androidx.compose.ui.graphics.FilterQuality.Low else androidx.compose.ui.graphics.FilterQuality.High
            )
        } else {
            val ch = letter?.trim()?.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString()
                ?: cleanHost.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString()
                ?: "•"
            Text(
                ch,
                color = Color.White,
                fontSize = (size.value * 0.44f).sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    action: (@Composable () -> Unit)? = null
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 46.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(78.dp)
                .liquidWindowDrag(maxPullDp = 24.dp)
                .liquidGlass(CircleShape, 0.9f, reactive = true),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = TextTertiary, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(5.dp))
        Text(subtitle, color = TextTertiary, fontSize = 12.sp, lineHeight = 17.sp, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(18.dp))
            action()
        }
    }
}

/**
 * Adaptive Liquid Glass NavBar — the same material as the main toolbar pill.
 *
 * The pill:
 *  • Springs into place from above on first compose (no jarring pop-in).
 *  • Uses animateContentSize so it breathes when the subtitle count updates
 *    or trailing controls appear/disappear — exactly like the adaptive toolbar.
 *  • Subtitle fades + expands in; fades + shrinks out without layout jumps.
 *
 * Every panel (Tabs, Bookmarks, History, Downloads, Media, Settings) shares
 * this single composable so they all look and move identically.
 */
@Composable
fun ScreenHeader(
    title: String,
    subtitle: String?,
    onClose: () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    // Universal compact inline header: title sits right next to the `<` back button to maximize content space.
    val enter = remember { Animatable(if (PerfTier.low) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!PerfTier.low) enter.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 460f))
    }
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = enter.value.coerceIn(0f, 1f)
                translationY = -8.dp.toPx() * (1f - enter.value)
            }
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.liquidGlass(CircleShape, 1.02f, 0f, reactive = false)) {
            GlassIconButton(
                AppleIcons.ArrowBack, "Back",
                onClick = onClose, size = 44.dp, iconSize = 20.dp, filled = false
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, color = TextPrimary, fontSize = 24.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            AnimatedVisibility(
                visible = subtitle != null,
                enter = fadeIn(tween(200)) +
                        expandVertically(spring(dampingRatio = 0.80f, stiffness = 500f)),
                exit  = fadeOut(tween(130)) + shrinkVertically(tween(150))
            ) {
                Text(
                    subtitle.orEmpty(), color = TextSecondary, fontSize = 12.5.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Row(
                Modifier
                    .animateContentSize(spring(dampingRatio = 0.80f, stiffness = 440f))
                    .liquidGlass(Capsule, 1.02f, 0f, reactive = false)
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { trailing() }
        }
    }
}

// ── Unified Section Headers & Action Pills (Browser + Aurex Player 1:1) ──────

/**
 * Single unified accent-tinted Liquid Glass action pill ("Show all ›", "Show less", "History ›", "Done")
 * shared across Browser Start Page, Media Dock, Bookmarks Dock, and Aurex Player.
 */
@Composable
fun AurexSectionActionPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showChevron: Boolean = true,
    accentColor: Color = LocalGlassStyle.current.accent
) {
    val dark = LocalPalette.current.dark
    GlowPress(
        onClick = onClick,
        shape = Capsule,
        modifier = modifier
            .clip(Capsule)
            .background(accentColor.copy(alpha = if (dark) 0.16f else 0.11f), Capsule)
            .border(0.75.dp, accentColor.copy(alpha = if (dark) 0.28f else 0.20f), Capsule)
    ) {
        Row(
            Modifier.padding(
                start = 11.dp,
                end = if (showChevron) 7.dp else 11.dp,
                top = 4.5.dp,
                bottom = 4.5.dp
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                color = accentColor,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.1).sp,
                maxLines = 1,
                softWrap = false
            )
            if (showChevron) {
                Spacer(Modifier.width(1.dp))
                Icon(
                    AppleIcons.ChevronRight,
                    null,
                    tint = accentColor,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

/**
 * Single unified section header shared by Start Page (Frequently visited, Recently visited, Bookmarks),
 * Aurex Player (Continue watching), and Media Dock (Downloads, On this page).
 */
@Composable
fun AurexSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    titleColor: Color = TextPrimary,
    compact: Boolean = false,
    actionLabel: String? = null,
    actionChevron: Boolean = true,
    accentColor: Color = LocalGlassStyle.current.accent,
    onAction: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            title,
            color = titleColor,
            fontSize = if (compact) 16.5.sp else 18.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.25).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        when {
            trailing != null -> {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
            actionLabel != null && onAction != null -> {
                Spacer(Modifier.width(8.dp))
                AurexSectionActionPill(
                    label = actionLabel,
                    onClick = onAction,
                    showChevron = actionChevron,
                    accentColor = accentColor
                )
            }
        }
    }
}

// ── Unified Multi-Select Header & Bottom Action Dock (All 8 Lists 1:1) ───────

/**
 * Universal single-row selection header used identically across Downloads, History, Bookmarks,
 * Tabs, Continue Watching, Videos, Audio, and Private Video Vault.
 */
@Composable
fun UnifiedSelectionHeader(
    count: Int,
    total: Int,
    allSelected: Boolean,
    onCancel: () -> Unit,
    onToggleSelectAll: () -> Unit,
    accent: Color = LocalGlassStyle.current.accent
) {
    val dark = LocalPalette.current.dark
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.liquidGlass(CircleShape, 1.02f, 0f, reactive = false)) {
            GlassIconButton(
                AppleIcons.Close, "Cancel selection",
                onClick = onCancel, size = 44.dp, iconSize = 20.dp, filled = false
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "$count selected",
                color = TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (total > 0) {
                Text(
                    "of $total",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        val pillBg = if (allSelected) accent else accent.copy(alpha = if (dark) 0.16f else 0.11f)
        val pillFg = if (allSelected) Color.White else accent
        GlowPress(
            onClick = onToggleSelectAll,
            shape = Capsule,
            modifier = Modifier
                .clip(Capsule)
                .background(pillBg, Capsule)
                .border(0.75.dp, accent.copy(alpha = if (allSelected) 0.45f else 0.26f), Capsule)
        ) {
            Text(
                if (allSelected) "Deselect all" else "Select all",
                color = pillFg,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
            )
        }
    }
}

/**
 * Universal floating Liquid Glass capsule bar for batch actions across Downloads, History,
 * Bookmarks, Tabs, Continue Watching, Videos, Audio, and Private Vault.
 */
@Composable
fun UnifiedSelectionActionBar(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .liquidGlass(Capsule, 1.18f, 0.04f, reactive = false)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
fun RowScope.UnifiedSelectionAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    GlowPress(
        onClick = onClick,
        enabled = enabled,
        shape = Capsule,
        modifier = Modifier.weight(1f)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Icon(icon, label, tint = tint, modifier = Modifier.size(19.dp))
            Text(
                label,
                color = tint,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
fun GlassConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "Confirm",
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val dialogView = LocalView.current
    DisposableEffect(Unit) {
        Haptics.fire(dialogView, Hx.WINDOW_OPEN)
        onDispose { Haptics.fire(dialogView, Hx.WINDOW_CLOSE) }
    }
    BackHandler(enabled = true) { onDismiss() }
    GlassLiveWindowLease(active = true)
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (PerfTier.low) enter.animateTo(1f, tween(120))
        else enter.animateTo(1f, AurexMotion.SpringBloom)
    }
    val scrimColor = scrim(0.50f)
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(scrimColor.copy(alpha = scrimColor.alpha * enter.value.coerceIn(0f, 1f))) }
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(20.dp)
                .widthIn(max = 328.dp)
                .graphicsLayer {
                    val p = enter.value
                    alpha = p.coerceIn(0f, 1f)
                    val sc = 0.90f + 0.10f * p
                    scaleX = sc
                    scaleY = sc
                }
                .liquidWindowDrag(
                    maxPullDp = 52.dp,
                    dismissDir = LiquidDismissDir.DOWN,
                    dismissThresholdDp = 96.dp,
                    onDismiss = onDismiss
                )
                .liquidGlass(FloatingPopoverShape, 1.20f, 0.08f, reactive = false, blurProgress = { 1f })
                .liquidEntranceSheen()
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(18.dp)
        ) {
            val dView = LocalView.current
            Text(title, color = TextPrimary, fontSize = 17.5.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp)
            Spacer(Modifier.height(9.dp))
            Text(message, color = TextSecondary, fontSize = 14.5.sp, lineHeight = 21.sp)
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                GlassPillButton("Cancel", onDismiss)
                GlassPillButton(
                    confirmLabel,
                    onClick = {
                        if (destructive) Haptics.fire(dView, Hx.WARN)
                        onConfirm()
                    },
                    accent = !destructive,
                    accentColor = if (destructive) Bad else null
                )
            }
        }
    }
}

/**
 * Single unified, 100% in-tree Apple iOS 27 Liquid Glass Floating Window used everywhere in Aurex
 * (3-Dot Menu, Download Quality Sheet, Video Player Options):
 *  - Pure Compose in-tree rendering (NO detached OS Dialog -> ZERO touch freeze ever!).
 *  - Real hardware GPU `RenderEffect` creamy blur + 4-tap AGSL Snell refraction + WCAG readability shield.
 *  - Releases all touch interception IMMEDIATELY when `visible == false` (zero dead-touch gap on dismiss).
 *  - Identical size (232dp), shape (26dp), spring bloom, sheen sweep, and rubber-band jelly drag everywhere!
 */
@Composable
fun LiquidFloatingWindow(
    visible: Boolean,
    onDismiss: () -> Unit,
    fromTop: Boolean = false,
    edgeMargin: Dp = FloatingPopoverMargin,
    anchorOffset: Dp = 64.dp,
    sheenKey: Any = Unit,
    immersive: Boolean = false,
    contentModifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    @Suppress("UNUSED_EXPRESSION")
    immersive
    val winView = LocalView.current
    var prevVisible by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible && !prevVisible) {
            Haptics.fire(winView, Hx.WINDOW_OPEN)
        } else if (!visible && prevVisible) {
            Haptics.fire(winView, Hx.WINDOW_CLOSE)
        }
        prevVisible = visible
    }
    val lowTier = PerfTier.low
    val currentDismiss by rememberUpdatedState(onDismiss)
    val progressState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (lowTier) tween(if (visible) 90 else 65)
                        else if (visible) AurexMotion.SpringBloom
                        else tween(125, easing = AurexMotion.EaseExit),
        label = "floatingWinProgress"
    )
    val animating by remember { derivedStateOf { progressState.value > 0.01f } }
    val shouldRender = visible || animating
    GlassLiveWindowLease(active = visible)
    BackHandler(enabled = visible) { onDismiss() }
    if (!shouldRender) return

    val windowScrim = scrim(0.36f)
    val dragState = rememberGlassWindowDragState()
    val dismissDir = if (fromTop) LiquidDismissDir.UP else LiquidDismissDir.DOWN

    CompositionLocalProvider(LocalWindowInteractive provides visible) {
        Box(Modifier.fillMaxSize()) {
            // Sibling 1 (behind card): Scrim dismisses INSTANTLY on finger DOWN while open,
            // and detaches pointerInput immediately on Frame 0 of collapse so the very next tap passes through!
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val p = progressState.value.coerceIn(0f, 1f)
                        if (p > 0.005f) drawRect(windowScrim.copy(alpha = windowScrim.alpha * p))
                    }
                    .then(
                        if (!visible) Modifier
                        else Modifier.pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                currentDismiss()
                            }
                        }
                    )
            )

            // Sibling 2 (on top of scrim): Floating Card — intercepts touches inside card ONLY while `visible == true`.
            Box(
                Modifier
                    .align(if (fromTop) Alignment.TopEnd else Alignment.BottomEnd)
                    .statusBarsPadding()
                    .comfortableNavBarsPadding()
                    .padding(
                        start = 16.dp,
                        end = edgeMargin,
                        top = if (fromTop) anchorOffset else 10.dp,
                        bottom = if (fromTop) 10.dp else anchorOffset
                    )
            ) {
                Column(
                    Modifier
                        .width(FloatingPopoverWidth)
                        .heightIn(max = FloatingPopoverMaxHeight)
                        .liquidWindowTransform(dragState, maxPullDp = 42.dp)
                        .graphicsLayer {
                            val p = progressState.value
                            val c = p.coerceIn(0f, 1f)
                            alpha = c
                            scaleX = 0.90f + 0.10f * p
                            scaleY = 0.88f + 0.12f * p
                            translationY = (1f - c) * 10.dp.toPx() * (if (fromTop) -1f else 1f)
                            transformOrigin = TransformOrigin(1f, if (fromTop) 0f else 1f)
                        }
                        .then(
                            if (!visible) Modifier
                            else Modifier.liquidOverscrollJelly(
                                dismissDown = !fromTop,
                                dismissUp = fromTop,
                                dismissThresholdDp = 56.dp,
                                onOverscrollDismiss = onDismiss
                            )
                        )
                        .liquidGlass(
                            shape = FloatingPopoverShape,
                            level = 1.20f,
                            extraOpacity = 0.08f,
                            reactive = false,
                            blurProgress = { 1f }
                        )
                        .liquidEntranceSheen(sheenKey)
                        .then(if (visible) contentModifier else Modifier)
                        .then(if (visible) Modifier.clickable(remember { MutableInteractionSource() }, null) {} else Modifier)
                        .padding(start = 9.dp, end = 9.dp, top = 3.dp, bottom = 7.dp)
                ) {
                    if (!fromTop) {
                        GlassGrabber(
                            if (visible) Modifier.liquidWindowHandle(
                                dragState,
                                maxPullDp = 42.dp,
                                dismissDir = dismissDir,
                                dismissThresholdDp = 50.dp,
                                onDismiss = onDismiss
                            ) else Modifier
                        )
                    }
                    content()
                    if (fromTop) {
                        GlassGrabber(
                            if (visible) Modifier.liquidWindowHandle(
                                dragState,
                                maxPullDp = 42.dp,
                                dismissDir = dismissDir,
                                dismissThresholdDp = 50.dp,
                                onDismiss = onDismiss
                            ) else Modifier
                        )
                    }
                }
            }
        }
    }
}

// ── Small utilities ──────────────────────────────────────────────────────────

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "—"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun formatSpeed(bps: Long): String = if (bps <= 0) "" else formatBytes(bps) + "/s"

fun hostOf(url: String): String {
    if (url.isBlank()) return ""
    return runCatching { Uri.parse(url).host ?: url }.getOrDefault(url).removePrefix("www.")
}

fun prettyUrl(url: String): String {
    if (url.isBlank()) return ""
    return url
        .removePrefix("https://")
        .removePrefix("http://")
        .removePrefix("www.")
        .trimEnd('/')
        .ifBlank { hostOf(url) }
}

fun timeAgo(time: Long): String {
    val diff = (System.currentTimeMillis() - time).coerceAtLeast(0)
    val m = TimeUnit.MILLISECONDS.toMinutes(diff)
    return when {
        m < 1 -> "Just now"
        m < 60 -> "${m}m ago"
        m < 1440 -> "${m / 60}h ago"
        m < 10080 -> "${m / 1440}d ago"
        else -> "${m / 10080}w ago"
    }
}

private fun decodedUrl(url: String): String =
    runCatching { java.net.URLDecoder.decode(url, "UTF-8") }.getOrDefault(url).lowercase()

/**
 * Direct media detection. Sites like YouTube serve streams from
 * googlevideo.com/videoplayback with no file extension at all, so checking the
 * path alone missed every one of them.
 */
private val MEDIA_EXT_RE =
    Regex("""\.(m3u8|mpd|mp4|webm|mkv|m4v|mov|mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)""")
private val MEDIA_MIME_RE = Regex("""[?&](mime|type)=(video|audio)/""")
private val MEDIA_FMT_RE = Regex("""[?&](format|type)=(m3u8|mpd|mp4|webm|mpegurl)""")
private val SEG_EXT_RE = Regex("""\.(ts|m4s|cmfv|cmfa)(\?|#|$)""", RegexOption.IGNORE_CASE)
private val SEG_PATH_RE = Regex("""/(seg|segment|chunk|frag|slice)[-_]?\d+""", RegexOption.IGNORE_CASE)

/** True when [url] is an individual HLS/DASH media segment (.ts / .m4s / seg-001) rather than a full video or playlist. */
fun isSegmentUrl(url: String): Boolean {
    if (url.isBlank()) return false
    val lower = url.lowercase()
    val path = lower.substringBefore('#').substringBefore('?')
    if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return false
    if (SEG_EXT_RE.containsMatchIn(lower)) return true
    if (SEG_PATH_RE.containsMatchIn(path) && !lower.contains("m3u8") && !lower.contains("playlist") && !lower.contains("master")) return true
    return false
}

/** True when [url] or [mime] points to an HLS playlist (including CDN paths like /cdn-m3u8 or ?format=m3u8). */
fun isHlsUrl(url: String, mime: String? = null): Boolean {
    if (mime?.contains("mpegurl", true) == true) return true
    if (url.isBlank() || isSegmentUrl(url)) return false
    val lower = url.lowercase()
    val path = lower.substringBefore('#').substringBefore('?')
    if (path.endsWith(".m3u8") || lower.contains(".m3u8?") || lower.contains(".m3u8&") || lower.contains(".m3u8#")) return true
    if (lower.contains("mpegurl") || lower.contains("format=m3u8") || lower.contains("type=m3u8")) return true
    if (path.endsWith("/m3u8") || path.endsWith("-m3u8") || path.endsWith("_m3u8")) return true
    return false
}

private val UNWANTED_MEDIA_HOST_HINTS = arrayOf(
    "tenor.com", "giphy.com", "gfycat.com", "twimg.com/tweet_video",
    "doubleclick.net", "googlesyndication.com", "googleadservices.com", "imasdk.googleapis.com",
    "adnxs.com", "adsrvr.org", "taboola.com", "outbrain.com", "criteo.com", "teads.tv",
    "connatix.com", "primis.tech", "exoclick.com", "trafficjunky.net"
)
private val UNWANTED_MEDIA_PATH_RE = Regex(
    """(?:/|_|-)(?:sfx|sound[-_]?effects?|ui[-_]?sounds?|click[-_]?sounds?|notification[-_]?sound|chime|ding|beep|whoosh|storyboard|sprite|hover[-_]?preview|preroll|pre[-_]?roll|midroll|ad[-_]?video|ad[-_]?break|hero[-_]?bg|bg[-_]?video|background[-_]?video|banner[-_]?vid|lottie|sticker|emoji)(?:/|_|-|\.|\?|$)""",
    RegexOption.IGNORE_CASE
)
private val DRM_AUDIO_HOSTS = arrayOf(
    "spotify.com", "music.apple.com", "music.amazon.", "jiosaavn.com",
    "gaana.com", "wynk.in", "tidal.com", "deezer.com", "pandora.com", "audible."
)
private val PURE_AUDIO_HOSTS = arrayOf(
    "spotify.com", "soundcloud.com", "music.apple.com", "music.amazon.", "jiosaavn.com",
    "gaana.com", "wynk.in", "tidal.com", "deezer.com", "pandora.com", "audible.",
    "bandcamp.com", "mixcloud.com", "pocketcasts.com", "overcast.fm", "podcasts.apple.com"
)

/** True for DRM-locked audio streaming sites where direct file download / external player is not useful. */
fun isDrmAudioHost(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val host = hostOf(url).lowercase()
    if (host.isEmpty()) return false
    return DRM_AUDIO_HOSTS.any { h ->
        if (h.endsWith(".")) host.contains(h) else (host == h || host.endsWith(".$h"))
    }
}

/** True for dedicated audio-only streaming sites (always Audio Pill, NEVER Video PiP). */
fun isPureAudioSite(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val host = hostOf(url).lowercase()
    if (host.isEmpty()) return false
    return PURE_AUDIO_HOSTS.any { h ->
        if (h.endsWith(".")) host.contains(h) else (host == h || host.endsWith(".$h"))
    }
}

private val IPV4_LITERAL_RE = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

/** True for loopback, link-local, or private RFC-1918 LAN hosts (blocks browser-to-LAN SSRF from untrusted streaming pages). */
fun isPrivateOrLocalHost(rawHost: String?): Boolean {
    val h = rawHost.orEmpty().trim().lowercase().removePrefix("[").removeSuffix("]")
    if (h.isEmpty()) return true
    if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal") ||
        h == "::1" || h == "0:0:0:0:0:0:0:1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")
    ) return true
    val m = IPV4_LITERAL_RE.matchEntire(h)
    if (m != null) {
        val a = m.groupValues[1].toIntOrNull() ?: return true
        val b = m.groupValues[2].toIntOrNull() ?: return true
        if (a == 0 || a == 10 || a == 127) return true
        if (a == 169 && b == 254) return true
        if (a == 192 && b == 168) return true
        if (a == 172 && b in 16..31) return true
        if (a == 100 && b in 64..127) return true
    }
    return false
}

/** True only for valid public `http://` or `https://` URLs (rejects `file://`, `content://`, `javascript:`, and LAN/loopback SSRF). */
fun isSafePublicHttpUrl(url: String?): Boolean {
    if (url.isNullOrBlank() || url.length > 4096) return false
    if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return false
    val h = hostOf(url)
    return h.isNotEmpty() && !isPrivateOrLocalHost(h)
}

/** True for YouTube Music (`music.youtube.com`), where songs play inside a `<video>` element in Audio mode. */
fun isYoutubeMusicUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val host = hostOf(url).lowercase()
    return host == "music.youtube.com"
}

/** True for decorative animations, GIF loops, UI sound effects, ads, thumbnails & short previews. */
fun isUnwantedMediaUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return true
    val lower = url.lowercase()
    if (lower.startsWith("blob:") || lower.startsWith("data:")) return false
    for (h in UNWANTED_MEDIA_HOST_HINTS) {
        if (lower.contains(h)) return true
    }
    val path = lower.substringBefore('#').substringBefore('?')
    if (path.endsWith(".gif") || path.endsWith(".gifv") || path.endsWith(".webp") || path.endsWith(".lottie")) return true
    if (lower.contains("/ads/") || lower.contains("/adserver") || lower.contains("/vast/")) return true
    if (UNWANTED_MEDIA_PATH_RE.containsMatchIn(lower)) return true
    return false
}

/** True only for real, useful downloadable/playable media (never GIFs, UI chimes, ads, or preview loops). */
fun isUsefulMediaUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    if (url.startsWith("blob:", true) || url.startsWith("data:", true)) return false
    if (isSegmentUrl(url) || isUnwantedMediaUrl(url)) return false
    return mediaScore(url) > 0
}

fun isMediaUrl(url: String): Boolean {
    if (url.isBlank()) return false
    val lower = url.lowercase()
    if (lower.startsWith("blob:") || lower.startsWith("data:")) return false
    if (isSegmentUrl(lower) || isUnwantedMediaUrl(lower)) return false
    if (MEDIA_EXT_RE.containsMatchIn(lower)) return true
    if (isHlsUrl(lower)) return true
    if (lower.contains("googlevideo.com/videoplayback") ||
        lower.contains("manifest.googlevideo.com") ||
        lower.contains("googlevideo.com/api/manifest")) return true
    if (lower.contains("format=mpd")) return true
    // Instagram / Facebook CDN — fbcdn.net and cdninstagram.com deliver .mp4 files
    // with long signed-URL paths that contain no extension hint in the last path segment.
    if ((lower.contains(".fbcdn.net") || lower.contains("cdninstagram.com")) &&
        (lower.contains(".mp4") || lower.contains(".m4v") || lower.contains("video"))) return true
    // Only URLs that actually carry a mime/format hint pay for decoding.
    if (!lower.contains("mime") && !lower.contains("type=") && !lower.contains("format=")) return false
    val decoded = if (lower.contains('%')) decodedUrl(url) else lower
    return MEDIA_MIME_RE.containsMatchIn(decoded) || MEDIA_FMT_RE.containsMatchIn(decoded)
}

private val AUDIO_EXT_RE = Regex("""\.(mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)""")
private val AUDIO_MIME_RE = Regex("""[?&]mime=audio/""")
private val ITAG_RE = Regex("""[?&]itag=\d+""")

fun mediaKind(url: String): String {
    val lower = decodedUrl(url)
    val path = url.lowercase()
    return when {
        isHlsUrl(lower) -> "HLS"
        lower.contains(".mpd") || lower.contains("dash+xml") -> "DASH"
        AUDIO_EXT_RE.containsMatchIn(path) -> "AUDIO"
        AUDIO_MIME_RE.containsMatchIn(lower) -> "AUDIO"
        else -> "VIDEO"
    }
}

/** Larger score = better candidate for the built-in player & downloader. */
fun mediaScore(url: String): Int {
    val lower = url.lowercase()
    if (lower.startsWith("blob:") || lower.startsWith("data:")) return -1000
    if (isSegmentUrl(lower)) return -500
    if (lower.contains("preroll") || lower.contains("pre-roll") || lower.contains("sprite") || lower.contains("storyboard")) return -300
    val decoded = decodedUrl(url)
    var score = when {
        isHlsUrl(lower) -> 135
        lower.contains(".mpd") -> 125
        lower.contains(".mp4") || lower.contains(".m4v") || lower.contains(".mov") -> 115
        lower.contains(".webm") -> 110
        lower.contains(".mkv") -> 105
        lower.contains("videoplayback") -> 100
        else -> 70
    }
    if (lower.contains("master") || lower.contains("playlist") || lower.contains("index.m3u8")) score += 10
    if (decoded.contains("mime=video/")) score += 14
    if (decoded.contains("mime=audio/")) score -= 26
    if (ITAG_RE.containsMatchIn(decoded)) score += 6
    if (lower.contains("&range=") || lower.contains("?range=")) score -= 20
    if (mediaKind(url) == "AUDIO") score -= 18
    if (lower.contains("thumb") || lower.contains("poster") || lower.contains("preview")) score -= 35
    if (lower.contains("trailer") || lower.contains("teaser")) score -= 12
    return score
}
