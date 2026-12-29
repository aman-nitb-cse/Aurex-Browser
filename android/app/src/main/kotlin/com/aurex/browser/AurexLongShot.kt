package com.aurex.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

class AurexLongShot(
    private val ctx: Context,
    private val webView: WebView,
    private val onProgress: (pages: Int, maxPages: Int, coverage: Double) -> Unit,
    private val onDone: (Map<String, Any>) -> Unit,
    private val onModeChanged: (manual: Boolean) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val finished = AtomicBoolean(false)
    private var engine: LongShot? = null
    private var maxPagesLimit: Int = 35

    fun start(fullPage: Boolean, maxPagesLimit: Int = 35, bgColor: Int = Color.WHITE) {
        this.maxPagesLimit = maxPagesLimit.coerceIn(1, 50)
        val liveUrl = runCatching { webView.url }.getOrNull().orEmpty()
        val noJs = AurexAdBlocker.isHandsOffHost(runCatching { Uri.parse(liveUrl).host }.getOrNull())
        val shot = LongShot(
            web = webView,
            background = bgColor,
            singleScreenOnly = !fullPage,
            noJsMode = noJs,
            onProgressUpdate = { screens, coverage ->
                val cur = ceil(screens.toDouble()).toInt().coerceAtLeast(1)
                val cov = coverage.toDouble().coerceIn(0.0, 1.0)
                mainHandler.post { onProgress(cur, this.maxPagesLimit, cov) }
                if (fullPage && screens >= this.maxPagesLimit.toFloat()) mainHandler.post { engine?.done() }
            },
            onModeChanged = { manual ->
                mainHandler.post { onModeChanged(manual) }
            },
            finished = { res, errMsg -> handleResult(res, errMsg) }
        )
        engine = shot
        onProgress(0, this.maxPagesLimit, 0.0)
        shot.start()
    }

    fun setManualMode(manual: Boolean) {
        mainHandler.post {
            if (manual) engine?.takeControl() else engine?.resumeAuto()
        }
    }

    fun onTouch(action: Int) {
        engine?.onTouch(action)
    }

    fun stopEarlyAndFinish() {
        mainHandler.post { engine?.done() }
    }

    fun cancel() {
        if (finished.compareAndSet(false, true)) {
            val e = engine
            engine = null
            mainHandler.post { e?.cancel() }
        }
    }

    private fun deliverDone(map: Map<String, Any>) {
        if (!finished.compareAndSet(false, true)) return
        engine = null
        mainHandler.post { onDone(map) }
    }

    private fun pruneOldShots(dir: File) {
        val list = dir.listFiles() ?: return
        if (list.size <= 10) return
        list.sortBy { it.lastModified() }
        for (i in 0 until (list.size - 10)) runCatching { list[i].delete() }
    }

    private fun stripPathsFrom(res: ShotResult): List<String> {
        return res.strips
            .filter { it.file.isFile && it.file.length() > 64L }
            .map { it.file.absolutePath }
    }

    private fun handleResult(res: ShotResult?, errMsg: String?) {
        if (res == null) {
            deliverDone(mapOf("ok" to false, "error" to (errMsg ?: "Screenshot cancelled")))
            return
        }
        val pages = ceil(res.screens.toDouble()).toInt().coerceAtLeast(1)
        val stripPaths = stripPathsFrom(res)
        val limitNote = res.limitNote.orEmpty()
        val ready = res.readyPngFile
        if (ready != null && ready.isFile && ready.length() > 256L) {
            val out = mutableMapOf<String, Any>(
                "ok" to true,
                "path" to ready.absolutePath,
                "width" to res.width,
                "height" to res.height,
                "pages" to pages,
                "strips" to stripPaths
            )
            if (limitNote.isNotEmpty()) out["limitNote"] = limitNote
            deliverDone(out)
            return
        }
        Thread({
            try {
                val dir = File(ctx.cacheDir, "shots").apply { mkdirs() }
                val outFile = File(dir, "aurex_shot_${System.currentTimeMillis()}.png")
                val inline = res.inlineBitmap
                if (inline != null && !inline.isRecycled) {
                    FileOutputStream(outFile).use { fos -> inline.compress(Bitmap.CompressFormat.PNG, 92, fos) }
                    runCatching { inline.recycle() }
                    pruneOldShots(dir)
                    val out = mutableMapOf<String, Any>(
                        "ok" to true,
                        "path" to outFile.absolutePath,
                        "width" to res.width,
                        "height" to res.height,
                        "pages" to pages,
                        "strips" to stripPaths
                    )
                    if (limitNote.isNotEmpty()) out["limitNote"] = limitNote
                    deliverDone(out)
                } else {
                    val data = ScreenshotData(
                        width = res.width, height = res.height, fullPage = true, title = "Aurex Screenshot",
                        screens = res.screens, background = res.background, sessionDir = res.sessionDir,
                        strips = res.strips, inlineBitmap = res.inlineBitmap, readyPngFile = res.readyPngFile
                    )
                    val ok = FileOutputStream(outFile).use { fos -> ShotExporter.export(data, asJpg = false, topFrac = 0f, bottomFrac = 1f, out = fos) }
                    if (ok && outFile.isFile && outFile.length() > 0L) {
                        pruneOldShots(dir)
                        val out = mutableMapOf<String, Any>(
                            "ok" to true,
                            "path" to outFile.absolutePath,
                            "width" to res.width,
                            "height" to res.height,
                            "pages" to pages,
                            "strips" to stripPaths
                        )
                        if (limitNote.isNotEmpty()) out["limitNote"] = limitNote
                        deliverDone(out)
                    } else {
                        deliverDone(mapOf("ok" to false, "error" to "Screenshot export failed"))
                    }
                }
            } catch (e: Throwable) {
                deliverDone(mapOf("ok" to false, "error" to (e.message ?: "Screenshot failed")))
            }
        }, "aurex-shot-save").apply { isDaemon = true; start() }
    }
}
