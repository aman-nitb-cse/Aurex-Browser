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

/**
 * State for "hold, then drag to select a range" in Downloads and Tabs (both List and Grid).
 *
 *  - Hold a card: it is selected (or, when it was already selected, un-selected) and the drag starts.
 *  - Keep the finger down and move DOWN/UP (or across columns in Grid): every card passed is selected.
 *    Moving back toward the anchor card releases the far ones again.
 *  - Near the top / bottom edge the list or grid auto-scrolls smoothly, faster closer to the edge.
 */
@Stable
class DragSelect {
    /** Cards on screen: item id -> (left, top, right, bottom) in window coordinates. */
    internal val rows = HashMap<Int, FloatArray>()
    internal var list: LayoutCoordinates? = null

    /** True from the hold until the finger lifts. */
    var active by mutableStateOf(false)
        internal set

    internal var pointerX = 0f
    internal var pointerY = 0f
    internal var anchor = -1
    internal var lastIndex = -1
    internal var adding = true
    internal var base: Set<Int> = emptySet()
}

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
 * Hold + drag range selection for a vertical LazyColumn (Downloads & Tabs List).
 */
fun Modifier.dragSelect(
    ds: DragSelect,
    listState: LazyListState,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit
): Modifier = dragSelectCore(
    ds = ds,
    scrollKey = listState,
    use2D = false,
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
    onSelection: (Set<Int>) -> Unit
): Modifier = dragSelectCore(
    ds = ds,
    scrollKey = gridState,
    use2D = true,
    scrollByPx = { delta -> gridState.scrollBy(delta) },
    ids = ids,
    selection = selection,
    onSelection = onSelection
)

private fun Modifier.dragSelectCore(
    ds: DragSelect,
    scrollKey: Any,
    use2D: Boolean,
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

    this
        .onGloballyPositioned { ds.list = it }
        .pointerInput(ds, scrollKey) {
            fun indexAt(order: List<Int>, x: Float, y: Float): Int {
                var nearest = -1
                var nearestDist = Float.MAX_VALUE
                for (i in order.indices) {
                    val r = ds.rows[order[i]] ?: continue
                    val left = r[0]; val top = r[1]; val right = r[2]; val bottom = r[3]
                    if (use2D) {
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
                    } else {
                        if (y >= top && y < bottom) return i
                        val d = if (y < top) top - y else y - bottom
                        if (d < nearestDist) { nearestDist = d; nearest = i }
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

            fun edgeSpeed(): Float {
                val c = ds.list ?: return 0f
                if (!c.isAttached) return 0f
                val top = c.localToWindow(Offset.Zero).y
                val bottom = c.localToWindow(Offset(0f, c.size.height.toFloat())).y
                val zone = minOf(96.dp.toPx(), (bottom - top) / 4f)
                if (zone <= 0f) return 0f
                val max = 1000.dp.toPx()
                val y = ds.pointerY
                return when {
                    y < top + zone -> {
                        val t = ((top + zone - y) / zone).coerceIn(0f, 1f)
                        -max * (0.12f + 0.88f * t)
                    }
                    y > bottom - zone -> {
                        val t = ((y - (bottom - zone)) / zone).coerceIn(0f, 1f)
                        max * (0.12f + 0.88f * t)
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
                            val dt = (now - last) / 1_000_000_000f
                            last = now
                            val v = edgeSpeed()
                            if (v != 0f) {
                                if (!scrolling) {
                                    scrolling = true
                                    Haptics.fire(view, Hx.THRESHOLD)
                                }
                                scrollNow(v * dt)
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
                    ds.pointerX = winPos.x
                    ds.pointerY = winPos.y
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
                            updateRange()
                        }
                        Haptics.fire(view, Hx.DRAG_END)
                    } finally {
                        ds.active = false
                        ds.anchor = -1
                        ds.lastIndex = -1
                    }
                }
            }
        }
}
