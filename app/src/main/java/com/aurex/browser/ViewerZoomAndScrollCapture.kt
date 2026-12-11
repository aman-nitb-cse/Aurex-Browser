package com.aurex.browser

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.CancellationSignal
import android.view.Choreographer
import android.view.ScrollCaptureCallback
import android.view.ScrollCaptureSession
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.function.Consumer
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

// ── 1. Universal Conflict-Free Zoom State & Container ────────────────────────

@Stable
internal class ViewerZoomState(val maxZoom: Float = 5f) {
    var zoom by mutableFloatStateOf(1f)
    var panX by mutableFloatStateOf(0f)
    var panY by mutableFloatStateOf(0f)

    val isZoomed: Boolean get() = zoom > 1.02f

    fun reset() {
        zoom = 1f
        panX = 0f
        panY = 0f
    }

    fun applyTransform(zoomFactor: Float, panDelta: Offset, size: IntSize, onVerticalOverflow: ((Float) -> Unit)? = null) {
        val nextZ = (zoom * zoomFactor).coerceIn(1f, maxZoom)
        zoom = nextZ
        if (nextZ > 1.02f) {
            val limX = size.width * (nextZ - 1f) * 0.55f
            val limY = size.height * (nextZ - 1f) * 0.55f
            val rawX = panX + panDelta.x
            val rawY = panY + panDelta.y
            panX = rawX.coerceIn(-limX, limX)
            val clampedY = rawY.coerceIn(-limY, limY)
            val overflowY = rawY - clampedY
            panY = clampedY
            // When user drags vertically past the zoomed pan boundary, smoothly scroll the underlying list!
            if (onVerticalOverflow != null && abs(overflowY) > 0.5f && zoomFactor == 1f) {
                onVerticalOverflow(overflowY / nextZ)
            }
        } else {
            panX = 0f
            panY = 0f
        }
    }

    fun toggleDoubleTap(tapPos: Offset, size: IntSize, targetZoom: Float = 2.25f) {
        if (zoom > 1.12f) {
            reset()
        } else {
            val nextZ = targetZoom.coerceIn(1.5f, maxZoom)
            zoom = nextZ
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val limX = size.width * (nextZ - 1f) * 0.55f
            val limY = size.height * (nextZ - 1f) * 0.55f
            panX = ((cx - tapPos.x) * (nextZ - 1f)).coerceIn(-limX, limX)
            panY = ((cy - tapPos.y) * (nextZ - 1f)).coerceIn(-limY, limY)
        }
    }
}

@Composable
internal fun rememberViewerZoomState(key: Any = Unit, maxZoom: Float = 5f): ViewerZoomState =
    remember(key, maxZoom) { ViewerZoomState(maxZoom) }

/**
 * Conflict-free pinch-to-zoom + double-tap zoom + pan container for EVERY file viewer:
 *  - At `zoom == 1f` with 1 finger: NEVER consumes touch events -> native `LazyColumn`,
 *    `HorizontalPager`, `horizontalScroll`, `SelectionContainer`, AND Android / HyperOS
 *    system scrolling screenshots work at 100% native smoothness with ZERO interference!
 *  - With 2+ fingers at any time: instant smooth pinch-to-zoom & pan (up to [maxZoom]x).
 *  - When zoomed in (`zoom > 1.02f`): 1-finger pans smoothly AND seamlessly forwards vertical
 *    edge drag into the underlying `LazyColumn` / `ScrollState` so you can scroll documents
 *    without zooming out!
 */
