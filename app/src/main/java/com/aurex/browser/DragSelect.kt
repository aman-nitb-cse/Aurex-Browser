package com.aurex.browser

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * State for "hold, then drag to select a range" in Downloads, History, and Tabs
 * (Vertical List, Horizontal Card Row, and 2D Grid).
 *
 *  - Hold a card/row: selects (or un-selects) it and starts range selection.
 *  - Keep finger down and drag along the layout axis: every item passed updates cleanly.
 *    Moving back toward the anchor releases the far ones again.
 *  - Edge auto-scroll arms ONLY after the user actually drags toward an edge, respects
 *    `reverseLayout`, and ramps smoothly so compact lists never jump or fast-scroll!
 */
@Stable
class DragSelect {
    /** Cards on screen: item id -> (left, top, right, bottom) in window coordinates. */
    internal val rows = HashMap<Int, FloatArray>()
    internal var list: LayoutCoordinates? = null

    /** True from the hold until the finger lifts. */
    var active by mutableStateOf(false)
        internal set

    internal var startX = 0f
    internal var startY = 0f
    internal var pointerX = 0f
    internal var pointerY = 0f
    internal var dragMoved = false
    internal var anchor = -1
    internal var lastIndex = -1
    internal var adding = true
    internal var base: Set<Int> = emptySet()
}

private enum class DragSelectAxis { VERTICAL, HORIZONTAL, GRID_2D }

/** Reports where this card is on screen, so the drag knows which card is under the finger. */
fun Modifier.trackRow(id: Int, ds: DragSelect): Modifier = composed {
    DisposableEffect(id, ds) { onDispose { ds.rows.remove(id) } }
    onGloballyPositioned { c ->
        if (c.isAttached) {
            val r = c.boundsInWindow()
            ds.rows[id] = floatArrayOf(r.left, r.top, r.right, r.bottom)
        }
    }
}

/**
 * Hold + up/down drag range selection for a vertical LazyColumn (Downloads, History, Tabs List).
 */
fun Modifier.dragSelect(
    ds: DragSelect,
    listState: LazyListState,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit,
    reverseLayout: Boolean = false
): Modifier = dragSelectCore(
    ds = ds,
    scrollKey = listState,
    axis = DragSelectAxis.VERTICAL,
    reverseLayout = reverseLayout,
    canScrollDir = { visualSign ->
        val layoutSign = if (reverseLayout) -visualSign else visualSign
        if (layoutSign < 0) listState.canScrollBackward else listState.canScrollForward
    },
    scrollByPx = { delta -> listState.scrollBy(delta) },
    ids = ids,
    selection = selection,
    onSelection = onSelection
)

/**
 * Hold + left/right drag range selection for a horizontal LazyRow (Quick Tab Square Cards).
 */
fun Modifier.dragSelectRow(
    ds: DragSelect,
    listState: LazyListState,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit,
    reverseLayout: Boolean = false
): Modifier = dragSelectCore(
    ds = ds,
    scrollKey = listState,
    axis = DragSelectAxis.HORIZONTAL,
    reverseLayout = reverseLayout,
    canScrollDir = { visualSign ->
        val layoutSign = if (reverseLayout) -visualSign else visualSign
        if (layoutSign < 0) listState.canScrollBackward else listState.canScrollForward
    },
    scrollByPx = { delta -> listState.scrollBy(delta) },
    ids = ids,
    selection = selection,
    onSelection = onSelection
)

/**
 * Hold + drag range selection for a 2D LazyVerticalGrid (Tabs Grid), with 2D hit-testing + edge auto-scroll.
 */
