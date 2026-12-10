package com.aurex.browser

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import kotlin.math.hypot

/**
 * Unified state for "hold, then drag to select a range" across every vertical card list
 * (Bookmarks, History, Downloads, Tabs List, Quick Tab Tray, Continue Watching, Videos, Audio, Vault),
 * Horizontal Quick Tab Row, and 2D Tabs Grid.
 *
 *  - Hold any card (~360ms): immediately selects (or un-selects) it with `Hx.HOLD` feedback and arms range drag.
 *  - Keep finger down and drag up/down (or left/right): smoothly selects/unselects every card swept,
 *    never stolen by `LazyColumn` scroll, `SwipeActionRow`, or `tapOrHold`.
 *  - Drag near top header or bottom dock: smoothly auto-scrolls in either direction while expanding/contracting range.
 */
@Stable
class DragSelect {
    /** Cards on screen: item id -> (left, top, right, bottom) in window coordinates. */
    internal val rows = HashMap<Int, FloatArray>()
    internal var list: LayoutCoordinates? = null

    /** True from the hold trigger until the finger lifts. */
    var active by mutableStateOf(false)
        internal set

    internal var startX = 0f
    internal var startY = 0f
    internal var pointerX = 0f
    internal var pointerY = 0f
    internal var prevPointerX = 0f
    internal var prevPointerY = 0f
    internal var dragDirX = 0f
    internal var dragDirY = 0f
    internal var dragMoved = false
    internal var startedInLeadZone = false
    internal var startedInTrailZone = false
    internal var leftStartLeadZone = false
    internal var leftStartTrailZone = false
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
            val slot = ds.rows[id]
            if (slot != null) {
                slot[0] = r.left; slot[1] = r.top; slot[2] = r.right; slot[3] = r.bottom
            } else {
                ds.rows[id] = floatArrayOf(r.left, r.top, r.right, r.bottom)
            }
        }
    }
}

/**
 * Unified hold + up/down drag range selection for all vertical card `LazyColumn` lists.
 */
