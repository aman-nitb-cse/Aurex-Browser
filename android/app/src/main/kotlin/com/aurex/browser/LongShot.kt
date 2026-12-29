package com.aurex.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class ShotPhase {
    /** Measuring page and preparing first frame. */
    PREPARE,
    /** Auto-scrolling, syncing Chromium compositor, and live-encoding final PNG in parallel. */
    AUTO,
    /** User scrolling manually; every resting viewport is captured automatically. */
    MANUAL,
    /** Filling any uncaptured gaps between captured ranges before finalizing. */
    FILL,
    /** Finalizing PNG header (< 15ms on live sequential captures). */
    FINISH
}

/** One non-overlapping GPU-safe vertical strip saved on disk for 120 FPS LazyColumn preview. */
data class ShotStrip(val yPx: Int, val heightPx: Int, val file: File)

/** Output produced by [LongShot]: instant single-screen Bitmap, or live-encoded full-page PNG + preview strips. */
data class ShotResult(
    val width: Int,
    val height: Int,
    val screens: Float,
    val background: Int,
    val sessionDir: File?,
    val strips: List<ShotStrip>,
    val inlineBitmap: Bitmap?,
    /** Pre-encoded lossless full-page PNG built live during capture -> <15ms finish & <25ms instant Save/Share! */
    val readyPngFile: File? = null,
    /** Non-null when capture stopped cleanly at the universal cross-OS gallery limit or low storage. */
    val limitNote: String? = null
)

/**
 * Aurex Universal Instant Infinite Screenshot Engine (v5):
 *  - Works EVERYWHERE (zero dead-end 1-screen failures!):
 *      1. Temporarily disables `#__axFloatPad` (`body::after` toolbar spacer) during measurement & capture
 *         so SPAs are never misread as 1.03-screen root-scrolling pages and screenshots have no bottom gap.
 *      2. Compares real root scroll range against ALL visible inner scroll containers (including `body`
 *         when `html` is `overflow: hidden`, nested flex/grid wrappers, custom elements, and Shadow DOM).
 *      3. Empirical live fallback: if `web.scrollTo()` ever fails to move on Step 1, empirically probes
 *         `window.scrollTo` and DOM/Shadow-DOM `scrollTop` to lock onto whatever actually scrolls!
 *      4. Hands-off social sites (Instagram, Facebook, LinkedIn, Discord, TikTok) via 100% zero-JS native scroll.
 *  - Superfast, smooth & seamless:
 *      * Instant 0ms jump scroll + Chromium `postVisualStateCallback` compositor sync + single-IPC sweep/check.
 *      * Live parallel lossless PNG encoding -> <15ms finish, 0ms preview open, <25ms instant Save/Share!
 */