fun Modifier.dragSelectGrid(
    ds: DragSelect,
    gridState: LazyGridState,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit,
    reverseLayout: Boolean = false
): Modifier = dragSelectCore(
    ds = ds,
    scrollKey = gridState,
    axis = DragSelectAxis.GRID_2D,
    reverseLayout = reverseLayout,
    canScrollDir = { visualSign ->
        val layoutSign = if (reverseLayout) -visualSign else visualSign
        if (layoutSign < 0) gridState.canScrollBackward else gridState.canScrollForward
    },
    scrollByPx = { delta -> gridState.scrollBy(delta) },
    ids = ids,
    selection = selection,
    onSelection = onSelection
)

private fun Modifier.dragSelectCore(
    ds: DragSelect,
    scrollKey: Any,
    axis: DragSelectAxis,
    reverseLayout: Boolean,
    canScrollDir: (Int) -> Boolean,
    scrollByPx: suspend (Float) -> Float,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit
): Modifier = composed {
    val view = LocalView.current
    val idsNow by rememberUpdatedState(ids)
    val selNow by rememberUpdatedState(selection)
    val setNow by rememberUpdatedState(onSelection)
    val scrollNow by rememberUpdatedState(scrollByPx)
    val canScrollNow by rememberUpdatedState(canScrollDir)

    this
        .onGloballyPositioned { ds.list = it }
        .pointerInput(ds, scrollKey, axis, reverseLayout) {
            val moveArmPx = 10.dp.toPx()

            fun indexAt(order: List<Int>, x: Float, y: Float): Int {
                var nearest = -1
                var nearestDist = Float.MAX_VALUE
                for (i in order.indices) {
                    val r = ds.rows[order[i]] ?: continue
                    val left = r[0]; val top = r[1]; val right = r[2]; val bottom = r[3]
                    when (axis) {
                        DragSelectAxis.GRID_2D -> {
                            if (x >= left && x < right && y >= top && y < bottom) return i
                            val dx = when {
                                x < left -> left - x
                                x > right -> x - right
                                else -> 0f
                            }
                            val dy = when {
                                y < top -> top - y
                                y > bottom -> y - bottom
                                else -> 0f
                            }
                            val d2 = dx * dx + dy * dy
                            if (d2 < nearestDist) { nearestDist = d2; nearest = i }
                        }
                        DragSelectAxis.HORIZONTAL -> {
                            if (x >= left && x < right) return i
                            val d = if (x < left) left - x else x - right
                            if (d < nearestDist) { nearestDist = d; nearest = i }
                        }
                        DragSelectAxis.VERTICAL -> {
                            if (y >= top && y < bottom) return i
                            val d = if (y < top) top - y else y - bottom
                            if (d < nearestDist) { nearestDist = d; nearest = i }
                        }
                    }
                }
                return nearest
            }

            fun updateRange() {
                val order = idsNow()
                val cur = indexAt(order, ds.pointerX, ds.pointerY)
                if (cur < 0 || cur == ds.lastIndex || ds.anchor !in order.indices) return
                ds.lastIndex = cur
                Haptics.fire(view, Hx.TICK)
                val range = order.subList(minOf(ds.anchor, cur), maxOf(ds.anchor, cur) + 1).toSet()
                setNow(if (ds.adding) ds.base + range else ds.base - range)
            }

            /** Returns desired VISUAL scroll velocity in px/sec (negative = up/left, positive = down/right). */
            fun visualEdgeSpeed(): Float {
                // Never auto-scroll on initial hold before the user actually drags!
                if (!ds.dragMoved) return 0f
                val c = ds.list ?: return 0f
                if (!c.isAttached) return 0f
                if (axis == DragSelectAxis.HORIZONTAL) {
                    val left = c.localToWindow(Offset.Zero).x
                    val right = c.localToWindow(Offset(c.size.width.toFloat(), 0f)).x
                    val span = (right - left).coerceAtLeast(1f)
                    val zone = minOf(48.dp.toPx(), span * 0.16f)
                    if (zone <= 1f) return 0f
                    val maxSpeed = 480.dp.toPx()
                    val x = ds.pointerX
                    return when {
                        x < left + zone && ds.pointerX < ds.startX && canScrollNow(-1) -> {
                            val t = ((left + zone - x) / zone).coerceIn(0f, 1f)
                            -maxSpeed * (0.15f + 0.85f * t * t)
                        }
                        x > right - zone && ds.pointerX > ds.startX && canScrollNow(+1) -> {
                            val t = ((x - (right - zone)) / zone).coerceIn(0f, 1f)
                            maxSpeed * (0.15f + 0.85f * t * t)
                        }
                        else -> 0f
                    }
                }
                val top = c.localToWindow(Offset.Zero).y
                val bottom = c.localToWindow(Offset(0f, c.size.height.toFloat())).y
                val span = (bottom - top).coerceAtLeast(1f)
                val zone = minOf(44.dp.toPx(), span * 0.16f)
                if (zone <= 1f) return 0f
                val maxSpeed = if (span < 360.dp.toPx()) 340.dp.toPx() else 520.dp.toPx()
                val y = ds.pointerY
                return when {
                    y < top + zone && ds.pointerY < ds.startY && canScrollNow(-1) -> {
                        val t = ((top + zone - y) / zone).coerceIn(0f, 1f)
                        -maxSpeed * (0.15f + 0.85f * t * t)
                    }
                    y > bottom - zone && ds.pointerY > ds.startY && canScrollNow(+1) -> {
                        val t = ((y - (bottom - zone)) / zone).coerceIn(0f, 1f)
                        maxSpeed * (0.15f + 0.85f * t * t)
                    }
                    else -> 0f
                }
            }

            coroutineScope {
                launch {
                    snapshotFlow { ds.active }.collectLatest { on ->
                        if (!on) return@collectLatest
                        var last = withFrameNanos { it }
                        var scrolling = false
                        while (true) {
                            val now = withFrameNanos { it }
                            val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                            last = now
                            val v = visualEdgeSpeed()
                            if (v != 0f) {
                                if (!scrolling) {
                                    scrolling = true
                                    Haptics.fire(view, Hx.THRESHOLD)
                                }
                                // Invert layout delta when reverseLayout = true so scroll ALWAYS follows finger!
                                val layoutDelta = if (reverseLayout) -v * dt else v * dt
                                scrollNow(layoutDelta)
                                updateRange()
                            } else {
                                scrolling = false
                            }
                        }
                    }
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    val c = ds.list
                    if (c == null || !c.isAttached) return@awaitEachGesture
                    val order = idsNow()
                    val winPos = c.localToWindow(held.position)
                    ds.startX = winPos.x
                    ds.startY = winPos.y
                    ds.pointerX = winPos.x
                    ds.pointerY = winPos.y
                    ds.dragMoved = false
                    val first = indexAt(order, ds.pointerX, ds.pointerY)
                    if (first < 0) return@awaitEachGesture

                    ds.anchor = first
                    ds.lastIndex = first
                    ds.base = selNow()
                    ds.adding = order[first] !in ds.base
                    ds.active = true
                    Haptics.fire(view, Hx.HOLD)
                    setNow(if (ds.adding) ds.base + order[first] else ds.base - order[first])

                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            ch.consume()
                            if (!ch.pressed) break
                            val p = c.localToWindow(ch.position)
                            ds.pointerX = p.x
                            ds.pointerY = p.y
                            if (!ds.dragMoved) {
                                val moved = if (axis == DragSelectAxis.HORIZONTAL) {
                                    abs(p.x - ds.startX) > moveArmPx
                                } else {
                                    abs(p.y - ds.startY) > moveArmPx || abs(p.x - ds.startX) > moveArmPx
                                }
                                if (moved) ds.dragMoved = true
                            }
                            updateRange()
                        }
                        Haptics.fire(view, Hx.DRAG_END)
                    } finally {
                        ds.active = false
                        ds.dragMoved = false
                        ds.anchor = -1
                        ds.lastIndex = -1
                    }
                }
            }
        }
}