fun Modifier.dragSelect(
    ds: DragSelect,
    listState: LazyListState,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit,
    reverseLayout: Boolean = false,
    enabled: Boolean = true
): Modifier = dragSelectCore(
    ds = ds,
    scrollKey = listState,
    axis = DragSelectAxis.VERTICAL,
    reverseLayout = reverseLayout,
    enabled = enabled,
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
 * Hold + left/right drag range selection for a horizontal `LazyRow` (Quick Tab Square Cards).
 */
fun Modifier.dragSelectRow(
    ds: DragSelect,
    listState: LazyListState,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit,
    reverseLayout: Boolean = false,
    enabled: Boolean = true
): Modifier = dragSelectCore(
    ds = ds,
    scrollKey = listState,
    axis = DragSelectAxis.HORIZONTAL,
    reverseLayout = reverseLayout,
    enabled = enabled,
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
 * Hold + drag range selection for a 2D `LazyVerticalGrid` (Tabs Grid), with 2D hit-testing + edge auto-scroll.
 */
fun Modifier.dragSelectGrid(
    ds: DragSelect,
    gridState: LazyGridState,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit,
    reverseLayout: Boolean = false,
    enabled: Boolean = true
): Modifier = dragSelectCore(
    ds = ds,
    scrollKey = gridState,
    axis = DragSelectAxis.GRID_2D,
    reverseLayout = reverseLayout,
    enabled = enabled,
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
    enabled: Boolean,
    canScrollDir: (Int) -> Boolean,
    scrollByPx: suspend (Float) -> Float,
    ids: () -> List<Int>,
    selection: () -> Set<Int>,
    onSelection: (Set<Int>) -> Unit
): Modifier = composed {
    val view = LocalView.current
    val enabledNow by rememberUpdatedState(enabled)
    val idsNow by rememberUpdatedState(ids)
    val selNow by rememberUpdatedState(selection)
    val setNow by rememberUpdatedState(onSelection)
    val scrollNow by rememberUpdatedState(scrollByPx)
    val canScrollNow by rememberUpdatedState(canScrollDir)

    this
        .onGloballyPositioned { ds.list = it }
        .pointerInput(ds, scrollKey, axis, reverseLayout) {
            val moveArmPx = 8.dp.toPx()
            val holdSlopPx = viewConfiguration.touchSlop * 1.15f
            val holdTimeoutMs = viewConfiguration.longPressTimeoutMillis.coerceIn(280L, 400L)
            val initialHitPadPx = 6.dp.toPx()

            /**
             * Hit-tests the card under `(x, y)` in window coordinates.
             *  - `strict = true` (initial hold): requires finger to actually be inside a card (with tiny 6dp forgiveness)
             *    so holding on segmented tabs, section headers, or empty space never hijacks selection.
             *  - `strict = false` (active drag): smoothly clamps to nearest visible card across gaps & edges.
             */
            fun indexAt(order: List<Int>, x: Float, y: Float, strict: Boolean): Int {
                var nearest = -1
                var nearestDist = Float.MAX_VALUE
                for (i in order.indices) {
                    val r = ds.rows[order[i]] ?: continue
                    val left = r[0]; val top = r[1]; val right = r[2]; val bottom = r[3]
                    if (right <= left || bottom <= top) continue
                    when (axis) {
                        DragSelectAxis.GRID_2D -> {
                            if (x >= left && x <= right && y >= top && y <= bottom) return i
                            if (strict) {
                                if (x >= left - initialHitPadPx && x <= right + initialHitPadPx &&
                                    y >= top - initialHitPadPx && y <= bottom + initialHitPadPx
                                ) return i
                                continue
                            }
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
                            if (x >= left && x <= right && (!strict || (y >= top - initialHitPadPx && y <= bottom + initialHitPadPx))) return i
                            if (strict) continue
                            val d = if (x < left) left - x else x - right
                            if (d < nearestDist) { nearestDist = d; nearest = i }
                        }
                        DragSelectAxis.VERTICAL -> {
                            if (y >= top && y <= bottom && (!strict || (x >= left - initialHitPadPx && x <= right + initialHitPadPx))) return i
                            if (strict) {
                                if (y >= top - initialHitPadPx && y <= bottom + initialHitPadPx &&
                                    x >= left - initialHitPadPx && x <= right + initialHitPadPx
                                ) {
                                    val d = if (y < top) top - y else y - bottom
                                    if (d < nearestDist) { nearestDist = d; nearest = i }
                                }
                                continue
                            }
                            val d = if (y < top) top - y else y - bottom
                            if (d < nearestDist) { nearestDist = d; nearest = i }
                        }
                    }
                }
                return nearest
            }

            fun updateRange() {
                val order = idsNow()
                val cur = indexAt(order, ds.pointerX, ds.pointerY, strict = false)
                if (cur < 0 || cur == ds.lastIndex || ds.anchor !in order.indices) return
                ds.lastIndex = cur
                Haptics.fire(view, Hx.TICK)
                val lo = minOf(ds.anchor, cur)
                val hi = maxOf(ds.anchor, cur)
                val out = HashSet<Int>(ds.base.size + (hi - lo + 1))
                out.addAll(ds.base)
                if (ds.adding) {
                    for (i in lo..hi) out.add(order[i])
                } else {
                    for (i in lo..hi) out.remove(order[i])
                }
                setNow(out)
            }

            /** Returns desired VISUAL scroll velocity in px/sec (negative = up/left, positive = down/right). */
            fun visualEdgeSpeed(): Float {
                if (!ds.dragMoved) return 0f
                val c = ds.list ?: return 0f
                if (!c.isAttached) return 0f
                if (axis == DragSelectAxis.HORIZONTAL) {
                    val left = c.localToWindow(Offset.Zero).x
                    val right = c.localToWindow(Offset(c.size.width.toFloat(), 0f)).x
                    val span = (right - left).coerceAtLeast(1f)
                    val zone = minOf(52.dp.toPx(), span * 0.18f)
                    if (zone <= 1f) return 0f
                    val maxSpeed = 480.dp.toPx()
                    val x = ds.pointerX
                    val inLead = x < left + zone
                    val inTrail = x > right - zone
                    if (!inLead && ds.startedInLeadZone) ds.leftStartLeadZone = true
                    if (!inTrail && ds.startedInTrailZone) ds.leftStartTrailZone = true
                    val leadOk = !ds.startedInLeadZone || ds.leftStartLeadZone || (ds.pointerX < ds.startX - moveArmPx)
                    val trailOk = !ds.startedInTrailZone || ds.leftStartTrailZone || (ds.pointerX > ds.startX + moveArmPx)
                    return when {
                        inLead && leadOk && ds.dragDirX <= 0f && canScrollNow(-1) -> {
                            val t = ((left + zone - x) / zone).coerceIn(0f, 1f)
                            -maxSpeed * (0.18f + 0.82f * t * t)
                        }
                        inTrail && trailOk && ds.dragDirX >= 0f && canScrollNow(+1) -> {
                            val t = ((x - (right - zone)) / zone).coerceIn(0f, 1f)
                            maxSpeed * (0.18f + 0.82f * t * t)
                        }
                        else -> 0f
                    }
                }
                val top = c.localToWindow(Offset.Zero).y
                val bottom = c.localToWindow(Offset(0f, c.size.height.toFloat())).y
                val span = (bottom - top).coerceAtLeast(1f)
                // Generous edge zones that clear floating top headers (~64-100dp) and bottom docks (~90-120dp)!
                val topZone = minOf(124.dp.toPx(), span * 0.23f)
                val bottomZone = minOf(132.dp.toPx(), span * 0.24f)
                if (topZone <= 1f || bottomZone <= 1f) return 0f
                val maxSpeed = if (span < 360.dp.toPx()) 380.dp.toPx() else 580.dp.toPx()
                val y = ds.pointerY
                val inTop = y < top + topZone
                val inBottom = y > bottom - bottomZone
                if (!inTop && ds.startedInLeadZone) ds.leftStartLeadZone = true
                if (!inBottom && ds.startedInTrailZone) ds.leftStartTrailZone = true
                val topOk = !ds.startedInLeadZone || ds.leftStartLeadZone || (ds.pointerY < ds.startY - moveArmPx)
                val botOk = !ds.startedInTrailZone || ds.leftStartTrailZone || (ds.pointerY > ds.startY + moveArmPx)
                return when {
                    inTop && topOk && ds.dragDirY <= 0f && canScrollNow(-1) -> {
                        val t = ((top + topZone - y) / topZone).coerceIn(0f, 1f)
                        -maxSpeed * (0.18f + 0.82f * t * t)
                    }
                    inBottom && botOk && ds.dragDirY >= 0f && canScrollNow(+1) -> {
                        val t = ((y - (bottom - bottomZone)) / bottomZone).coerceIn(0f, 1f)
                        maxSpeed * (0.18f + 0.82f * t * t)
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
                    // Observe raw down on Initial pass (never breaks when child tapOrHold consumes down in Main!)
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!enabledNow) return@awaitEachGesture
                    val c0 = ds.list
                    if (c0 == null || !c0.isAttached) return@awaitEachGesture
                    val initialOrder = idsNow()
                    if (initialOrder.isEmpty()) return@awaitEachGesture
                    val downWin = c0.localToWindow(down.position)
                    if (indexAt(initialOrder, downWin.x, downWin.y, strict = true) < 0) return@awaitEachGesture

                    // Wait for hold timeout while watching Initial pass; abort immediately on lift, multi-touch, or scroll/swipe slop.
                    val startMs = down.uptimeMillis
                    var lastLocalPos = down.position
                    var holdFired = false
                    while (true) {
                        val elapsed = android.os.SystemClock.uptimeMillis() - startMs
                        val rem = (holdTimeoutMs - elapsed).coerceAtLeast(1L)
                        val ev = withTimeoutOrNull(rem) { awaitPointerEvent(PointerEventPass.Initial) }
                        if (ev == null) {
                            holdFired = true
                            break
                        }
                        if (ev.changes.count { it.pressed } > 1) return@awaitEachGesture
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        if (!ch.pressed) return@awaitEachGesture
                        lastLocalPos = ch.position
                        val dist = hypot(ch.position.x - down.position.x, ch.position.y - down.position.y)
                        if (dist > holdSlopPx) return@awaitEachGesture
                    }
                    if (!holdFired || !enabledNow) return@awaitEachGesture

                    val c = ds.list
                    if (c == null || !c.isAttached) return@awaitEachGesture
                    val order = idsNow()
                    val winPos = c.localToWindow(lastLocalPos)
                    val first = indexAt(order, winPos.x, winPos.y, strict = true)
                    if (first < 0) return@awaitEachGesture

                    ds.startX = winPos.x
                    ds.startY = winPos.y
                    ds.pointerX = winPos.x
                    ds.pointerY = winPos.y
                    ds.prevPointerX = winPos.x
                    ds.prevPointerY = winPos.y
                    ds.dragDirX = 0f
                    ds.dragDirY = 0f
                    ds.dragMoved = false
                    ds.leftStartLeadZone = false
                    ds.leftStartTrailZone = false
                    if (axis == DragSelectAxis.HORIZONTAL) {
                        val left = c.localToWindow(Offset.Zero).x
                        val right = c.localToWindow(Offset(c.size.width.toFloat(), 0f)).x
                        val zone = minOf(52.dp.toPx(), (right - left).coerceAtLeast(1f) * 0.18f)
                        ds.startedInLeadZone = winPos.x < left + zone
                        ds.startedInTrailZone = winPos.x > right - zone
                    } else {
                        val top = c.localToWindow(Offset.Zero).y
                        val bottom = c.localToWindow(Offset(0f, c.size.height.toFloat())).y
                        val span = (bottom - top).coerceAtLeast(1f)
                        ds.startedInLeadZone = winPos.y < top + minOf(124.dp.toPx(), span * 0.23f)
                        ds.startedInTrailZone = winPos.y > bottom - minOf(132.dp.toPx(), span * 0.24f)
                    }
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
                            // Consume on Initial so LazyColumn scroll, SwipeActionRow, and tapOrHold NEVER steal drag or fire onTap!
                            ch.consume()
                            if (!ch.pressed) break
                            val curCoords = ds.list
                            if (curCoords == null || !curCoords.isAttached) break
                            val p = curCoords.localToWindow(ch.position)
                            val dy = p.y - ds.prevPointerY
                            val dx = p.x - ds.prevPointerX
                            if (abs(dy) >= 1.5f) ds.dragDirY = dy
                            if (abs(dx) >= 1.5f) ds.dragDirX = dx
                            ds.prevPointerX = p.x
                            ds.prevPointerY = p.y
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
                        ds.dragDirX = 0f
                        ds.dragDirY = 0f
                        ds.anchor = -1
                        ds.lastIndex = -1
                    }
                }
            }
        }
}