@Composable
internal fun ViewerZoomBox(
    modifier: Modifier = Modifier,
    state: ViewerZoomState = rememberViewerZoomState(),
    enabled: Boolean = true,
    doubleTapZoom: Float = 2.25f,
    showResetPill: Boolean = true,
    pillBottomPadding: Dp = 18.dp,
    extraRotationDeg: Float = 0f,
    onSingleTap: ((Offset, IntSize) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val view = LocalView.current
    val style = LocalGlassStyle.current
    val bridge = LocalViewerScrollBridge.current

    DisposableEffect(bridge, state) {
        bridge?.activeZoomState = state
        onDispose {
            if (bridge?.activeZoomState === state) bridge.activeZoomState = null
        }
    }

    LaunchedEffect(bridge?.capturingScrollShot) {
        if (bridge?.capturingScrollShot == true && state.isZoomed) {
            state.reset()
        }
    }

    Box(modifier.fillMaxSize().clipToBounds()) {
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (enabled) {
                        Modifier.pointerInput(state, doubleTapZoom, onSingleTap, bridge) {
                            var lastTapTime = 0L
                            var lastTapPos = Offset.Zero
                            val doubleTapTimeoutMs = 280L
                            val doubleTapSlopPx = 42.dp.toPx()
                            val tapMoveSlopPx = 14.dp.toPx()

                            awaitEachGesture {
                                val firstDown = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val downTime = System.currentTimeMillis()
                                val downPos = firstDown.position
                                var maxMoved = 0f
                                var multiTouchSeen = false
                                var panningWhenZoomed = false

                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val activePointers = event.changes.filter { it.pressed }
                                    val pressedCount = activePointers.size

                                    if (pressedCount == 0) {
                                        val upChange = event.changes.firstOrNull()
                                        val upPos = upChange?.position ?: downPos
                                        val dur = System.currentTimeMillis() - downTime
                                        if (!multiTouchSeen && !panningWhenZoomed && maxMoved <= tapMoveSlopPx && dur < 260L) {
                                            val now = System.currentTimeMillis()
                                            val distPrev = hypot(upPos.x - lastTapPos.x, upPos.y - lastTapPos.y)
                                            if (now - lastTapTime <= doubleTapTimeoutMs && distPrev <= doubleTapSlopPx) {
                                                lastTapTime = 0L
                                                Haptics.fire(view, Hx.TICK)
                                                state.toggleDoubleTap(upPos, size, doubleTapZoom)
                                            } else {
                                                lastTapTime = now
                                                lastTapPos = upPos
                                                onSingleTap?.invoke(upPos, size)
                                            }
                                        }
                                        break
                                    }

                                    if (pressedCount >= 2) {
                                        multiTouchSeen = true
                                        val zFactor = event.calculateZoom()
                                        val pan = event.calculatePan()
                                        val centroid = event.calculateCentroid(useCurrent = true)
                                        if (zFactor != 1f || pan != Offset.Zero) {
                                            // Keep pinch anchored around fingers' centroid
                                            val cx = size.width * 0.5f
                                            val cy = size.height * 0.5f
                                            val prevZ = state.zoom
                                            val nextZ = (prevZ * zFactor).coerceIn(1f, state.maxZoom)
                                            val ratio = if (prevZ > 0f) nextZ / prevZ else 1f
                                            val centroidShift = if (centroid != Offset.Unspecified && ratio != 1f) {
                                                Offset(
                                                    (cx - centroid.x) * (ratio - 1f),
                                                    (cy - centroid.y) * (ratio - 1f)
                                                )
                                            } else Offset.Zero
                                            state.applyTransform(zFactor, pan + centroidShift, size)
                                            event.changes.forEach { it.consume() }
                                        }
                                    } else {
                                        val ch = activePointers[0]
                                        val delta = ch.position - ch.previousPosition
                                        val totalDist = hypot(ch.position.x - downPos.x, ch.position.y - downPos.y)
                                        if (totalDist > maxMoved) maxMoved = totalDist

                                        if (state.isZoomed && (panningWhenZoomed || totalDist > tapMoveSlopPx * 0.6f)) {
                                            panningWhenZoomed = true
                                            if (delta != Offset.Zero) {
                                                state.applyTransform(1f, delta, size) { overflowY ->
                                                    bridge?.dispatchRawDelta(overflowY)
                                                }
                                                ch.consume()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else Modifier
                )
                .graphicsLayer {
                    scaleX = state.zoom
                    scaleY = state.zoom
                    translationX = state.panX
                    translationY = state.panY
                    if (extraRotationDeg != 0f) rotationZ = extraRotationDeg
                },
            content = content
        )

        val hideForCapture = bridge?.capturingScrollShot == true
        AnimatedVisibility(
            visible = enabled && showResetPill && state.isZoomed && !hideForCapture,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = pillBottomPadding),
            enter = fadeIn(tween(130)) + scaleIn(initialScale = 0.88f),
            exit = fadeOut(tween(100)) + scaleOut(targetScale = 0.90f)
        ) {
            GlowPress(
                onClick = {
                    Haptics.fire(view, Hx.TICK)
                    state.reset()
                },
                shape = Capsule,
                modifier = Modifier
                    .liquidGlass(Capsule, 1.15f, 0.04f, reactive = false)
                    .border(0.75.dp, style.accent.copy(alpha = 0.35f), Capsule)
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(AppleIcons.FitScreen, "Reset zoom", tint = style.accent, modifier = Modifier.size(15.dp))
                    Text(
                        "${(state.zoom * 100f).roundToInt()}%",
                        color = TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Spacer(Modifier.width(1.dp))
                    Text(
                        "Reset",
                        color = style.accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

// ── 2. Universal Multi-OS System Scroll Screenshot Bridge (Android 12–16 + All OEM Skins) ──

internal class ViewerScrollBridge {
    internal class ScrollTarget(
        val lazyList: LazyListState? = null,
        val lazyGrid: LazyGridState? = null,
        val scrollState: ScrollState? = null,
        val webView: WebView? = null,
        val isPdf: Boolean = false
    ) {
        @Volatile var viewportTopPx: Int = 0
        @Volatile var viewportBottomPx: Int = 0
    }

    private val stackLock = Any()
    private val targetStack = ArrayList<ScrollTarget>(6)

    @Volatile var activeZoomState: ViewerZoomState? = null
    @Volatile var topChromePx: Int = 0
    @Volatile var bottomInsetPx: Int = 0
    @Volatile var onTargetChanged: (() -> Unit)? = null

    var capturingScrollShot by mutableStateOf(false)

    private fun activeTarget(): ScrollTarget? = synchronized(stackLock) {
        targetStack.lastOrNull()
    }

    internal fun pushTarget(target: ScrollTarget) {
        synchronized(stackLock) {
            targetStack.remove(target)
            targetStack.add(target)
        }
        notifyChanged()
    }

    internal fun removeTarget(target: ScrollTarget) {
        val removed = synchronized(stackLock) { targetStack.remove(target) }
        if (removed) notifyChanged()
    }

    fun updateActiveViewport(topPx: Int, bottomPx: Int) {
        activeTarget()?.let { t ->
            if (topPx >= 0) t.viewportTopPx = topPx
            if (bottomPx >= 0) t.viewportBottomPx = bottomPx
        }
    }

    fun activeWebView(): WebView? = activeTarget()?.webView

    fun isWebViewActive(): Boolean = activeTarget()?.webView != null

    fun isPdfActive(): Boolean = activeTarget()?.isPdf == true

    fun canScrollVertically(direction: Int): Boolean {
        val t = activeTarget() ?: return false
        t.webView?.let { wv -> return wv.canScrollVertically(direction) }
        t.lazyList?.let { ls -> return if (direction > 0) ls.canScrollForward else ls.canScrollBackward }
        t.lazyGrid?.let { gs -> return if (direction > 0) gs.canScrollForward else gs.canScrollBackward }
        t.scrollState?.let { ss -> return if (direction > 0) ss.value < ss.maxValue else ss.value > 0 }
        return false
    }

    fun canCaptureScroll(): Boolean = canScrollVertically(1) || canScrollVertically(-1)

    /** Real vertical scroll metrics for OEM scroll-screenshot scanners (HyperOS/MIUI, One UI, ColorOS/OxygenOS, FuntouchOS, MagicOS). */
    fun verticalScrollMetrics(hostHeight: Int): Triple<Int, Int, Int> {
        val extent = hostHeight.coerceAtLeast(1)
        val t = activeTarget() ?: return Triple(extent, extent, 0)
        t.webView?.let { wv ->
            val off = wv.scrollY.coerceAtLeast(0)
            val ext = wv.height.coerceAtLeast(extent)
            @Suppress("DEPRECATION")
            val sc = wv.scale.takeIf { it > 0.1f } ?: wv.resources.displayMetrics.density.coerceAtLeast(1f)
            val realH = (wv.contentHeight * sc).roundToInt()
            val canMore = wv.canScrollVertically(1)
            val range = if (canMore) maxOf(realH, off + ext * 2) else maxOf(realH, off + ext)
            return Triple(range, ext, off)
        }
        t.scrollState?.let { ss ->
            val maxV = ss.maxValue.coerceAtLeast(0)
            val off = ss.value.coerceIn(0, maxV)
            return Triple(extent + maxV, extent, off)
        }
        t.lazyList?.let { ls ->
            val info = ls.layoutInfo
            val total = info.totalItemsCount
            val vis = info.visibleItemsInfo
            if (total <= 0 || vis.isEmpty()) return Triple(extent, extent, 0)
            val avgH = (vis.sumOf { it.size } / vis.size).coerceAtLeast(64)
            val estRange = maxOf(
                total * avgH,
                if (ls.canScrollForward || ls.canScrollBackward) extent + avgH * 2 else extent
            )
            val estOff = (ls.firstVisibleItemIndex * avgH + ls.firstVisibleItemScrollOffset)
                .coerceIn(0, (estRange - extent).coerceAtLeast(0))
            return Triple(estRange, extent, estOff)
        }
        t.lazyGrid?.let { gs ->
            val info = gs.layoutInfo
            val total = info.totalItemsCount
            val vis = info.visibleItemsInfo
            if (total <= 0 || vis.isEmpty()) return Triple(extent, extent, 0)
            val avgH = (vis.sumOf { it.size.height } / vis.size).coerceAtLeast(96)
            val estRows = ((total + 1) / 2).coerceAtLeast(1)
            val estRange = maxOf(
                estRows * avgH,
                if (gs.canScrollForward || gs.canScrollBackward) extent + avgH * 2 else extent
            )
            val estOff = ((gs.firstVisibleItemIndex / 2) * avgH + gs.firstVisibleItemScrollOffset)
                .coerceIn(0, (estRange - extent).coerceAtLeast(0))
            return Triple(estRange, extent, estOff)
        }
        return Triple(extent, extent, 0)
    }

    fun dispatchRawDelta(deltaPx: Float): Float {
        val t = activeTarget() ?: return 0f
        t.webView?.let { wv ->
            val before = wv.scrollY
            wv.scrollBy(0, deltaPx.roundToInt())
            return (wv.scrollY - before).toFloat()
        }
        t.lazyList?.let { return it.dispatchRawDelta(deltaPx) }
        t.lazyGrid?.let { return it.dispatchRawDelta(deltaPx) }
        t.scrollState?.let { return it.dispatchRawDelta(deltaPx) }
        return 0f
    }

    suspend fun scrollByPx(deltaPx: Float): Float {
        if (abs(deltaPx) < 0.5f) return 0f
        val t = activeTarget() ?: return 0f
        t.lazyList?.let { ls ->
            var remaining = deltaPx
            var totalMoved = 0f
            var guards = 0
            while (abs(remaining) >= 0.5f && guards++ < 150) {
                val step = remaining.coerceIn(-960f, 960f)
                val moved = ls.scrollBy(step)
                totalMoved += moved
                if (abs(moved) < 0.5f) break
                remaining -= moved
            }
            return totalMoved
        }
        t.lazyGrid?.let { gs ->
            var remaining = deltaPx
            var totalMoved = 0f
            var guards = 0
            while (abs(remaining) >= 0.5f && guards++ < 150) {
                val step = remaining.coerceIn(-960f, 960f)
                val moved = gs.scrollBy(step)
                totalMoved += moved
                if (abs(moved) < 0.5f) break
                remaining -= moved
            }
            return totalMoved
        }
        t.scrollState?.let { ss ->
            var remaining = deltaPx
            var totalMoved = 0f
            var guards = 0
            while (abs(remaining) >= 0.5f && guards++ < 150) {
                val step = remaining.coerceIn(-960f, 960f)
                val moved = ss.scrollBy(step)
                totalMoved += moved
                if (abs(moved) < 0.5f) break
                remaining -= moved
            }
            return totalMoved
        }
        t.webView?.let { wv ->
            val before = wv.scrollY
            wv.scrollBy(0, deltaPx.roundToInt())
            return (wv.scrollY - before).toFloat()
        }
        return 0f
    }

    fun computeScrollBounds(hostW: Int, hostH: Int): Rect {
        val w = hostW.coerceAtLeast(1)
        val h = hostH.coerceAtLeast(1)
        val t = activeTarget()
        val vpTop = t?.viewportTopPx ?: 0
        val vpBot = t?.viewportBottomPx ?: 0
        val top = maxOf(topChromePx, vpTop).coerceIn(0, (h / 2).coerceAtLeast(0))
        val rawBottom = if (vpBot > top + 64) minOf(vpBot, h - bottomInsetPx) else (h - bottomInsetPx)
        val bottom = rawBottom.coerceIn(top + 1, h)
        return Rect(0, top, w, bottom)
    }

    fun notifyChanged() {
        onTargetChanged?.invoke()
    }
}

internal val LocalViewerScrollBridge = compositionLocalOf<ViewerScrollBridge?> { null }

@Composable
internal fun RegisterLazyListForScrollCapture(state: LazyListState, isPdf: Boolean = false, enabled: Boolean = true) {
    val bridge = LocalViewerScrollBridge.current ?: return
    val target = remember(state, isPdf) { ViewerScrollBridge.ScrollTarget(lazyList = state, isPdf = isPdf) }
    DisposableEffect(bridge, target, enabled) {
        if (enabled) bridge.pushTarget(target)
        onDispose { bridge.removeTarget(target) }
    }
}

@Composable
internal fun RegisterLazyGridForScrollCapture(state: LazyGridState, enabled: Boolean = true) {
    val bridge = LocalViewerScrollBridge.current ?: return
    val target = remember(state) { ViewerScrollBridge.ScrollTarget(lazyGrid = state) }
    DisposableEffect(bridge, target, enabled) {
        if (enabled) bridge.pushTarget(target)
        onDispose { bridge.removeTarget(target) }
    }
}

@Composable
internal fun RegisterScrollStateForScrollCapture(state: ScrollState, enabled: Boolean = true) {
    val bridge = LocalViewerScrollBridge.current ?: return
    val target = remember(state) { ViewerScrollBridge.ScrollTarget(scrollState = state) }
    DisposableEffect(bridge, target, enabled) {
        if (enabled) bridge.pushTarget(target)
        onDispose { bridge.removeTarget(target) }
    }
}

@Composable
internal fun RegisterWebViewForScrollCapture(webView: WebView?, enabled: Boolean = true) {
    val bridge = LocalViewerScrollBridge.current ?: return
    val target = remember(webView) {
        if (webView != null) ViewerScrollBridge.ScrollTarget(webView = webView) else null
    }
    DisposableEffect(bridge, target, enabled) {
        if (enabled && target != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                webView?.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
            }
            bridge.pushTarget(target)
        }
        onDispose {
            if (target != null) bridge.removeTarget(target)
        }
    }
}

/**
 * Universal FrameLayout hosting [ComposeView] across all Aurex Activities:
 *  - Implements `canScrollVertically()`, `computeVerticalScrollRange/Extent/Offset()`, `isScrollContainer`,
 *    and `performAccessibilityAction(ACTION_SCROLL_FORWARD/BACKWARD)` so Xiaomi HyperOS/MIUI, Samsung One UI,
 *    Oppo ColorOS, OnePlus OxygenOS, Vivo FuntouchOS/OriginOS, and Honor MagicOS always detect scrollability.
 *  - On Android 12–16 (API 31+), attaches a native `ScrollCaptureCallback` for Compose screens while setting
 *    `SCROLL_CAPTURE_HINT_EXCLUDE_DESCENDANTS` on `composeView` so Compose 1.7's internal callback cannot
 *    shadow it on `SelectionContainer { LazyColumn }` or grids, and yields cleanly to Chromium's native
 *    `WebView` ScrollCapture whenever a `WebView` is on top.
 *  - Zero API 31+ types in its own method signatures -> 100% verification-safe on API 24+.
 */
internal class ViewerScrollCaptureHost(
    context: Context,
    private val bridge: ViewerScrollBridge,
    val composeView: ComposeView
) : FrameLayout(context) {
    private var api31Controller: Any? = null

    init {
        isScrollContainer = true
        addView(
            composeView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ScrollCaptureApi31.initHost(this, bridge).also { api31Controller = it }
            bridge.onTargetChanged = {
                val sync = Runnable {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        ScrollCaptureApi31.syncAttachment(this, bridge, api31Controller)
                    }
                }
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                    sync.run()
                } else {
                    post(sync)
                }
            }
        }
    }

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val nav = insets.getInsets(android.view.WindowInsets.Type.navigationBars())
            bridge.bottomInsetPx = nav.bottom.coerceAtLeast(0)
        } else {
            @Suppress("DEPRECATION")
            bridge.bottomInsetPx = insets.systemWindowInsetBottom.coerceAtLeast(0)
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun canScrollVertically(direction: Int): Boolean =
        bridge.canScrollVertically(direction) || super.canScrollVertically(direction)

    override fun computeVerticalScrollRange(): Int =
        bridge.verticalScrollMetrics(height).first

    override fun computeVerticalScrollExtent(): Int =
        bridge.verticalScrollMetrics(height).second

    override fun computeVerticalScrollOffset(): Int =
        bridge.verticalScrollMetrics(height).third

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && bridge.canScrollVertically(1)) {
            val step = (height * 0.78f).coerceAtLeast(320f)
            if (abs(bridge.dispatchRawDelta(step)) >= 0.5f) return true
        } else if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && bridge.canScrollVertically(-1)) {
            val step = -(height * 0.78f).coerceAtLeast(320f)
            if (abs(bridge.dispatchRawDelta(step)) >= 0.5f) return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onDetachedFromWindow() {
        bridge.onTargetChanged = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ScrollCaptureApi31.release(this, api31Controller)
        }
        api31Controller = null
        super.onDetachedFromWindow()
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private object ScrollCaptureApi31 {
    private class CallbackImpl(
        private val host: ViewerScrollCaptureHost,
        private val bridge: ViewerScrollBridge
    ) : ScrollCaptureCallback {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var activeJob: Job? = null
        private var scrollBounds = Rect()
        private var virtualScrollY = 0f
        private var lastReturnedTop = Int.MIN_VALUE
        private var lastReturnedBottom = Int.MIN_VALUE

        private suspend fun awaitNextFrame() = suspendCancellableCoroutine<Unit> { cont ->
            val cb = Choreographer.FrameCallback {
                if (cont.isActive) cont.resume(Unit)
            }
            Choreographer.getInstance().postFrameCallback(cb)
            cont.invokeOnCancellation {
                Choreographer.getInstance().removeFrameCallback(cb)
            }
        }

        override fun onScrollCaptureSearch(signal: CancellationSignal, onReady: Consumer<Rect>) {
            if (signal.isCanceled || !bridge.canCaptureScroll() || bridge.isWebViewActive()) {
                onReady.accept(Rect())
                return
            }
            val bounds = bridge.computeScrollBounds(host.width, host.height)
            scrollBounds = bounds
            onReady.accept(Rect(bounds))
        }

        override fun onScrollCaptureStart(
            session: ScrollCaptureSession,
            signal: CancellationSignal,
            onReady: Runnable
        ) {
            scrollBounds = bridge.computeScrollBounds(host.width, host.height)
            virtualScrollY = 0f
            lastReturnedTop = Int.MIN_VALUE
            lastReturnedBottom = Int.MIN_VALUE
            activeJob?.cancel()
            activeJob = scope.launch {
                bridge.activeZoomState?.reset()
                bridge.capturingScrollShot = true
                awaitNextFrame()
                awaitNextFrame()
                if (!signal.isCanceled) onReady.run()
            }
            signal.setOnCancelListener { activeJob?.cancel() }
        }

        override fun onScrollCaptureImageRequest(
            session: ScrollCaptureSession,
            signal: CancellationSignal,
            captureArea: Rect,
            onComplete: Consumer<Rect>
        ) {
            if (signal.isCanceled) {
                onComplete.accept(Rect())
                return
            }
            activeJob?.cancel()
            activeJob = scope.launch {
                try {
                    val bounds = scrollBounds.takeIf { it.width() > 0 && it.height() > 0 }
                        ?: bridge.computeScrollBounds(host.width, host.height).also { scrollBounds = it }
                    val viewportH = bounds.height().coerceAtLeast(1)
                    val wantedDelta = captureArea.top.toFloat() - virtualScrollY
                    val moved = if (abs(wantedDelta) >= 0.5f) bridge.scrollByPx(wantedDelta) else 0f
                    virtualScrollY += moved

                    // Wait for Compose layout + render pass (superfast single-frame commit; brief settle only on PDF/PPTX)
                    awaitNextFrame()
                    if (abs(moved) > 2f) {
                        if (bridge.isPdfActive()) delay(55L)
                        awaitNextFrame()
                    }
                    if (signal.isCanceled) {
                        onComplete.accept(Rect())
                        return@launch
                    }

                    val curTop = virtualScrollY.roundToInt()
                    val curBottom = curTop + viewportH
                    val capTop = maxOf(captureArea.top, curTop)
                    val capBottom = minOf(captureArea.bottom, curBottom)
                    val capLeft = captureArea.left.coerceIn(0, bounds.width())
                    val capRight = captureArea.right.coerceIn(capLeft, bounds.width())

                    if (capBottom <= capTop || capRight <= capLeft) {
                        onComplete.accept(Rect())
                        return@launch
                    }
                    val stuckDown = captureArea.top > curTop && abs(moved) < 0.5f
                    val stuckUp = captureArea.top < curTop && abs(moved) < 0.5f
                    if ((stuckDown || stuckUp) && capTop == lastReturnedTop && capBottom == lastReturnedBottom) {
                        onComplete.accept(Rect())
                        return@launch
                    }

                    val surface = session.surface
                    val canvas = runCatching { surface.lockHardwareCanvas() }
                        .getOrElse { surface.lockCanvas(null) }
                    try {
                        canvas.save()
                        val localY = (capTop - curTop).toFloat()
                        canvas.translate(-capLeft.toFloat(), -bounds.top.toFloat() - localY)
                        host.draw(canvas)
                        canvas.restore()
                    } finally {
                        runCatching { surface.unlockCanvasAndPost(canvas) }
                    }

                    lastReturnedTop = capTop
                    lastReturnedBottom = capBottom
                    onComplete.accept(Rect(capLeft, capTop, capRight, capBottom))
                } catch (_: Throwable) {
                    onComplete.accept(Rect())
                }
            }
            signal.setOnCancelListener { activeJob?.cancel() }
        }

        override fun onScrollCaptureEnd(onReady: Runnable) {
            activeJob?.cancel()
            activeJob = scope.launch {
                try {
                    if (abs(virtualScrollY) >= 1f) {
                        bridge.scrollByPx(-virtualScrollY)
                    }
                } catch (_: Throwable) {
                } finally {
                    virtualScrollY = 0f
                    bridge.capturingScrollShot = false
                    awaitNextFrame()
                    onReady.run()
                }
            }
        }

        fun dispose() {
            activeJob?.cancel()
            scope.cancel()
        }
    }

    fun initHost(host: ViewerScrollCaptureHost, bridge: ViewerScrollBridge): Any {
        host.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        host.composeView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE_DESCENDANTS
        val cb = CallbackImpl(host, bridge)
        host.setScrollCaptureCallback(cb)
        return cb
    }

    fun syncAttachment(host: ViewerScrollCaptureHost, bridge: ViewerScrollBridge, controller: Any?) {
        val cb = controller as? CallbackImpl ?: return
        if (bridge.isWebViewActive()) {
            // Yield cleanly to Chromium's native WebView ScrollCapture for Webpages / Custom Tabs / HTML / MD / EPUB!
            host.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_AUTO
            host.composeView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_AUTO
            bridge.activeWebView()?.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
            host.setScrollCaptureCallback(null)
        } else {
            host.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
            host.composeView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_EXCLUDE_DESCENDANTS
            host.setScrollCaptureCallback(cb)
        }
    }

    fun release(host: ViewerScrollCaptureHost, controller: Any?) {
        host.setScrollCaptureCallback(null)
        (controller as? CallbackImpl)?.dispose()
    }
}