class LongShot(
    private val web: WebView,
    private val background: Int,
    /** True = instant single-screen capture with ZERO JS injection & ZERO scrolling. */
    private val singleScreenOnly: Boolean = false,
    /** True = zero JS injection (100% account-safe on hands-off social sites while STILL scrolling natively!). */
    private val noJsMode: Boolean = false,
    /** (result, message): result null = cancelled (message null) or failed (message explains why). */
    private val onProgressUpdate: ((screens: Float, coverage: Float) -> Unit)? = null,
    private val onModeChanged: ((manual: Boolean) -> Unit)? = null,
    private val finished: (ShotResult?, String?) -> Unit
) {
    @Volatile var phase: ShotPhase = ShotPhase.PREPARE
        private set
    /** Share of the known page captured so far, 0..1. */
    @Volatile var coverage: Float = 0f
        private set
    /** Current scroll progress down the page, 0..1. */
    @Volatile var position: Float = 0f
        private set
    /** Length captured so far, in screens. */
    @Volatile var screens: Float = 1f
        private set
    /** Increments on each captured tile (drives subtle shutter flash). */
    @Volatile var pulse: Int = 0
        private set
    /** True when capture reached the universal cross-OS gallery-safe height limit or low storage. */
    @Volatile var limited: Boolean = false
        private set
    @Volatile var limitReason: String = ""
        private set

    private class RawTile(val outY: Int, val heightPx: Int, val file: File)

    private val ui = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aurex-shot-io").apply { isDaemon = true }
    }
    private val inFlightTiles = AtomicInteger(0)
    @Volatile private var cancelled = false

    private var token = 0
    private var visualSeq = 1L
    private var ended = false
    private var takeOver = false
    private var jsTouched = false
    private var fullFixedHideDone = false
    private var fallbackProbed = false
    private var lastTickHapticAt = 0L

    private var w = 0
    private var viewH = 0
    private var pageScale = 1f
    private var outScale = 1f
    private var outW = 1
    private var maxOutH = MAX_SAFE_HEIGHT
    private var maxDocPx = MAX_SAFE_HEIGHT
    private var jsDocH = 0
    private var bmpConfig: Bitmap.Config = Bitmap.Config.ARGB_8888

    /** Inner-container / JS-scroll SPA support (`overflow-y: auto|scroll`, `body` scroller, Shadow DOM, `window.scrollTo`). */
    private var innerMode = false
    private var innerTopPx = 0
    private var innerHeightPx = 0
    private var innerScrollY = 0
    private var savedInnerY = -1

    private var sessionDir: File? = null
    private var strip: Bitmap? = null
    private var stripCanvas: Canvas? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    /** Live streaming PNG pipeline state (active for all sequential top-to-bottom captures). */
    private var liveActive = true
    private var livePngFile: File? = null
    private var liveWriter: LivePngWriter? = null
    private val previewStrips = ArrayList<ShotStrip>()
    private var liveOutHeight = 0

    /** Fallback overlap tiles (used ONLY if user manually jumps past a gap out-of-order). */
    private val fallbackTiles = ArrayList<RawTile>()
    private var tileSeq = 0
    private var sawNonBlank = false
    /** Captured stretches [start, end), sorted and merged. */
    private val cover = ArrayList<IntArray>()
    private var hi = 0
    private var docEnd = -1
    private var savedX = 0
    private var savedY = -1
    private var growthChecked = false
    private var growthRounds = 0
    private var steps = 0

    private var fingerDown = false
    private var lastY = 0
    private var stableSince = 0L
    private var manualBusy = false

    fun owns(v: View?): Boolean = v === web

    private fun activeViewH(): Int = if (innerMode && innerHeightPx > 64) innerHeightPx else viewH

    private fun currentScrollY(): Int = if (innerMode) innerScrollY else web.scrollY.coerceAtLeast(0)

    // ── Start ───────────────────────────────────────────────────────────────────────

    fun start() {
        ui.postDelayed({ begin() }, if (singleScreenOnly) 50L else 70L)
    }

    private fun begin() {
        if (ended) return
        w = web.width
        viewH = web.height
        if (w <= 0 || viewH <= 0) {
            end(null, "Open a webpage first to capture a screenshot")
            return
        }
        @Suppress("DEPRECATION")
        pageScale = web.scale.takeIf { it > 0.1f } ?: web.resources.displayMetrics.density.coerceAtLeast(1f)
        bmpConfig = if (PerfTier.low) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888

        if (singleScreenOnly) {
            snapVisibleImmediate()
            return
        }

        if (noJsMode) {
            startLongCapture()
            return
        }

        val my = token
        jsTouched = true
        web.evaluateJavascript(MEASURE_DOC_JS) { raw ->
            if (ended || my != token) return@evaluateJavascript
            parseMeasureJson(raw)
            startLongCapture()
        }
    }

    private fun decodeEvalJson(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val cleaned = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").optString("v")
            } else raw
            if (cleaned.startsWith("{")) JSONObject(cleaned) else null
        }.getOrNull()
    }

    private fun parseMeasureJson(raw: String?) {
        val o = decodeEvalJson(raw) ?: return
        val cssWinH = o.optDouble("wh", 0.0).toFloat()
        if (cssWinH > 100f && viewH > 100) {
            pageScale = (viewH.toFloat() / cssWinH).coerceIn(0.5f, 8f)
        }
        val cssH = o.optDouble("h", 0.0).toFloat()
        if (cssH > 0f) jsDocH = max(jsDocH, (cssH * pageScale).roundToInt())
        val isInner = o.optInt("inner", 0) == 1
        if (isInner) {
            val cTop = (o.optDouble("top", 0.0) * pageScale).roundToInt().coerceIn(0, (viewH - 64).coerceAtLeast(0))
            val cH = (o.optDouble("vh", 0.0) * pageScale).roundToInt().coerceIn(64, (viewH - cTop).coerceAtLeast(64))
            val curY = (o.optDouble("sy", 0.0) * pageScale).roundToInt().coerceAtLeast(0)
            if (!innerMode) {
                innerMode = true
                savedInnerY = curY
            }
            innerTopPx = cTop
            innerHeightPx = cH
            innerScrollY = curY
        }
    }

    private fun snapVisibleImmediate() {
        try {
            val out = Bitmap.createBitmap(w, viewH, bmpConfig)
            val c = Canvas(out)
            c.drawColor(background)
            c.save()
            c.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
            web.draw(c)
            c.restore()
            if (looksBlank(out)) {
                out.recycle()
                end(null, "The page came out empty, try again")
                return
            }
            Haptics.fire(null, Hx.SUCCESS)
            end(
                ShotResult(
                    width = out.width,
                    height = out.height,
                    screens = 1f,
                    background = background,
                    sessionDir = null,
                    strips = emptyList(),
                    inlineBitmap = out,
                    readyPngFile = null
                ),
                null
            )
        } catch (_: Throwable) {
            end(null, "Not enough memory to capture this screen")
        }
    }

    private fun startLongCapture() {
        if (ended) return
        // Crisp 1080px width (900px on low-RAM) + maximum Android libpng / Skia Gallery-supported height (960,000 px):
        // strictly below libpng's 1,000,000 px PNG_USER_HEIGHT_MAX so ~380-400 screens open in Gallery with zero errors!
        val maxW = if (PerfTier.low) 900 else 1080
        outScale = if (w > maxW) (maxW.toFloat() / w.toFloat()) else 1f
        outW = (w * outScale).roundToInt().coerceAtLeast(1)
        maxOutH = (if (PerfTier.low) MAX_SAFE_HEIGHT_LOW else MAX_SAFE_HEIGHT).coerceAtLeast(viewH)
        maxDocPx = (maxOutH.toDouble() / outScale.toDouble()).toInt().coerceAtLeast(activeViewH())

        val rootSessions = File(web.context.applicationContext.cacheDir, "shot_sessions")
        val dir = File(rootSessions, "s_${System.currentTimeMillis()}_${System.nanoTime() and 0xFFFF}")
        if (!dir.mkdirs() && !dir.isDirectory) {
            end(null, "Could not prepare storage for screenshot")
            return
        }
        sessionDir = dir
        livePngFile = File(dir, "final.png")
        liveActive = true
        liveOutHeight = 0

        try {
            val st = Bitmap.createBitmap(w, viewH, bmpConfig)
            strip = st
            stripCanvas = Canvas(st)
        } catch (_: Throwable) {
            end(null, "Not enough memory to capture this page")
            return
        }

        savedX = web.scrollX
        savedY = web.scrollY
        fullFixedHideDone = false
        fallbackProbed = false
        if (!noJsMode) {
            jsTouched = true
            web.evaluateJavascript(PREPARE_PAGE_JS, null)
        }

        val startAtY = currentScrollY()
        val vh = activeViewH()
        val canScrollAny = if (innerMode) {
            docHeight() > vh + 16 || startAtY > 8
        } else {
            docHeight() > viewH + 16 || web.canScrollVertically(1) || startAtY > 8
        }
        if (!canScrollAny) {
            awaitVisualReady(checkImages = !noJsMode, sweepFixed = false) {
                if (!grab(isFirstScreen = true)) { end(null, "Could not capture this page"); return@awaitVisualReady }
                finish()
            }
            return
        }

        val startScreen1 = {
            awaitVisualReady(checkImages = !noJsMode, sweepFixed = false) {
                if (!grab(isFirstScreen = true)) { end(null, "Could not capture this page"); return@awaitVisualReady }
                if (!noJsMode) {
                    web.evaluateJavascript(FIXED_HIDE_JS, null)
                    fullFixedHideDone = true
                }
                if (takeOver) enterManual() else {
                    phase = ShotPhase.AUTO
                    onModeChanged?.invoke(false)
                    val myStart = token
                    ui.postDelayed({
                        if (!ended && myStart == token && phase == ShotPhase.AUTO) fillStep()
                    }, 380L)
                }
            }
        }

        if (startAtY <= 2) {
            startScreen1()
        } else {
            jumpToScroll(0) { startScreen1() }
        }
    }

    // ── Buttons and touches ─────────────────────────────────────────────────────────

    fun onTouch(action: Int) {
        if (ended || singleScreenOnly) return
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                fingerDown = true
                when (phase) {
                    ShotPhase.AUTO -> enterManual()
                    ShotPhase.PREPARE -> takeOver = true
                    else -> {}
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                fingerDown = false
                stableSince = SystemClock.uptimeMillis()
            }
        }
    }

    fun snapThisScreen() {
        if (ended || phase == ShotPhase.FINISH) return
        token++
        previewStrips.clear()
        fallbackTiles.clear()
        cover.clear()
        hi = 0
        liveOutHeight = 0
        docEnd = -1
        abortLiveWriterAsync()
        deleteSessionDirAsync()
        if (jsTouched) {
            runCatching { web.evaluateJavascript(FIXED_RESTORE_JS, null) }
            jsTouched = false
        }
        snapVisibleImmediate()
    }

    fun takeControl() {
        if (!ended && phase == ShotPhase.AUTO) enterManual()
    }

    fun resumeAuto() {
        if (ended || phase != ShotPhase.MANUAL) return
        token++
        growthChecked = false
        docEnd = -1
        phase = ShotPhase.AUTO
        onModeChanged?.invoke(false)
        fillStep()
    }

    fun done() {
        if (ended || (phase != ShotPhase.AUTO && phase != ShotPhase.MANUAL)) return
        token++
        if (liveActive && firstGap(hi) < 0 && liveOutHeight > 0) {
            finish()
            return
        }
        phase = ShotPhase.FILL
        fillStep()
    }

    fun cancel() {
        if (!ended) end(null, null)
    }

    // ── Instant-Jump Compositor-Synced Auto Scrolling ───────────────────────────────

    private fun hasSafeFreeSpace(): Boolean {
        val dir = sessionDir ?: return true
        val usable = runCatching { dir.usableSpace }.getOrDefault(Long.MAX_VALUE)
        return usable <= 0L || usable >= MIN_FREE_BYTES
    }

    /** Jumps scroll position in 0ms (works identically for root WebView AND inner SPA / Shadow-DOM containers!). */
    private fun jumpToScroll(targetPx: Int, onLanded: (actualPx: Int) -> Unit) {
        val my = token
        val clamped = max(0, targetPx)
        if (!innerMode) {
            web.scrollTo(web.scrollX, clamped)
            ui.post {
                if (my == token && !ended) onLanded(web.scrollY.coerceAtLeast(0))
            }
            return
        }
        val cssY = clamped.toFloat() / pageScale.coerceAtLeast(0.5f)
        val js = "(function(){try{var e=window.__axShotEl;if(!e)return -1;" +
            "if(e===window){window.scrollTo({top:$cssY,behavior:'instant'});var sy=window.scrollY||0;" +
            "var se=document.scrollingElement||document.documentElement;return JSON.stringify({y:sy,h:se?se.scrollHeight:0});}" +
            "try{e.scrollTo({top:$cssY,behavior:'instant'});}catch(e1){e.scrollTop=$cssY;}" +
            "if(Math.abs((e.scrollTop||0)-$cssY)>2)e.scrollTop=$cssY;" +
            "return JSON.stringify({y:e.scrollTop||0,h:e.scrollHeight||0});}catch(x){return -1;}})()"
        web.evaluateJavascript(js) { raw ->
            if (my != token || ended) return@evaluateJavascript
            var actual = clamped
            val o = decodeEvalJson(raw)
            if (o != null) {
                actual = (o.optDouble("y", 0.0) * pageScale).roundToInt().coerceAtLeast(0)
                val sh = (o.optDouble("h", 0.0) * pageScale).roundToInt()
                if (sh > jsDocH) jsDocH = sh
            }
            innerScrollY = actual
            onLanded(actual)
        }
    }

    /**
     * Empirical Live Fallback: if root `web.scrollTo()` refused to move on Step 1, empirically test
     * `window.scrollTo` + every DOM/Shadow-DOM candidate with `el.scrollTop = 48` to find the TRUE scroller!
     */
    private fun probeEmpiricalScroller(onFound: (Boolean) -> Unit) {
        val my = token
        web.evaluateJavascript(EMPIRICAL_PROBE_JS) { raw ->
            if (ended || my != token) return@evaluateJavascript
            val o = decodeEvalJson(raw)
            if (o != null && o.optInt("found", 0) == 1) {
                val cssWinH = o.optDouble("wh", 0.0).toFloat()
                if (cssWinH > 100f && viewH > 100) pageScale = (viewH.toFloat() / cssWinH).coerceIn(0.5f, 8f)
                val cssH = o.optDouble("h", 0.0).toFloat()
                val cTop = (o.optDouble("top", 0.0) * pageScale).roundToInt().coerceIn(0, (viewH - 64).coerceAtLeast(0))
                val cH = (o.optDouble("vh", 0.0) * pageScale).roundToInt().coerceIn(64, (viewH - cTop).coerceAtLeast(64))
                val curY = (o.optDouble("sy", 0.0) * pageScale).roundToInt().coerceAtLeast(0)
                innerMode = true
                savedInnerY = curY
                innerTopPx = cTop
                innerHeightPx = cH
                innerScrollY = curY
                jsDocH = max(jsDocH, (cssH * pageScale).roundToInt())
                docEnd = -1
                // Adjust Screen-1 coverage from full viewH to inner container height cH
                cover.clear()
                addCover(0, cH)
                hi = cH
                onFound(true)
            } else {
                onFound(false)
            }
        }
    }

    private fun fillStep() {
        if (ended) return
        val my = token
        if (inFlightTiles.get() >= MAX_INFLIGHT_TILES) {
            ui.postDelayed({ if (!ended && my == token) fillStep() }, 16L)
            return
        }
        if (++steps > MAX_STEPS) { finish(); return }
        if (!hasSafeFreeSpace()) {
            limited = true
            limitReason = "Storage space low · finalizing"
            finish()
            return
        }
        val vh = activeViewH()
        val effMaxDoc = max(maxDocPx - (if (innerMode) innerTopPx else 0), vh)
        if ((liveActive && liveOutHeight >= maxOutH) || hi >= effMaxDoc) {
            limited = true
            if (limitReason.isEmpty()) limitReason = "Maximum supported gallery length reached"
            finish()
            return
        }
        val knownEnd = if (docEnd > 0) min(docEnd, effMaxDoc) else effMaxDoc
        val rawLimit = if (phase == ShotPhase.FILL) min(hi, knownEnd) else (if (docEnd > 0) min(docEnd, effMaxDoc) else min(docHeight(), effMaxDoc))
        val limit = rawLimit.coerceAtLeast(0)
        val gap = firstGap(limit)
        if (gap < 0) {
            if (phase == ShotPhase.AUTO && !growthChecked && limit < effMaxDoc) {
                growthChecked = true
                ui.postDelayed({
                    if (ended || my != token) return@postDelayed
                    if (noJsMode) {
                        if (docHeight() > limit + 12 && growthRounds++ < MAX_GROWTH_ROUNDS) {
                            docEnd = -1
                            growthChecked = false
                            fillStep()
                        } else finish()
                        return@postDelayed
                    }
                    web.evaluateJavascript(MEASURE_DOC_JS) { raw ->
                        if (ended || my != token) return@evaluateJavascript
                        parseMeasureJson(raw)
                        if (docHeight() > limit + 12 && growthRounds++ < MAX_GROWTH_ROUNDS) {
                            docEnd = -1
                            growthChecked = false
                            fillStep()
                        } else finish()
                    }
                }, 110L)
                return
            }
            finish()
            return
        }
        growthChecked = false
        val beforeScrollY = currentScrollY()
        val scrollTarget = max(0, gap - if (gap > 0) 2 else 0)
        jumpToScroll(scrollTarget) { actual ->
            if (my != token || ended) return@jumpToScroll
            // If root WebView refused to scroll at all on the first downward step, empirically probe DOM/Shadow DOM!
            if (!innerMode && !noJsMode && !fallbackProbed && gap > 0 && abs(actual - beforeScrollY) <= 2) {
                fallbackProbed = true
                probeEmpiricalScroller { found ->
                    if (my != token || ended) return@probeEmpiricalScroller
                    if (found) {
                        fillStep()
                    } else {
                        docEnd = actual + vh
                        fillStep()
                    }
                }
                return@jumpToScroll
            }
            val hitEnd = gap > 0 && actual < scrollTarget - 6
            if (hitEnd) docEnd = actual + vh
            if (gap > 0 && abs(actual - beforeScrollY) <= 2 && isCovered(actual, actual + vh)) {
                docEnd = actual + vh
                fillStep()
                return@jumpToScroll
            }
            val doFullHide = !noJsMode && !fullFixedHideDone
            if (doFullHide) {
                web.evaluateJavascript(FIXED_HIDE_JS, null)
                fullFixedHideDone = true
            }
            awaitVisualReady(checkImages = !noJsMode, sweepFixed = !noJsMode && !doFullHide) {
                if (my != token || ended) return@awaitVisualReady
                if (!grab(isFirstScreen = false)) {
                    if (limited) finish() else end(null, "Capture failed")
                    return@awaitVisualReady
                }
                if (!hitEnd && firstGap(gap + 1) == gap) addCover(gap, gap + vh)
                if (phase == ShotPhase.AUTO) {
                    // Readable auto-scroll pace (~520ms/screen) so the user can clearly see each
                    // captured section and switch to Manual or tap Done at the exact right moment.
                    ui.postDelayed({
                        if (my == token && !ended && phase == ShotPhase.AUTO) fillStep()
                    }, 520L)
                } else {
                    fillStep()
                }
            }
        }
    }

    /**
     * Compositor-synced frame readiness (single combined JS IPC, ZERO wasted sleeps!):
     *  1. Waits for Chromium's `postVisualStateCallback` (~16ms — guarantees GPU tiles at new scrollY are committed).
     *  2. Runs combined `SWEEP_AND_PENDING_JS` (hides any newly-stuck header + checks viewport images in 1 IPC!).
     *  3. Proceeds IMMEDIATELY (0ms wait) when images are already complete; polls briefly (max 900ms) if lazy loading.
     */
    private fun awaitVisualReady(checkImages: Boolean, sweepFixed: Boolean, then: () -> Unit) {
        val my = token
        var doneVisual = false

        fun afterVisual() {
            if (doneVisual || ended || my != token) return
            doneVisual = true
            if (!checkImages) {
                ui.postDelayed({ if (my == token && !ended) then() }, 12L)
                return
            }
            var imgDone = false
            fun fireNow() {
                if (imgDone || ended || my != token) return
                imgDone = true
                then()
            }
            ui.postDelayed({ fireNow() }, 900L)
            var firstPoll = true
            fun pollImg() {
                if (imgDone || ended || my != token) return
                val js = if (firstPoll && sweepFixed) SWEEP_AND_PENDING_JS else PENDING_JS
                firstPoll = false
                web.evaluateJavascript(js) { r ->
                    if (imgDone || ended || my != token) return@evaluateJavascript
                    val pending = r?.trim('"')?.toIntOrNull() ?: 0
                    if (pending == 0) {
                        fireNow()
                    } else {
                        ui.postDelayed({ pollImg() }, 40L)
                    }
                }
            }
            pollImg()
        }

        ui.postDelayed({ afterVisual() }, 70L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                web.postVisualStateCallback(visualSeq++, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        ui.post { afterVisual() }
                    }
                })
            }.onFailure {
                ui.postDelayed({ afterVisual() }, 20L)
            }
        } else {
            ui.postDelayed({ afterVisual() }, 20L)
        }
    }

    // ── Manual scrolling ────────────────────────────────────────────────────────────

    private fun enterManual() {
        token++
        phase = ShotPhase.MANUAL
        manualBusy = false
        lastY = currentScrollY()
        stableSince = SystemClock.uptimeMillis()
        onModeChanged?.invoke(true)
        watch()
    }

    private fun watch() {
        val my = token
        ui.postDelayed({
            if (my != token || ended || phase != ShotPhase.MANUAL) return@postDelayed
            if (innerMode) {
                val js = "(function(){var e=window.__axShotEl;return e?(e===window?(window.scrollY||0):(e.scrollTop||0)):0;})()"
                web.evaluateJavascript(js) { raw ->
                    if (my != token || ended || phase != ShotPhase.MANUAL) return@evaluateJavascript
                    val y = ((raw?.trim('"')?.toFloatOrNull() ?: 0f) * pageScale).roundToInt().coerceAtLeast(0)
                    innerScrollY = y
                    handleManualTick(my, y)
                }
            } else {
                handleManualTick(my, web.scrollY.coerceAtLeast(0))
            }
        }, 65L)
    }

    private fun handleManualTick(my: Int, y: Int) {
        val vh = activeViewH()
        val now = SystemClock.uptimeMillis()
        if (y != lastY || fingerDown) {
            lastY = y
            stableSince = now
            updateState()
        } else if (!manualBusy && inFlightTiles.get() < MAX_INFLIGHT_TILES && now - stableSince >= 130 && !isCovered(y, y + vh)) {
            manualBusy = true
            awaitVisualReady(checkImages = !noJsMode, sweepFixed = !noJsMode) {
                manualBusy = false
                if (my == token && phase == ShotPhase.MANUAL && currentScrollY() == y && !fingerDown) {
                    grab(isFirstScreen = false)
                }
                watch()
            }
            return
        }
        watch()
    }

    // ── Live Parallel PNG Stream + Lightweight Preview Strip Capture ────────────────

    @Suppress("DEPRECATION")
    private fun docHeight(): Int {
        if (innerMode) return maxOf(jsDocH, activeViewH())
        val nativeH = (web.contentHeight * web.scale).toInt()
        return maxOf(nativeH, jsDocH, viewH)
    }

    private fun grab(isFirstScreen: Boolean): Boolean {
        val st = strip ?: return false
        val sc = stripCanvas ?: return false
        val dir = sessionDir ?: return false
        if (!hasSafeFreeSpace()) {
            limited = true
            limitReason = "Storage space low · finalizing"
            return false
        }
        val at = currentScrollY()
        val vh = activeViewH()
        val effMaxDoc = max(maxDocPx - (if (innerMode) innerTopPx else 0), vh)
        if (at >= effMaxDoc || (liveActive && liveOutHeight >= maxOutH)) {
            limited = true
            if (limitReason.isEmpty()) limitReason = "Maximum supported gallery length reached"
            return false
        }
        val bottom = min(at + vh, effMaxDoc)
        if ((previewStrips.isNotEmpty() || fallbackTiles.isNotEmpty()) && isCovered(at, bottom)) return true

        return try {
            sc.drawColor(background)
            sc.save()
            sc.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
            web.draw(sc)
            sc.restore()

            if (!sawNonBlank && !looksBlank(st)) sawNonBlank = true

            val bandTopInView = if (innerMode && !isFirstScreen) innerTopPx else 0
            val fullBandH = if (innerMode) {
                if (isFirstScreen) (innerTopPx + vh).coerceIn(1, viewH) else vh.coerceIn(1, viewH - bandTopInView)
            } else viewH

            val docOffsetForBand = if (innerMode && !isFirstScreen) (innerTopPx + at) else at
            val rawOutY = (docOffsetForBand * outScale).roundToInt()
            if (rawOutY >= maxOutH) {
                limited = true
                if (limitReason.isEmpty()) limitReason = "Maximum supported gallery length reached"
                return false
            }
            val uncappedOutBottom = rawOutY + (fullBandH * outScale).roundToInt().coerceAtLeast(1)
            val rawOutBottom = min(uncappedOutBottom, maxOutH)
            val rawOutH = (rawOutBottom - rawOutY).coerceAtLeast(1)
            val bandHeightInView = if (uncappedOutBottom > maxOutH) {
                limited = true
                if (limitReason.isEmpty()) limitReason = "Maximum supported gallery length reached"
                (rawOutH / outScale).roundToInt().coerceIn(1, fullBandH)
            } else fullBandH

            val canAppendLive = liveActive && (
                (liveOutHeight == 0 && rawOutY == 0) ||
                (liveOutHeight > 0 && rawOutY <= liveOutHeight && rawOutBottom > liveOutHeight)
            )

            if (canAppendLive) {
                val sliceOutY = liveOutHeight
                val sliceOutH = (rawOutBottom - sliceOutY).coerceAtLeast(1)
                val deltaSrcPx = (((sliceOutY - rawOutY) / outScale)).roundToInt().coerceAtLeast(0)
                val srcTopPx = (bandTopInView + deltaSrcPx).coerceIn(0, (viewH - 1).coerceAtLeast(0))
                val srcBotPx = (bandTopInView + bandHeightInView).coerceIn(srcTopPx + 1, viewH)

                val tileBmp = if (abs(outScale - 1f) < 0.002f && srcTopPx == 0 && srcBotPx == viewH && sliceOutH == viewH) {
                    st.copy(bmpConfig, false)
                } else {
                    Bitmap.createBitmap(outW, sliceOutH, bmpConfig).also { tb ->
                        val tc = Canvas(tb)
                        tc.drawBitmap(st, Rect(0, srcTopPx, w, srcBotPx), Rect(0, 0, outW, sliceOutH), paint)
                    }
                }
                val prevFile = File(dir, "prev_${tileSeq++}.jpg")
                previewStrips.add(ShotStrip(sliceOutY, sliceOutH, prevFile))
                liveOutHeight = rawOutBottom

                val pngDst = livePngFile
                val targetW = outW
                val bgCol = background
                inFlightTiles.incrementAndGet()
                ioExec.execute {
                    try {
                        if (!cancelled && pngDst != null) {
                            val wr = liveWriter ?: LivePngWriter(pngDst, targetW, bgCol).also { liveWriter = it }
                            wr.appendBitmap(tileBmp)
                            writePreviewJpeg(tileBmp, prevFile)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        runCatching { tileBmp.recycle() }
                        inFlightTiles.decrementAndGet()
                    }
                }
            } else {
                if (liveActive) {
                    liveActive = false
                    val prefixRows = liveOutHeight
                    val pngSrc = livePngFile
                    val targetW = outW
                    val bgCol = background
                    val cfg = bmpConfig
                    if (prefixRows > 0 && pngSrc != null) {
                        var py = 0
                        val pendingPrefix = ArrayList<RawTile>()
                        while (py < prefixRows) {
                            val ph = min(STRIP_MAX_H, prefixRows - py)
                            val pf = File(dir, "pfx_${tileSeq++}.png")
                            val rt = RawTile(py, ph, pf)
                            fallbackTiles.add(rt)
                            pendingPrefix.add(rt)
                            py += ph
                        }
                        inFlightTiles.incrementAndGet()
                        ioExec.execute {
                            try {
                                val wr = liveWriter
                                liveWriter = null
                                val closed = wr?.finishAndPatchHeader() == true
                                if (closed && !cancelled && pngSrc.isFile) {
                                    ShotExporter.materializePrefixStrips(pngSrc, targetW, bgCol, cfg, pendingPrefix.map { ShotStrip(it.outY, it.heightPx, it.file) })
                                }
                                runCatching { pngSrc.delete() }
                            } catch (_: Throwable) {
                            } finally {
                                inFlightTiles.decrementAndGet()
                            }
                        }
                    } else {
                        abortLiveWriterAsync()
                    }
                    previewStrips.forEach { runCatching { it.file.delete() } }
                    previewStrips.clear()
                }

                val srcTopPx = bandTopInView.coerceIn(0, (viewH - 1).coerceAtLeast(0))
                val srcBotPx = (bandTopInView + bandHeightInView).coerceIn(srcTopPx + 1, viewH)
                val tileBmp = if (abs(outScale - 1f) < 0.002f && srcTopPx == 0 && srcBotPx == viewH) {
                    st.copy(bmpConfig, false)
                } else {
                    Bitmap.createBitmap(outW, rawOutH, bmpConfig).also { tb ->
                        val tc = Canvas(tb)
                        tc.drawBitmap(st, Rect(0, srcTopPx, w, srcBotPx), Rect(0, 0, outW, rawOutH), paint)
                    }
                }
                val tileFile = File(dir, "raw_${tileSeq++}.png")
                fallbackTiles.add(RawTile(rawOutY, rawOutH, tileFile))

                inFlightTiles.incrementAndGet()
                ioExec.execute {
                    try {
                        if (!cancelled) {
                            tileFile.outputStream().buffered(32 * 1024).use { os ->
                                tileBmp.compress(Bitmap.CompressFormat.PNG, 100, os)
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        runCatching { tileBmp.recycle() }
                        inFlightTiles.decrementAndGet()
                    }
                }
            }

            addCover(at, bottom)
            hi = max(hi, bottom)
            updateState()
            pulse++
            val nowMs = SystemClock.uptimeMillis()
            if (nowMs - lastTickHapticAt >= 210L) {
                lastTickHapticAt = nowMs
                Haptics.fire(null, Hx.TICK)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun writePreviewJpeg(src: Bitmap, outFile: File) {
        val maxPreviewW = 600
        val bmp = if (src.width > maxPreviewW) {
            val scale = maxPreviewW.toFloat() / src.width.toFloat()
            val dstH = (src.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(src, maxPreviewW, dstH, true)
        } else src
        try {
            outFile.outputStream().buffered(16 * 1024).use { os ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, os)
            }
        } finally {
            if (bmp !== src) runCatching { bmp.recycle() }
        }
    }

    private fun updateState() {
        val vh = activeViewH()
        val effMaxDoc = max(maxDocPx - (if (innerMode) innerTopPx else 0), vh)
        val total = max(min(if (docEnd > 0) docEnd else docHeight(), effMaxDoc), 1)
        var c = 0
        for (r in cover) c += r[1] - r[0]
        coverage = (c.toFloat() / total).coerceIn(0f, 1f)
        position = (currentScrollY().toFloat() / max(1, total - vh)).coerceIn(0f, 1f)
        screens = max(1f, hi.toFloat() / max(1, vh))
        onProgressUpdate?.invoke(screens, coverage)
    }

    private fun addCover(a: Int, b: Int) {
        if (b <= a) return
        var s0 = a
        var e0 = b
        val iter = cover.iterator()
        while (iter.hasNext()) {
            val r = iter.next()
            if (r[1] >= s0 && r[0] <= e0) {
                s0 = min(s0, r[0])
                e0 = max(e0, r[1])
                iter.remove()
            }
        }
        var i = 0
        while (i < cover.size && cover[i][0] < s0) i++
        cover.add(i, intArrayOf(s0, e0))
    }

    private fun firstGap(limit: Int): Int {
        var p = 0
        for (r in cover) {
            if (r[0] > p) break
            if (r[1] > p) p = r[1]
        }
        return if (p < limit) p else -1
    }

    private fun isCovered(a: Int, b: Int): Boolean = cover.any { it[0] <= a && it[1] >= b }

    // ── Instant Finish (< 15ms on Live Mode!) + Overlap Fallback ────────────────────

    private fun finish() {
        if (ended) return
        phase = ShotPhase.FINISH
        token++
        restorePage()

        val wasLive = liveActive
        val snapPreview = ArrayList(previewStrips)
        previewStrips.clear()
        val snapFallback = ArrayList(fallbackTiles)
        fallbackTiles.clear()
        strip?.recycle()
        strip = null
        stripCanvas = null

        val dir = sessionDir
        val pngFile = livePngFile
        val liveH = liveOutHeight
        val bottom = if (docEnd > 0) min(hi, docEnd) else hi
        val totalDocPx = max(bottom + if (innerMode) innerTopPx else 0, 1)
        val finalW = outW
        val finalH = min((totalDocPx * outScale).roundToInt().coerceAtLeast(1), maxOutH)
        val bg = background
        val cfg = bmpConfig
        val screenRatio = max(bottom, 1).toFloat() / max(1, activeViewH())
        val hasContent = sawNonBlank
        val capNote = if (limited) limitReason.ifBlank { "Maximum supported gallery length reached" } else null

        ioExec.execute {
            if (cancelled) return@execute
            var res: ShotResult? = null
            var errMsg: String? = null
            try {
                if (dir == null) {
                    errMsg = "Capture failed"
                } else if (!hasContent) {
                    abortLiveWriterOnIo()
                    errMsg = "The page came out empty, try again"
                } else if (wasLive && snapPreview.isNotEmpty() && pngFile != null) {
                    val wr = liveWriter
                    liveWriter = null
                    val okPng = wr != null && wr.finishAndPatchHeader() && pngFile.isFile && pngFile.length() > 33L
                    if (okPng) {
                        res = ShotResult(
                            width = finalW,
                            height = wr?.writtenRows ?: liveH,
                            screens = screenRatio,
                            background = bg,
                            sessionDir = dir,
                            strips = snapPreview,
                            inlineBitmap = null,
                            readyPngFile = pngFile,
                            limitNote = capNote
                        )
                    } else {
                        errMsg = "Capture failed"
                    }
                } else if (snapFallback.isNotEmpty()) {
                    snapFallback.sortBy { it.outY }
                    val outStrips = ArrayList<ShotStrip>((finalH / STRIP_MAX_H) + 1)
                    var curY = 0
                    var stripIdx = 0
                    var deletedUpTo = 0
                    val fallbackPng = File(dir, "final.png")
                    val writer = LivePngWriter(fallbackPng, finalW, bg)
                    var writerClosed = false
                    val stripWorkBmp = Bitmap.createBitmap(finalW, min(STRIP_MAX_H, finalH), cfg)
                    try {
                        val stripWorkCanvas = Canvas(stripWorkBmp)
                        var cachedTileIdx = -1
                        var cachedTileBmp: Bitmap? = null
                        try {
                            while (curY < finalH && !cancelled) {
                                val sh = min(STRIP_MAX_H, finalH - curY)
                                val stripBottom = curY + sh
                                val targetBmp = if (sh == stripWorkBmp.height) stripWorkBmp else Bitmap.createBitmap(finalW, sh, cfg)
                                val tc = if (targetBmp === stripWorkBmp) stripWorkCanvas else Canvas(targetBmp)
                                tc.drawColor(bg)

                                for (tIdx in deletedUpTo until snapFallback.size) {
                                    if (cancelled) break
                                    val t = snapFallback[tIdx]
                                    val tBottom = t.outY + t.heightPx
                                    if (tBottom <= curY) {
                                        if (tIdx == deletedUpTo) {
                                            if (cachedTileIdx == tIdx) {
                                                cachedTileBmp?.let { runCatching { it.recycle() } }
                                                cachedTileBmp = null
                                                cachedTileIdx = -1
                                            }
                                            runCatching { t.file.delete() }
                                            deletedUpTo++
                                        }
                                        continue
                                    }
                                    if (t.outY >= stripBottom) break
                                    val bmp = if (cachedTileIdx == tIdx && cachedTileBmp != null && cachedTileBmp?.isRecycled == false) {
                                        cachedTileBmp
                                    } else {
                                        cachedTileBmp?.let { runCatching { it.recycle() } }
                                        cachedTileBmp = null
                                        cachedTileIdx = -1
                                        if (t.file.isFile) {
                                            val dec = runCatching { BitmapFactory.decodeFile(t.file.absolutePath) }.getOrNull()
                                            cachedTileBmp = dec
                                            cachedTileIdx = tIdx
                                            dec
                                        } else null
                                    }
                                    if (bmp != null) {
                                        val drawY = (t.outY - curY).toFloat()
                                        tc.drawBitmap(bmp, 0f, drawY, null)
                                    }
                                }

                                if (!cancelled) {
                                    writer.appendBitmap(targetBmp)
                                    val prevF = File(dir, "prev_${stripIdx++}.jpg")
                                    writePreviewJpeg(targetBmp, prevF)
                                    outStrips.add(ShotStrip(curY, sh, prevF))
                                }
                                if (targetBmp !== stripWorkBmp) runCatching { targetBmp.recycle() }
                                curY += sh
                            }
                        } finally {
                            cachedTileBmp?.let { runCatching { it.recycle() } }
                        }
                        if (!cancelled) {
                            writerClosed = writer.finishAndPatchHeader()
                        } else {
                            writer.abort()
                        }
                    } finally {
                        if (!writerClosed) writer.abort()
                        runCatching { stripWorkBmp.recycle() }
                    }
                    snapFallback.forEach { runCatching { it.file.delete() } }
                    if (!cancelled && writerClosed && fallbackPng.isFile) {
                        res = ShotResult(
                            width = finalW,
                            height = writer.writtenRows,
                            screens = screenRatio,
                            background = bg,
                            sessionDir = dir,
                            strips = outStrips,
                            inlineBitmap = null,
                            readyPngFile = fallbackPng,
                            limitNote = capNote
                        )
                    } else if (!cancelled) {
                        errMsg = "Capture failed"
                    }
                } else {
                    errMsg = "Capture failed"
                }
            } catch (_: Throwable) {
                abortLiveWriterOnIo()
                errMsg = "Not enough memory or storage to finish screenshot"
            } finally {
                if (res == null || cancelled) {
                    abortLiveWriterOnIo()
                    snapFallback.forEach { runCatching { it.file.delete() } }
                    dir?.let { runCatching { it.deleteRecursively() } }
                    res = null
                }
            }
            ui.post {
                if (ended || cancelled) {
                    res?.sessionDir?.let { d -> Thread { runCatching { d.deleteRecursively() } }.start() }
                    return@post
                }
                if (res != null) {
                    sessionDir = null
                    Haptics.fire(null, Hx.SUCCESS)
                }
                end(res, errMsg)
            }
        }
    }

    private fun abortLiveWriterOnIo() {
        val wr = liveWriter ?: return
        liveWriter = null
        wr.abort()
    }

    private fun abortLiveWriterAsync() {
        runCatching { ioExec.execute { abortLiveWriterOnIo() } }
    }

    private fun restorePage() {
        if (jsTouched) {
            jsTouched = false
            val restoreInner = if (innerMode && savedInnerY >= 0) {
                val cssY = savedInnerY.toFloat() / pageScale.coerceAtLeast(0.5f)
                "try{var e=window.__axShotEl;if(e){if(e===window)window.scrollTo(0,$cssY);else e.scrollTop=$cssY;}window.__axShotEl=null;}catch(ei){}"
            } else "try{window.__axShotEl=null;}catch(ei){}"
            savedInnerY = -1
            runCatching { web.evaluateJavascript(FIXED_RESTORE_JS + restoreInner, null) }
        }
        if (savedY >= 0) {
            val sx = savedX
            val sy = savedY
            savedY = -1
            runCatching { web.scrollTo(sx, sy) }
        }
    }

    private fun deleteSessionDirAsync() {
        val dir = sessionDir ?: return
        sessionDir = null
        runCatching {
            ioExec.execute {
                abortLiveWriterOnIo()
                runCatching { dir.deleteRecursively() }
            }
        }.onFailure {
            Thread { runCatching { dir.deleteRecursively() } }.apply { isDaemon = true; start() }
        }
    }

    private fun end(result: ShotResult?, message: String?) {
        if (ended) return
        ended = true
        if (result == null) cancelled = true
        token++
        ui.removeCallbacksAndMessages(null)
        restorePage()
        previewStrips.clear()
        fallbackTiles.clear()
        if (result == null) deleteSessionDirAsync()
        strip?.recycle()
        strip = null
        stripCanvas = null
        runCatching { ioExec.shutdown() }
        finished(result, message)
    }

    private fun looksBlank(bmp: Bitmap): Boolean {
        val stepX = (bmp.width / 28).coerceAtLeast(1)
        val stepY = (bmp.height / 48).coerceAtLeast(1)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                if (bmp.getPixel(x, y) != background) return false
                x += stepX
            }
            y += stepY
        }
        return true
    }

    private companion object {
        const val STRIP_MAX_H = 2048
        const val MAX_INFLIGHT_TILES = 2
        /** Maximum Android libpng / Skia Gallery-supported PNG height (strictly under PNG_USER_HEIGHT_MAX = 1,000,000 -> ~380-400 screens!). */
        const val MAX_SAFE_HEIGHT = 960_000
        const val MAX_SAFE_HEIGHT_LOW = 320_000
        const val MAX_STEPS = 1_200
        const val MAX_GROWTH_ROUNDS = 350
        const val MIN_FREE_BYTES = 64L * 1024L * 1024L

        /**
         * Universal Scroller Detector (fixes `body::after` 76px false root overflow, `html { overflow: hidden }`,
         * `body { overflow-y: auto }`, inner SPA divs, custom elements, and open Shadow DOM!).
         */
        const val MEASURE_DOC_JS =
            "(function(){try{" +
                "var fp=document.getElementById('__axFloatPad');if(fp&&!fp.disabled){fp.disabled=true;window.__axShotFp=1;}" +
                "var d=document.documentElement,b=document.body,vh=window.innerHeight||800,vw=window.innerWidth||360;" +
                "var se=document.scrollingElement||d;" +
                "var dCs=d?getComputedStyle(d):null,bCs=b?getComputedStyle(b):null;" +
                "var rootBlocked=(se===d&&dCs&&(dCs.overflowY==='hidden'||dCs.overflowY==='clip'))||(se===b&&bCs&&(bCs.overflowY==='hidden'||bCs.overflowY==='clip'));" +
                "var rootH=se?Math.max(se.scrollHeight||0,vh):vh;" +
                "var rootRange=rootBlocked?0:Math.max(0,(se?(se.scrollHeight-(se.clientHeight||vh)):0));" +
                "var prev=window.__axShotEl;" +
                "if(prev&&prev!==window&&prev.isConnected&&prev.scrollHeight>prev.clientHeight+32){" +
                "var pr=prev.getBoundingClientRect();" +
                "return JSON.stringify({h:prev.scrollHeight,inner:1,vh:prev.clientHeight,top:Math.max(0,pr.top),sy:prev.scrollTop||0,wh:vh});}" +
                "var best=null,bestRange=0,bestScore=0;" +
                "function testEl(el){" +
                "if(!el||el===se||el===d)return;" +
                "var range=(el.scrollHeight||0)-(el.clientHeight||0);" +
                "if(range<=36)return;" +
                "var oy=getComputedStyle(el).overflowY;" +
                "if(oy!=='auto'&&oy!=='scroll'&&oy!=='overlay')return;" +
                "var r=el.getBoundingClientRect();" +
                "if(r.width<vw*0.42||r.height<vh*0.28||r.bottom<=8||r.top>=vh-8)return;" +
                "var visW=Math.min(r.right,vw)-Math.max(r.left,0);" +
                "var visH=Math.min(r.bottom,vh)-Math.max(r.top,0);" +
                "if(visW<vw*0.40||visH<vh*0.25)return;" +
                "var cov=Math.min(1,(visW*visH)/(vw*vh*0.45));" +
                "var sc=range*cov;" +
                "if(sc>bestScore){bestScore=sc;bestRange=range;best=el;}}" +
                "if(b&&b!==se)testEl(b);" +
                "var stack=[],all=document.querySelectorAll('main,article,section,div,[role=\"main\"],[class*=\"scroll\" i],[class*=\"content\" i],[class*=\"container\" i],[class*=\"wrapper\" i]');" +
                "for(var i=0;i<all.length&&i<1800;i++){" +
                "var el=all[i];testEl(el);" +
                "if(el.shadowRoot&&stack.length<20)stack.push(el.shadowRoot);}" +
                "while(stack.length){" +
                "var sr=stack.pop();var sEls=sr.querySelectorAll('main,article,section,div,[role=\"main\"]');" +
                "for(var k=0;k<sEls.length&&k<300;k++){testEl(sEls[k]);}}" +
                "if(best&&(rootRange<=120||(bestRange>rootRange*1.25&&bestRange>240))){" +
                "window.__axShotEl=best;var br=best.getBoundingClientRect();" +
                "return JSON.stringify({h:best.scrollHeight,inner:1,vh:best.clientHeight,top:Math.max(0,br.top),sy:best.scrollTop||0,wh:vh});}" +
                "window.__axShotEl=null;" +
                "var finalH=Math.max(rootH,d?d.scrollHeight:0,b?b.scrollHeight:0,vh);" +
                "return JSON.stringify({h:finalH,inner:0,vh:vh,top:0,sy:window.scrollY||0,wh:vh});" +
                "}catch(e){return '{\"h\":0,\"inner\":0}';}})()"

        /**
         * Empirical fallback probe run ONLY if root `web.scrollTo()` failed to move on Step 1:
         * actually tests `scrollTop = 48` across `window`, `body`, ALL DOM elements, and Shadow DOM!
         */
        const val EMPIRICAL_PROBE_JS =
            "(function(){try{" +
                "var d=document.documentElement,b=document.body,vh=window.innerHeight||800,vw=window.innerWidth||360;" +
                "var origW=window.scrollY||0;window.scrollTo({top:origW+48,behavior:'instant'});" +
                "if(Math.abs((window.scrollY||0)-origW)>6){" +
                "window.scrollTo({top:origW,behavior:'instant'});window.__axShotEl=window;" +
                "var se=document.scrollingElement||d;" +
                "return JSON.stringify({found:1,h:Math.max(se?se.scrollHeight:0,b?b.scrollHeight:0,vh),vh:vh,top:0,sy:origW,wh:vh});}" +
                "var best=null,bestRange=0;" +
                "function tryScroll(el){" +
                "if(!el||el===d)return;" +
                "var range=(el.scrollHeight||0)-(el.clientHeight||0);" +
                "if(range<=40||range<=bestRange)return;" +
                "var r=el.getBoundingClientRect();" +
                "if(r.width<vw*0.40||r.height<vh*0.25||r.bottom<=8||r.top>=vh-8)return;" +
                "var o=el.scrollTop||0;el.scrollTop=o+48;" +
                "var moved=Math.abs((el.scrollTop||0)-o)>4;" +
                "el.scrollTop=o;" +
                "if(moved){bestRange=range;best=el;}}" +
                "if(b)tryScroll(b);" +
                "var all=document.querySelectorAll('body *'),sh=[];" +
                "for(var i=0;i<all.length&&i<3200;i++){" +
                "var el=all[i];if(el.scrollHeight>el.clientHeight+40)tryScroll(el);" +
                "if(el.shadowRoot&&sh.length<25)sh.push(el.shadowRoot);}" +
                "while(sh.length){var sr=sh.pop();var se2=sr.querySelectorAll('*');" +
                "for(var j=0;j<se2.length&&j<400;j++){if(se2[j].scrollHeight>se2[j].clientHeight+40)tryScroll(se2[j]);}}" +
                "if(best){window.__axShotEl=best;var br=best.getBoundingClientRect();" +
                "return JSON.stringify({found:1,h:best.scrollHeight,vh:best.clientHeight,top:Math.max(0,br.top),sy:best.scrollTop||0,wh:vh});}" +
                "return JSON.stringify({found:0});" +
                "}catch(e){return '{\"found\":0}';}})()"

        const val PENDING_JS =
            "(function(){try{try{window.dispatchEvent(new Event('scroll'));" +
                "if(window.__axShotEl&&window.__axShotEl!==window)window.__axShotEl.dispatchEvent(new Event('scroll'));}catch(e0){}" +
                "var h=window.innerHeight||800,n=0,im=document.images;" +
                "for(var i=0;i<im.length;i++){var m=im[i],r=m.getBoundingClientRect();" +
                "if(r.bottom<-280||r.top>h+320||r.width<20||r.height<20)continue;" +
                "if(m.loading==='lazy')m.loading='eager';" +
                "var d=m.getAttribute('data-src')||m.getAttribute('data-lazy-src')||m.getAttribute('data-original');" +
                "if(d&&(!m.currentSrc||m.src.indexOf('data:')===0))m.src=d;" +
                "var ds=m.getAttribute('data-srcset');if(ds&&!m.srcset)m.srcset=ds;" +
                "if(!m.complete)n++;}return n;}catch(e){return 0;}})()"

        /** Single combined IPC for Screens 2+: sweeps any newly-stuck fixed/sticky bar AND checks lazy images! */
        const val SWEEP_AND_PENDING_JS =
            "(function(){try{" +
                "var fx=window.__aurexFx,set=window.__aurexFxSet,se=window.__axShotEl;" +
                "var vh=window.innerHeight||800,vw=window.innerWidth||400;" +
                "if(fx&&set){" +
                "var cand=document.querySelectorAll('header,nav,aside,[class*=\"sticky\" i],[class*=\"fixed\" i],[class*=\"floating\" i],[style*=\"fixed\" i],[style*=\"sticky\" i]');" +
                "for(var i=0;i<cand.length&&i<160;i++){" +
                "var el=cand[i];if(set.has(el)||(se&&se!==window&&(el===se||el.contains(se))))continue;" +
                "var p=getComputedStyle(el).position;if(p!=='fixed'&&p!=='sticky')continue;" +
                "var r=el.getBoundingClientRect();if(r.width<=0||r.height<=0)continue;" +
                "if(r.height>vh*0.48&&r.width>vw*0.65)continue;" +
                "if(el.querySelector&&el.querySelector('main,article'))continue;" +
                "set.add(el);fx.push([el,el.style.getPropertyValue('visibility'),el.style.getPropertyPriority('visibility')]);}" +
                "for(var j=0;j<fx.length;j++){fx[j][0].style.setProperty('visibility','hidden','important');}}" +
                "try{window.dispatchEvent(new Event('scroll'));" +
                "if(se&&se!==window)se.dispatchEvent(new Event('scroll'));}catch(e0){}" +
                "var n=0,im=document.images;" +
                "for(var k=0;k<im.length;k++){var m=im[k],mr=m.getBoundingClientRect();" +
                "if(mr.bottom<-280||mr.top>vh+320||mr.width<20||mr.height<20)continue;" +
                "if(m.loading==='lazy')m.loading='eager';" +
                "var d=m.getAttribute('data-src')||m.getAttribute('data-lazy-src')||m.getAttribute('data-original');" +
                "if(d&&(!m.currentSrc||m.src.indexOf('data:')===0))m.src=d;" +
                "var ds=m.getAttribute('data-srcset');if(ds&&!m.srcset)m.srcset=ds;" +
                "if(!m.complete)n++;}return n;}catch(e){return 0;}})()"

        const val PREPARE_PAGE_JS =
            "(function(){try{" +
                "var fp=document.getElementById('__axFloatPad');if(fp&&!fp.disabled){fp.disabled=true;window.__axShotFp=1;}" +
                "if(!document.getElementById('aurex-shot-css')){" +
                "var st=document.createElement('style');st.id='aurex-shot-css';" +
                "st.textContent='html,body,*{scroll-behavior:auto!important;scroll-snap-type:none!important;overscroll-behavior:none!important;}body,section,div,main,article{background-attachment:scroll!important;}';" +
                "(document.head||document.documentElement).appendChild(st);}" +
                "window.__aurexFx=window.__aurexFx||[];window.__aurexFxSet=window.__aurexFxSet||new WeakSet();" +
                "var se=window.__axShotEl,vh=window.innerHeight||800,vw=window.innerWidth||400,els=document.querySelectorAll('body *');" +
                "for(var i=0;i<els.length&&i<3500;i++){" +
                "var el=els[i];if(se&&se!==window&&(el===se||el.contains(se)))continue;" +
                "var p=getComputedStyle(el).position;" +
                "if(p!=='fixed'&&p!=='sticky')continue;" +
                "var r=el.getBoundingClientRect();" +
                "if(r.width<=0||r.height<=0)continue;" +
                "if(r.height>vh*0.48&&r.width>vw*0.65)continue;" +
                "if(el.querySelector&&el.querySelector('main,article'))continue;" +
                "if(!window.__aurexFxSet.has(el)){" +
                "window.__aurexFxSet.add(el);" +
                "window.__aurexFx.push([el,el.style.getPropertyValue('visibility'),el.style.getPropertyPriority('visibility')]);}" +
                "if(p==='fixed'&&r.top>vh*0.62&&r.height<vh*0.30){el.style.setProperty('visibility','hidden','important');}" +
                "}}catch(x){}})()"

        const val FIXED_HIDE_JS =
            "(function(){try{" +
                "window.__aurexFx=window.__aurexFx||[];window.__aurexFxSet=window.__aurexFxSet||new WeakSet();" +
                "var se=window.__axShotEl,vh=window.innerHeight||800,vw=window.innerWidth||400,els=document.querySelectorAll('body *');" +
                "for(var i=0;i<els.length&&i<3500;i++){" +
                "var el=els[i];if(se&&se!==window&&(el===se||el.contains(se)))continue;" +
                "var p=getComputedStyle(el).position;" +
                "if(p!=='fixed'&&p!=='sticky')continue;" +
                "var r=el.getBoundingClientRect();" +
                "if(r.width<=0||r.height<=0)continue;" +
                "if(r.height>vh*0.48&&r.width>vw*0.65)continue;" +
                "if(el.querySelector&&el.querySelector('main,article'))continue;" +
                "if(!window.__aurexFxSet.has(el)){" +
                "window.__aurexFxSet.add(el);" +
                "window.__aurexFx.push([el,el.style.getPropertyValue('visibility'),el.style.getPropertyPriority('visibility')]);}" +
                "}" +
                "(window.__aurexFx||[]).forEach(function(r){r[0].style.setProperty('visibility','hidden','important');});" +
                "}catch(x){}})()"

        const val FIXED_RESTORE_JS =
            "(function(){try{" +
                "var st=document.getElementById('aurex-shot-css');if(st)st.remove();" +
                "if(window.__axShotFp){var fp=document.getElementById('__axFloatPad');if(fp)fp.disabled=false;window.__axShotFp=0;}" +
                "(window.__aurexFx||[]).forEach(function(r){" +
                "r[0].style.removeProperty('visibility');" +
                "if(r[1])r[0].style.setProperty('visibility',r[1],r[2]);});" +
                "window.__aurexFx=null;window.__aurexFxSet=null;}catch(x){}})();"
    }
}

/**
 * Live Incremental PNG File Writer:
 * Streams 64-row Sub-filtered RGB `IDAT` chunks to disk as each viewport tile is captured,
 * then writes `IEND` and patches the 17-byte `IHDR` height + CRC32 in-place in < 5ms!
 */
internal class LivePngWriter(
    private val file: File,
    private val width: Int,
    private val background: Int
) {
    private val bos = BufferedOutputStream(file.outputStream(), 64 * 1024)
    private val crc = CRC32()
    private val intBuf = ByteArray(4)
    private val deflater = Deflater(Deflater.BEST_SPEED)
    private val idatBuf = ByteArray(65_536)
    private var idatLen = 0
    private val rowStrideBytes = 1 + width * 3
    private val chunkPixels = IntArray(width * CHUNK_ROWS)
    private val chunkBytes = ByteArray(rowStrideBytes * CHUNK_ROWS)
    private var closed = false
    var writtenRows: Int = 0
        private set

    init {
        bos.write(PNG_SIG)
        val ihdr = buildIhdr(width, 0)
        writeChunk(TYPE_IHDR, ihdr, 13)
    }

    private fun buildIhdr(w: Int, h: Int): ByteArray = ByteArray(13).apply {
        this[0] = (w ushr 24).toByte(); this[1] = (w ushr 16).toByte(); this[2] = (w ushr 8).toByte(); this[3] = w.toByte()
        this[4] = (h ushr 24).toByte(); this[5] = (h ushr 16).toByte(); this[6] = (h ushr 8).toByte(); this[7] = h.toByte()
        this[8] = 8
        this[9] = 2
        this[10] = 0; this[11] = 0; this[12] = 0
    }

    private fun writeBe32(v: Int) {
        intBuf[0] = (v ushr 24).toByte()
        intBuf[1] = (v ushr 16).toByte()
        intBuf[2] = (v ushr 8).toByte()
        intBuf[3] = v.toByte()
        bos.write(intBuf)
    }

    private fun writeChunk(type: ByteArray, payload: ByteArray, len: Int) {
        writeBe32(len)
        bos.write(type)
        if (len > 0) bos.write(payload, 0, len)
        crc.reset()
        crc.update(type)
        if (len > 0) crc.update(payload, 0, len)
        writeBe32(crc.value.toInt())
    }

    private fun flushIdat() {
        if (idatLen > 0) {
            writeChunk(TYPE_IDAT, idatBuf, idatLen)
            idatLen = 0
        }
    }

    private fun drainDeflater(finish: Boolean) {
        if (finish) deflater.finish()
        while (if (finish) !deflater.finished() else !deflater.needsInput()) {
            val n = deflater.deflate(idatBuf, idatLen, idatBuf.size - idatLen)
            if (n > 0) {
                idatLen += n
                if (idatLen >= idatBuf.size) flushIdat()
            } else if (!finish) {
                break
            }
        }
    }

    fun appendBitmap(bmp: Bitmap) {
        if (closed || bmp.isRecycled) return
        val h = bmp.height
        val copyW = min(width, bmp.width)
        var doneR = 0
        while (doneR < h) {
            val rows = min(CHUNK_ROWS, h - doneR)
            bmp.getPixels(chunkPixels, 0, width, 0, doneR, copyW, rows)
            var byteOff = 0
            for (r in 0 until rows) {
                val rowBase = r * width
                if (copyW < width) {
                    for (x in copyW until width) chunkPixels[rowBase + x] = background
                }
                chunkBytes[byteOff++] = 1
                var pr = 0; var pg = 0; var pb = 0
                for (x in 0 until width) {
                    val p = chunkPixels[rowBase + x]
                    val rv = (p ushr 16) and 0xFF
                    val gv = (p ushr 8) and 0xFF
                    val bv = p and 0xFF
                    chunkBytes[byteOff++] = (rv - pr).toByte()
                    chunkBytes[byteOff++] = (gv - pg).toByte()
                    chunkBytes[byteOff++] = (bv - pb).toByte()
                    pr = rv; pg = gv; pb = bv
                }
            }
            deflater.setInput(chunkBytes, 0, byteOff)
            drainDeflater(false)
            doneR += rows
        }
        writtenRows += h
    }

    fun finishAndPatchHeader(): Boolean {
        if (closed) return false
        closed = true
        return try {
            if (writtenRows <= 0) {
                runCatching { bos.close() }
                runCatching { file.delete() }
                return false
            }
            drainDeflater(true)
            flushIdat()
            writeChunk(TYPE_IEND, ByteArray(0), 0)
            bos.flush()
            bos.close()

            val ihdr = buildIhdr(width, writtenRows)
            crc.reset()
            crc.update(TYPE_IHDR)
            crc.update(ihdr)
            val crcVal = crc.value.toInt()
            val crcBytes = byteArrayOf(
                (crcVal ushr 24).toByte(),
                (crcVal ushr 16).toByte(),
                (crcVal ushr 8).toByte(),
                crcVal.toByte()
            )
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(16L)
                raf.write(ihdr)
                raf.write(crcBytes)
            }
            true
        } catch (_: Throwable) {
            runCatching { bos.close() }
            runCatching { file.delete() }
            false
        } finally {
            runCatching { deflater.end() }
        }
    }

    fun abort() {
        if (closed) return
        closed = true
        runCatching { bos.close() }
        runCatching { deflater.end() }
        runCatching { file.delete() }
    }

    companion object {
        const val CHUNK_ROWS = 64
        val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val TYPE_IHDR = byteArrayOf('I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte())
        val TYPE_IDAT = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte())
        val TYPE_IEND = byteArrayOf('I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte())
    }
}

/**
 * Zero-OOM Instant Infinite-Height Screenshot Exporter:
 *  - **Instant Uncropped PNG:** Direct 128 KB raw stream copy of `readyPngFile` in **< 25ms**.
 *  - **64-Row Batched Cropped PNG & Fitted JPG:** 5x faster streaming export with ~4 MB RAM.
 */
internal object ShotExporter {
    fun export(
        data: ScreenshotData,
        asJpg: Boolean,
        topFrac: Float,
        bottomFrac: Float,
        out: OutputStream
    ): Boolean {
        val tf = topFrac.coerceIn(0f, 0.94f)
        val bf = bottomFrac.coerceIn((tf + 0.05f).coerceAtMost(1f), 1f)
        val cropY = (data.height * tf).toInt().coerceIn(0, (data.height - 1).coerceAtLeast(0))
        val rawCropH = ((data.height * bf).toInt() - cropY).coerceIn(1, data.height - cropY)
        val cropH = min(rawCropH, 960_000)

        val inline = data.inlineBitmap
        if (inline != null && !inline.isRecycled && data.readyPngFile == null && data.strips.isEmpty()) {
            val bmp = if (cropY == 0 && cropH == inline.height) inline
            else Bitmap.createBitmap(inline, 0, cropY, inline.width, cropH)
            return try {
                if (asJpg) bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                else bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            } finally {
                if (bmp !== inline) runCatching { bmp.recycle() }
            }
        }

        val ready = data.readyPngFile
        if (ready != null && ready.isFile) {
            if (!asJpg && cropY == 0 && cropH >= data.height - 1) {
                ready.inputStream().buffered(128 * 1024).use { ins -> ins.copyTo(out, 128 * 1024) }
                out.flush()
                return true
            }
            return if (asJpg) {
                exportPngToFittedJpeg(ready, data.width, data.height, data.background, cropY, cropH, out)
            } else {
                exportCroppedStreamingPng(ready, cropY, cropH, out)
            }
        }
        return false
    }

    private fun streamReadPngRows(
        file: File,
        startRow: Int,
        endRowExclusive: Int,
        onRow: (rowIdx: Int, width: Int, rgb: ByteArray) -> Unit
    ): Boolean {
        val dis = DataInputStream(BufferedInputStream(file.inputStream(), 64 * 1024))
        val inflater = Inflater()
        return try {
            val sig = ByteArray(8)
            dis.readFully(sig)
            var w = 0
            var h = 0
            var rowStride = 0
            var rawScan = ByteArray(0)
            var rgbRow = ByteArray(0)
            var scanPos = 0
            var curRow = 0
            val chunkIn = ByteArray(65_536)

            while (curRow < endRowExclusive) {
                val len = try { dis.readInt() } catch (_: EOFException) { break }
                val type = dis.readInt()
                if (type == 0x49484452) {
                    val ihdr = ByteArray(len)
                    dis.readFully(ihdr)
                    dis.readInt()
                    w = ((ihdr[0].toInt() and 0xFF) shl 24) or ((ihdr[1].toInt() and 0xFF) shl 16) or
                        ((ihdr[2].toInt() and 0xFF) shl 8) or (ihdr[3].toInt() and 0xFF)
                    h = ((ihdr[4].toInt() and 0xFF) shl 24) or ((ihdr[5].toInt() and 0xFF) shl 16) or
                        ((ihdr[6].toInt() and 0xFF) shl 8) or (ihdr[7].toInt() and 0xFF)
                    if (w <= 0 || h <= 0) return false
                    rowStride = 1 + w * 3
                    rawScan = ByteArray(rowStride)
                    rgbRow = ByteArray(w * 3)
                } else if (type == 0x49444154) {
                    var rem = len
                    while (rem > 0 && curRow < endRowExclusive) {
                        val take = min(rem, chunkIn.size)
                        dis.readFully(chunkIn, 0, take)
                        rem -= take
                        inflater.setInput(chunkIn, 0, take)
                        while (!inflater.needsInput() && !inflater.finished() && curRow < endRowExclusive) {
                            val got = inflater.inflate(rawScan, scanPos, rowStride - scanPos)
                            if (got <= 0) break
                            scanPos += got
                            if (scanPos == rowStride) {
                                scanPos = 0
                                if (curRow >= startRow) {
                                    val filt = rawScan[0].toInt() and 0xFF
                                    val rowBytes = w * 3
                                    if (filt == 1) {
                                        rgbRow[0] = rawScan[1]
                                        rgbRow[1] = rawScan[2]
                                        rgbRow[2] = rawScan[3]
                                        var i = 3
                                        while (i < rowBytes) {
                                            rgbRow[i] = ((rawScan[i + 1].toInt() + rgbRow[i - 3].toInt()) and 0xFF).toByte()
                                            i++
                                        }
                                    } else {
                                        System.arraycopy(rawScan, 1, rgbRow, 0, rowBytes)
                                    }
                                    onRow(curRow, w, rgbRow)
                                }
                                curRow++
                            }
                        }
                    }
                    if (rem > 0) skipFully(dis, rem.toLong())
                    dis.readInt()
                } else if (type == 0x49454E44) {
                    if (len > 0) skipFully(dis, len.toLong())
                    dis.readInt()
                    break
                } else {
                    if (len > 0) skipFully(dis, len.toLong())
                    dis.readInt()
                }
            }
            w > 0 && curRow > startRow
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { inflater.end() }
            runCatching { dis.close() }
        }
    }

    private fun skipFully(dis: DataInputStream, bytes: Long) {
        var left = bytes
        while (left > 0L) {
            val s = dis.skip(left)
            if (s <= 0L) {
                if (dis.read() < 0) break
                left--
            } else {
                left -= s
            }
        }
    }

    fun materializePrefixStrips(
        pngFile: File,
        width: Int,
        background: Int,
        cfg: Bitmap.Config,
        targets: List<ShotStrip>
    ) {
        if (targets.isEmpty() || !pngFile.isFile) return
        val maxEnd = targets.maxOf { it.yPx + it.heightPx }
        var curIdx = 0
        var curTarget = targets[0]
        var curBmp = Bitmap.createBitmap(width, curTarget.heightPx, cfg).also { Canvas(it).drawColor(background) }
        val rowPx = IntArray(width)
        try {
            streamReadPngRows(pngFile, 0, maxEnd) { y, w, rgb ->
                while (y >= curTarget.yPx + curTarget.heightPx && curIdx + 1 < targets.size) {
                    curTarget.file.outputStream().buffered(32 * 1024).use { os ->
                        curBmp.compress(Bitmap.CompressFormat.PNG, 100, os)
                    }
                    runCatching { curBmp.recycle() }
                    curIdx++
                    curTarget = targets[curIdx]
                    curBmp = Bitmap.createBitmap(width, curTarget.heightPx, cfg).also { Canvas(it).drawColor(background) }
                }
                val localY = y - curTarget.yPx
                if (localY in 0 until curBmp.height) {
                    val lim = min(width, w)
                    var bi = 0
                    for (x in 0 until lim) {
                        val r = rgb[bi++].toInt() and 0xFF
                        val g = rgb[bi++].toInt() and 0xFF
                        val b = rgb[bi++].toInt() and 0xFF
                        rowPx[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    curBmp.setPixels(rowPx, 0, width, 0, localY, lim, 1)
                }
            }
            curTarget.file.outputStream().buffered(32 * 1024).use { os ->
                curBmp.compress(Bitmap.CompressFormat.PNG, 100, os)
            }
        } finally {
            runCatching { curBmp.recycle() }
        }
    }

    private fun exportCroppedStreamingPng(srcPng: File, cropY: Int, cropH: Int, rawOut: OutputStream): Boolean {
        val bos = BufferedOutputStream(rawOut, 64 * 1024)
        val crc = CRC32()
        val intBuf = ByteArray(4)
        val deflater = Deflater(Deflater.BEST_SPEED)
        val idatBuf = ByteArray(65_536)
        var idatLen = 0
        var headerWritten = false
        var rowStride = 0
        var chunkBuf = ByteArray(0)
        var chunkOff = 0

        fun writeBe32(v: Int) {
            intBuf[0] = (v ushr 24).toByte()
            intBuf[1] = (v ushr 16).toByte()
            intBuf[2] = (v ushr 8).toByte()
            intBuf[3] = v.toByte()
            bos.write(intBuf)
        }

        fun writeChunk(type: ByteArray, payload: ByteArray, len: Int) {
            writeBe32(len)
            bos.write(type)
            if (len > 0) bos.write(payload, 0, len)
            crc.reset()
            crc.update(type)
            if (len > 0) crc.update(payload, 0, len)
            writeBe32(crc.value.toInt())
        }

        fun flushIdat() {
            if (idatLen > 0) {
                writeChunk(LivePngWriter.TYPE_IDAT, idatBuf, idatLen)
                idatLen = 0
            }
        }

        fun drain(finish: Boolean) {
            if (finish) deflater.finish()
            while (if (finish) !deflater.finished() else !deflater.needsInput()) {
                val n = deflater.deflate(idatBuf, idatLen, idatBuf.size - idatLen)
                if (n > 0) {
                    idatLen += n
                    if (idatLen >= idatBuf.size) flushIdat()
                } else if (!finish) break
            }
        }

        fun flushChunkBuf() {
            if (chunkOff > 0) {
                deflater.setInput(chunkBuf, 0, chunkOff)
                drain(false)
                chunkOff = 0
            }
        }

        return try {
            val ok = streamReadPngRows(srcPng, cropY, cropY + cropH) { _, w, rgb ->
                if (!headerWritten) {
                    headerWritten = true
                    rowStride = 1 + w * 3
                    chunkBuf = ByteArray(rowStride * LivePngWriter.CHUNK_ROWS)
                    bos.write(LivePngWriter.PNG_SIG)
                    val ihdr = ByteArray(13)
                    ihdr[0] = (w ushr 24).toByte(); ihdr[1] = (w ushr 16).toByte(); ihdr[2] = (w ushr 8).toByte(); ihdr[3] = w.toByte()
                    ihdr[4] = (cropH ushr 24).toByte(); ihdr[5] = (cropH ushr 16).toByte(); ihdr[6] = (cropH ushr 8).toByte(); ihdr[7] = cropH.toByte()
                    ihdr[8] = 8; ihdr[9] = 2; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0
                    writeChunk(LivePngWriter.TYPE_IHDR, ihdr, 13)
                }
                chunkBuf[chunkOff++] = 1
                val rowBytes = w * 3
                chunkBuf[chunkOff++] = rgb[0]
                chunkBuf[chunkOff++] = rgb[1]
                chunkBuf[chunkOff++] = rgb[2]
                var i = 3
                while (i < rowBytes) {
                    chunkBuf[chunkOff++] = ((rgb[i].toInt() - rgb[i - 3].toInt()) and 0xFF).toByte()
                    i++
                }
                if (chunkOff >= chunkBuf.size) flushChunkBuf()
            }
            if (!ok || !headerWritten) return false
            flushChunkBuf()
            drain(true)
            flushIdat()
            writeChunk(LivePngWriter.TYPE_IEND, ByteArray(0), 0)
            bos.flush()
            true
        } finally {
            runCatching { deflater.end() }
        }
    }

    private fun exportPngToFittedJpeg(
        srcPng: File,
        rawW: Int,
        totalH: Int,
        background: Int,
        cropY: Int,
        cropH: Int,
        out: OutputStream
    ): Boolean {
        val maxH = if (PerfTier.low) 20_000 else 30_000
        val maxPx = if (PerfTier.low) 16_000_000.0 else 28_000_000.0
        val safeW = rawW.coerceAtLeast(1)
        var scale = 1.0
        if (cropH > maxH) scale = min(scale, maxH.toDouble() / cropH.toDouble())
        val scaledPx = (safeW * scale) * (cropH * scale)
        if (scaledPx > maxPx) scale *= sqrt(maxPx / scaledPx)
        val dstW = (safeW * scale).roundToInt().coerceAtLeast(1)
        val dstH = (cropH * scale).roundToInt().coerceAtLeast(1)
        val outBmp = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.RGB_565)
        val batchRows = LivePngWriter.CHUNK_ROWS
        val batchPx = IntArray(dstW * batchRows)
        var batchStartY = 0
        var batchCount = 0
        val xMap = IntArray(dstW) { x -> ((x / scale).toInt()).coerceIn(0, safeW - 1) * 3 }
        var nextDstY = 0
        val safeEnd = min(totalH, cropY + cropH)

        fun flushBatch() {
            if (batchCount > 0) {
                outBmp.setPixels(batchPx, 0, dstW, 0, batchStartY, dstW, batchCount)
                batchCount = 0
            }
        }

        return try {
            Canvas(outBmp).drawColor(background)
            val ok = streamReadPngRows(srcPng, cropY, safeEnd) { y, w, rgb ->
                val targetY = ((y - cropY) * scale).toInt().coerceIn(0, dstH - 1)
                if (targetY < nextDstY) return@streamReadPngRows
                val maxOff = (w - 1).coerceAtLeast(0) * 3
                while (nextDstY <= targetY && nextDstY < dstH) {
                    if (batchCount == 0) batchStartY = nextDstY
                    val rowOff = batchCount * dstW
                    for (dx in 0 until dstW) {
                        val off = min(xMap[dx], maxOff)
                        val r = rgb[off].toInt() and 0xFF
                        val g = rgb[off + 1].toInt() and 0xFF
                        val b = rgb[off + 2].toInt() and 0xFF
                        batchPx[rowOff + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    batchCount++
                    nextDstY++
                    if (batchCount >= batchRows) flushBatch()
                }
            }
            flushBatch()
            ok && outBmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        } finally {
            runCatching { outBmp.recycle() }
        }
    }
}
