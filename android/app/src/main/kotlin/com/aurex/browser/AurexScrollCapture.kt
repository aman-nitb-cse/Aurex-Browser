package com.aurex.browser

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.ScrollCaptureCallback
import android.view.ScrollCaptureSession
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.annotation.RequiresApi
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android 12+ (API 31+) System Scroll Screenshot ("Capture more" / "Scroll") bridge.
 *
 * Flutter's `FlutterView` and `PlatformViewWrapper` do not expose a native
 * `ScrollCaptureCallback` to Android's SystemUI `ScrollCaptureSearch`, causing
 * the OS "Capture more" button to stay hidden or fail on webpages.
 *
 * This bridge attaches a native `ScrollCaptureCallback` directly to BOTH:
 *  1. The Activity's root `window.decorView` (with `SCROLL_CAPTURE_HINT_INCLUDE`)
 *  2. Every active `AurexWebView`
 *
 * When the user takes a system screenshot and taps "Capture more", Android
 * discovers the active scrollable `AurexWebView`, requests vertical slices,
 * synchronizes with Chromium's compositor via `postVisualStateCallback`, paints
 * directly to the system `Surface`, and restores the exact original scroll
 * position when finished.
 */
object AurexScrollCapture {
    private const val MAX_SYSTEM_SCROLL_PX = 32_000
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var activeWebViewRef: WeakReference<WebView>? = null

    fun attachToActivity(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val decor = activity.window?.decorView ?: return
        decor.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        decor.setScrollCaptureCallback(AurexSystemScrollCaptureCallback(decor))
    }

    fun registerWebView(webView: WebView) {
        activeWebViewRef = WeakReference(webView)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        webView.scrollCaptureHint = View.SCROLL_CAPTURE_HINT_INCLUDE
        webView.setScrollCaptureCallback(AurexSystemScrollCaptureCallback(webView))
    }

    fun unregisterWebView(webView: WebView) {
        val current = activeWebViewRef?.get()
        if (current === webView) {
            activeWebViewRef = null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { webView.setScrollCaptureCallback(null) }
        }
    }

    internal fun resolveTargetWebView(hostView: View): WebView? {
        if (hostView is WebView && isUsable(hostView)) return hostView
        val active = activeWebViewRef?.get()
        if (active != null && isUsable(active)) return active
        return findVisibleWebView(hostView.rootView)
    }

    private fun isUsable(wv: WebView): Boolean {
        return wv.isAttachedToWindow &&
            wv.visibility == View.VISIBLE &&
            wv.width > 64 &&
            wv.height > 64
    }

