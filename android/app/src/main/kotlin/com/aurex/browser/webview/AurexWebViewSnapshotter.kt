package com.aurex.browser

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

internal object AurexWebViewSnapshotter {
    // Sample a 9x13 grid (117 points) so AMOLED pure-black dark pages with
    // text/UI elements are not falsely rejected as blank captures.
    private fun isBitmapBlankOrBlack(bmp: Bitmap): Boolean {
        val bw = bmp.width
        val bh = bmp.height
        if (bw <= 0 || bh <= 0) return true
        var firstPixel = 0
        var hasFirst = false
        for (yi in 1..13) {
            val py = ((bh * yi) / 14).coerceIn(0, bh - 1)
            for (xi in 1..9) {
                val px = ((bw * xi) / 10).coerceIn(0, bw - 1)
                val c = bmp.getPixel(px, py)
                val a = (c ushr 24) and 0xFF
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                if (a > 16 && (r >= 4 || g >= 4 || b >= 4)) return false
                if (!hasFirst) {
                    firstPixel = c
                    hasFirst = true
                } else if (c != firstPixel && a > 16) {
                    return false
                }
            }
        }
        return true
    }

    private fun findFlutterSurfaceView(root: View): SurfaceView? {
        var best: SurfaceView? = null
        var bestArea = 0L
        val stack = ArrayDeque<View>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val v = stack.removeLast()
            if (v.visibility != View.VISIBLE) continue
            if (v is SurfaceView && v.holder?.surface?.isValid == true && v.width > 0 && v.height > 0) {
                val cls = v.javaClass.name
                if (cls.contains("FlutterSurfaceView")) return v
                val area = v.width.toLong() * v.height.toLong()
                if (area > bestArea) {
                    bestArea = area
                    best = v
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    stack.add(v.getChildAt(i))
                }
            }
        }
        return best
    }

    fun captureSnapshot(
        activity: Activity,
        webView: WebView,
        mainHandler: Handler,
        reqWidth: Int,
        allowSurfaceCopy: Boolean,
        onResult: (ByteArray?) -> Unit
    ) {
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) {
            onResult(null)
            return
        }
        val scale = (reqWidth.toFloat() / w.toFloat()).coerceAtMost(1f)
        val tw = (w * scale).toInt().coerceAtLeast(1)
        val th = (h * scale).toInt().coerceAtLeast(1)
        val replied = AtomicBoolean(false)
        fun finish(bytes: ByteArray?) {
            if (replied.compareAndSet(false, true)) {
                mainHandler.post { onResult(bytes) }
            }
        }
        val captureStartNs = System.nanoTime()
        fun encodeAndFinish(bmp: Bitmap, source: String) {
            AurexWebViewMediaSniffer.MEDIA_PROBE_EXEC.execute {
                val bytes = runCatching {
                    val baos = ByteArrayOutputStream(24 * 1024)
                    bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                    baos.toByteArray()
                }.getOrNull()
                runCatching { bmp.recycle() }
                val elapsedMs = (System.nanoTime() - captureStartNs) / 1_000_000L
                Log.d("AurexTiming", "[Snapshot] source=$source bytes=${bytes?.size ?: 0} elapsed=${elapsedMs}ms")
                finish(bytes)
            }
        }
        fun trySurfacePixelCopyFallback() {
            if (!allowSurfaceCopy || Build.VERSION.SDK_INT < 26 || !webView.isAttachedToWindow || webView.visibility != View.VISIBLE) {
                finish(null)
                return
            }
            val decor = activity.window?.decorView
            val sv = decor?.let { findFlutterSurfaceView(it) }
            if (sv == null || sv.width <= 0 || sv.height <= 0) {
                finish(null)
                return
            }
            val wvLoc = IntArray(2)
            val svLoc = IntArray(2)
            webView.getLocationInWindow(wvLoc)
            sv.getLocationInWindow(svLoc)
            val relX = wvLoc[0] - svLoc[0]
            val relY = wvLoc[1] - svLoc[1]
            val srcRect = Rect(
                relX.coerceAtLeast(0),
                relY.coerceAtLeast(0),
                (relX + w).coerceAtMost(sv.width),
                (relY + h).coerceAtMost(sv.height)
            )
            if (srcRect.width() < (w * 0.5f).toInt().coerceAtLeast(1) ||
                srcRect.height() < (h * 0.5f).toInt().coerceAtLeast(1)
            ) {
                finish(null)
                return
            }
            val dstScale = (reqWidth.toFloat() / srcRect.width().toFloat()).coerceAtMost(1f)
            val dstW = (srcRect.width() * dstScale).toInt().coerceAtLeast(1)
            val dstH = (srcRect.height() * dstScale).toInt().coerceAtLeast(1)
            val dstBmp = runCatching { Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888) }.getOrNull()
            if (dstBmp == null) {
                finish(null)
                return
            }
            try {
                PixelCopy.request(sv, srcRect, dstBmp, { copyRes ->
                    if (copyRes == PixelCopy.SUCCESS) {
                        AurexWebViewMediaSniffer.MEDIA_PROBE_EXEC.execute {
                            if (isBitmapBlankOrBlack(dstBmp)) {
                                runCatching { dstBmp.recycle() }
                                finish(null)
                            } else {
                                encodeAndFinish(dstBmp, "PixelCopyFallback")
                            }
                        }
                    } else {
                        runCatching { dstBmp.recycle() }
                        finish(null)
                    }
                }, mainHandler)
            } catch (_: Throwable) {
                runCatching { dstBmp.recycle() }
                finish(null)
            }
        }
        // Capture pure WebView content first via webView.draw() so Flutter overlays
        // (floating capsule toolbar, MediaFab) are never baked into the tab snapshot.
        // Only fall back to FlutterSurfaceView PixelCopy if webView.draw() is blank/black
        // (e.g. hardware-only WebGL/DRM surface).
        val swBmp = runCatching {
            Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565).also { b ->
                val c = Canvas(b)
                c.scale(scale, scale)
                webView.draw(c)
            }
        }.getOrNull()
        if (swBmp != null) {
            AurexWebViewMediaSniffer.MEDIA_PROBE_EXEC.execute {
                if (isBitmapBlankOrBlack(swBmp)) {
                    runCatching { swBmp.recycle() }
                    mainHandler.post { trySurfacePixelCopyFallback() }
                } else {
                    encodeAndFinish(swBmp, "webView.draw")
                }
            }
        } else {
            trySurfacePixelCopyFallback()
        }
    }
}