    private fun findVisibleWebView(root: View?): WebView? {
        if (root == null || root.visibility != View.VISIBLE) return null
        if (root is WebView && isUsable(root)) return root
        if (root is ViewGroup) {
            for (i in root.childCount - 1 downTo 0) {
                val found = findVisibleWebView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    internal fun estimateScrollableHeightPx(wv: WebView): Int {
        val viewH = wv.height.coerceAtLeast(1)
        @Suppress("DEPRECATION")
        val contentPx = (wv.contentHeight * wv.scale).roundToInt().coerceAtLeast(viewH)
        return min(contentPx, MAX_SYSTEM_SCROLL_PX)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class AurexSystemScrollCaptureCallback(
        private val hostView: View
    ) : ScrollCaptureCallback {

        private var activeWeb: WebView? = null
        private var origScrollX: Int = 0
        private var origScrollY: Int = 0
        private var origVertScrollBar: Boolean = true
        private var maxScrollY: Int = 0
        private var totalHeightPx: Int = 0
        private var bgColor: Int = Color.WHITE
        private val visualSeq = AtomicLong(1L)

        override fun onScrollCaptureSearch(
            signal: CancellationSignal,
            onReady: Consumer<Rect>
        ) {
            if (signal.isCanceled) {
                onReady.accept(Rect())
                return
            }
            val wv = resolveTargetWebView(hostView)
            if (wv == null) {
                onReady.accept(Rect())
                return
            }
            val totalH = estimateScrollableHeightPx(wv)
            if (totalH <= wv.height + 24) {
                // Page is not meaningfully taller than the viewport
                onReady.accept(Rect())
                return
            }
            val hostLoc = IntArray(2)
            val wvLoc = IntArray(2)
            hostView.getLocationInWindow(hostLoc)
            wv.getLocationInWindow(wvLoc)
            val left = (wvLoc[0] - hostLoc[0]).coerceAtLeast(0)
            val top = (wvLoc[1] - hostLoc[1]).coerceAtLeast(0)
            val rect = Rect(left, top, left + wv.width, top + wv.height)
            onReady.accept(rect)
        }

        override fun onScrollCaptureStart(
            session: ScrollCaptureSession,
            signal: CancellationSignal,
            onReady: Runnable
        ) {
            val wv = resolveTargetWebView(hostView)
            activeWeb = wv
            if (wv != null && !signal.isCanceled) {
                origScrollX = wv.scrollX
                origScrollY = wv.scrollY
                origVertScrollBar = wv.isVerticalScrollBarEnabled
                totalHeightPx = estimateScrollableHeightPx(wv)
                maxScrollY = (totalHeightPx - wv.height).coerceAtLeast(0)
                bgColor = Color.WHITE
                runCatching { wv.isVerticalScrollBarEnabled = false }
            }
            onReady.run()
        }

        override fun onScrollCaptureImageRequest(
            session: ScrollCaptureSession,
            signal: CancellationSignal,
            captureArea: Rect,
            onComplete: Consumer<Rect>
        ) {
            val wv = activeWeb ?: resolveTargetWebView(hostView)
            if (wv == null || signal.isCanceled || captureArea.isEmpty) {
                onComplete.accept(Rect())
                return
            }

            val viewW = wv.width.coerceAtLeast(1)
            val viewH = wv.height.coerceAtLeast(1)
            // Refresh content height in case lazy content expanded while scrolling
            totalHeightPx = maxOf(totalHeightPx, estimateScrollableHeightPx(wv))
            maxScrollY = (totalHeightPx - viewH).coerceAtLeast(0)

            // captureArea coordinates are relative to the initial scroll position (origScrollY)
            val docTop = (origScrollY + captureArea.top).coerceIn(0, totalHeightPx)
            val docBottom = (origScrollY + captureArea.bottom).coerceIn(docTop, totalHeightPx)
            val sliceH = (docBottom - docTop).coerceAtMost(viewH)
            if (sliceH <= 0) {
                onComplete.accept(Rect())
                return
            }

            val targetScrollY = docTop.coerceIn(0, maxScrollY)
            val capturedResult = Rect(
                captureArea.left.coerceIn(0, viewW),
                docTop - origScrollY,
                captureArea.right.coerceIn(0, viewW),
                (docTop + sliceH) - origScrollY
            )
            if (capturedResult.isEmpty) {
                onComplete.accept(Rect())
                return
            }

            val completed = AtomicBoolean(false)
            fun renderAndFinish() {
                if (!completed.compareAndSet(false, true)) return
                if (signal.isCanceled) {
                    onComplete.accept(Rect())
                    return
                }
                val surface = session.surface
                if (!surface.isValid) {
                    onComplete.accept(Rect())
                    return
                }
                var canvas: Canvas? = null
                try {
                    canvas = runCatching { surface.lockHardwareCanvas() }.getOrNull()
                        ?: surface.lockCanvas(null)
                    if (canvas != null) {
                        canvas.drawColor(bgColor)
                        canvas.save()
                        // Align requested docTop onto y=0 of the surface canvas
                        val offsetInViewport = docTop - wv.scrollY
                        canvas.translate(
                            -wv.scrollX.toFloat() - capturedResult.left.toFloat(),
                            -wv.scrollY.toFloat() - offsetInViewport.toFloat()
                        )
                        wv.draw(canvas)
                        canvas.restore()
                    }
                } catch (_: Throwable) {
                    onComplete.accept(Rect())
                    return
                } finally {
                    if (canvas != null) {
                        runCatching { surface.unlockCanvasAndPost(canvas) }
                    }
                }
                onComplete.accept(capturedResult)
            }

            if (wv.scrollY != targetScrollY) {
                wv.scrollTo(origScrollX, targetScrollY)
            }
            // Wait for Chromium compositor to paint the new scroll position (with 160ms safety cap)
            val seq = visualSeq.incrementAndGet()
            runCatching {
                wv.postVisualStateCallback(seq, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        mainHandler.post { renderAndFinish() }
                    }
                })
            }.onFailure {
                mainHandler.postDelayed({ renderAndFinish() }, 60L)
            }
            mainHandler.postDelayed({ renderAndFinish() }, 160L)
        }

        override fun onScrollCaptureEnd(onReady: Runnable) {
            val wv = activeWeb
            activeWeb = null
            if (wv != null && wv.isAttachedToWindow) {
                runCatching {
                    wv.isVerticalScrollBarEnabled = origVertScrollBar
                    wv.scrollTo(origScrollX, origScrollY)
                }
            }
            onReady.run()
        }
    }
}
