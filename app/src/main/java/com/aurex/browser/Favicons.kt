package com.aurex.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal enum class FaviconKind {
    /** Opaque branded/gradient app icon (e.g. Instagram, Spotify, Netflix) -> full-bleed squircle, zero margin. */
    FULL_BLEED,
    /** Transparent glyph/logo with adaptive `darkBitmap` & `lightBitmap` variants -> frosted glass squircle. */
    ADAPTIVE_GLYPH
}

internal data class FaviconEntry(
    val lightBitmap: Bitmap,
    val darkBitmap: Bitmap,
    val kind: FaviconKind
) {
    fun bitmapFor(dark: Boolean): Bitmap = if (dark) darkBitmap else lightBitmap
}

/**
 * Dual-Theme Pixel-Aware High-Resolution Website Icon Engine:
 *  - Three-tier cache: memory LruCache -> `cacheDir/favicons_v6/` disk cache -> multi-source network waterfall.
 *  - Strips baked-in solid white outer backgrounds via border flood-fill + anti-aliased edge feathering.
 *  - Uses true RGB chroma (`max - min`) so cool-charcoal monochrome icons like GitHub (`#24292F`) and
 *    white-pocketed monochrome icons like ChatGPT never turn invisible or solid white clouds.
 *  - Generates dedicated `darkBitmap` (crisp luminous white/bright strokes on dark frosted glass) and
 *    `lightBitmap` (crisp deep ink strokes on light frosted glass) while preserving brand colors untouched.
 */
object Favicons {
    private const val FAIL_TTL_MS = 120_000L

    private fun maxIconPx(): Int = when (PerfTier.tier) {
        PerfTier.TIER_LOW -> 96
        PerfTier.TIER_BALANCED -> 128
        else -> 192
    }

    var version by mutableIntStateOf(0)
        private set

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val saveExec = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
        Thread(r, "aurex-favicon-io").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }
    private val memory = LruCache<String, FaviconEntry>(180)
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<FaviconEntry?>>()

    private val client by lazy {
        AurexHttp.shared.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private fun key(host: String): String =
        host.lowercase().removePrefix("www.").substringBefore(':').trim('.', ' ')

    private fun cacheDirOf(ctx: Context): File =
        File(ctx.applicationContext.cacheDir, "favicons_v6").apply { if (!exists()) mkdirs() }

    private fun diskFile(ctx: Context, h: String): File =
        File(cacheDirOf(ctx), "ic_${h.hashCode().toUInt().toString(16)}.png")

    private fun maxEntries(): Int = when (PerfTier.tier) {
        PerfTier.TIER_LOW -> 48
        PerfTier.TIER_BALANCED -> 100
        else -> 180
    }

    private fun putMemory(h: String, entry: FaviconEntry) {
        memory.put(h, entry)
        val cap = maxEntries()
        if (memory.size() > cap) memory.trimToSize(cap)
    }

    private fun bumpVersion() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            version++
        } else {
            mainHandler.post { version++ }
        }
    }

    fun trim(aggressive: Boolean = false) {
        if (aggressive) {
            memory.evictAll()
            failedAt.clear()
        } else {
            memory.trimToSize(maxEntries() / 2)
        }
    }

    /** Removes obsolete icon cache folders from earlier versions cleanly on a background thread. */
    fun cleanLegacyCaches(context: Context) {
        val base = context.applicationContext.cacheDir
        for (old in arrayOf("favicons_v2", "favicons_v3", "favicons_v4", "favicons_v5")) {
            val dir = File(base, old)
            if (dir.exists()) runCatching { dir.deleteRecursively() }
        }
    }

    internal fun cachedEntry(host: String): FaviconEntry? {
        val h = key(host)
        if (h.isBlank()) return null
        return memory.get(h)?.takeIf { !it.lightBitmap.isRecycled && !it.darkBitmap.isRecycled }
    }

    fun cached(host: String): Bitmap? = cachedEntry(host)?.lightBitmap

    internal fun classifyExisting(bmp: Bitmap): FaviconEntry = processBitmap(bmp)

    private fun isNearWhiteOpaque(px: Int): Boolean {
        val a = Color.alpha(px)
        if (a < 230) return false
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        return r >= 236 && g >= 236 && b >= 236
    }

    /**
     * Full pixel pipeline:
     *  1. Strip connected solid-white outer matte (with anti-aliased edge feathering).
     *  2. Trim excess outer transparent margin.
     *  3. Build optimal `lightBitmap` & `darkBitmap` with guaranteed high visibility on both themes!
     */
    private fun processBitmap(src: Bitmap): FaviconEntry {
        val w0 = src.width
        val h0 = src.height
        if (w0 < 8 || h0 < 8 || src.isRecycled) return FaviconEntry(src, src, FaviconKind.ADAPTIVE_GLYPH)

        val noMatte = stripOuterWhiteMatteIfNeeded(src)
        val trimmed = trimTransparentBounds(noMatte)
        val entry = buildAdaptiveEntry(trimmed)
        if (noMatte !== src && noMatte !== trimmed && noMatte !== entry.lightBitmap && noMatte !== entry.darkBitmap) {
            runCatching { noMatte.recycle() }
        }
        if (trimmed !== src && trimmed !== entry.lightBitmap && trimmed !== entry.darkBitmap) {
            runCatching { trimmed.recycle() }
        }
        return entry
    }

    private fun stripOuterWhiteMatteIfNeeded(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val total = w * h
        if (total <= 0 || total > 256 * 256) return src
        val px = IntArray(total)
        src.getPixels(px, 0, w, 0, 0, w, h)

        var borderCount = 0
        var whiteBorder = 0
        for (x in 0 until w) {
            borderCount += 2
            if (isNearWhiteOpaque(px[x])) whiteBorder++
            if (isNearWhiteOpaque(px[(h - 1) * w + x])) whiteBorder++
        }
        for (y in 1 until h - 1) {
            borderCount += 2
            if (isNearWhiteOpaque(px[y * w])) whiteBorder++
            if (isNearWhiteOpaque(px[y * w + (w - 1)])) whiteBorder++
        }
        if (borderCount == 0 || whiteBorder * 100 / borderCount < 80) return src

        var nonWhiteInside = 0
        val step = maxOf(1, minOf(w, h) / 24)
        var y = step
        while (y < h - step) {
            var x = step
            while (x < w - step) {
                val p = px[y * w + x]
                if (Color.alpha(p) > 40 && !isNearWhiteOpaque(p)) nonWhiteInside++
                x += step
            }
            y += step
        }
        if (nonWhiteInside < 6) return src

        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var head = 0
        var tail = 0
        fun enqueue(idx: Int) {
            if (!visited[idx] && isNearWhiteOpaque(px[idx])) {
                visited[idx] = true
                queue[tail++] = idx
            }
        }
        for (x in 0 until w) {
            enqueue(x)
            enqueue((h - 1) * w + x)
        }
        for (row in 1 until h - 1) {
            enqueue(row * w)
            enqueue(row * w + (w - 1))
        }
        while (head < tail) {
            val idx = queue[head++]
            val cx = idx % w
            val cy = idx / w
            if (cx > 0) enqueue(idx - 1)
            if (cx + 1 < w) enqueue(idx + 1)
            if (cy > 0) enqueue(idx - w)
            if (cy + 1 < h) enqueue(idx + w)
        }
        if (tail < borderCount) return src

        for (i in 0 until tail) px[queue[i]] = 0

        // Softly feather 1-px anti-aliased light fringe adjacent to the stripped background
        for (i in 0 until total) {
            if (visited[i]) continue
            val p = px[i]
            val a = Color.alpha(p)
            if (a < 200) continue
            val cx = i % w
            val cy = i / w
            val touchesBg = (cx > 0 && visited[i - 1]) ||
                (cx + 1 < w && visited[i + 1]) ||
                (cy > 0 && visited[i - w]) ||
                (cy + 1 < h && visited[i + w])
            if (touchesBg) {
                val r = Color.red(p)
                val g = Color.green(p)
                val b = Color.blue(p)
                val minC = minOf(r, g, b)
                val maxC = maxOf(r, g, b)
                if (minC >= 180 && (maxC - minC) <= 32) {
                    val newA = ((255 - minC) * 3).coerceIn(0, 255)
                    px[i] = Color.argb(newA, r, g, b)
                }
            }
        }
        return runCatching {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(px, 0, w, 0, 0, w, h)
            }
        }.getOrDefault(src)
    }

    private fun trimTransparentBounds(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val total = w * h
        if (total <= 0 || total > 256 * 256) return src
        val px = IntArray(total)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                if (Color.alpha(px[rowOff + x]) >= 18) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX <= minX || maxY <= minY) return src
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        if (bw >= (w * 0.94f).toInt() && bh >= (h * 0.94f).toInt()) return src
        return runCatching { Bitmap.createBitmap(src, minX, minY, bw, bh) }.getOrDefault(src)
    }

    /**
     * Analyzes true RGB chroma & luminance to:
     *  - Keep vivid full-bleed square app icons (Instagram, Spotify, Netflix) 100% untouched & full-bleed.
     *  - Re-ink monochrome logos (GitHub `#24292F`, ChatGPT `#000` with trapped white holes, X, Apple, Notion)
     *    into crisp luminous white for Dark Mode and crisp deep graphite for Light Mode, knocking out any
     *    trapped white background pockets so logos NEVER turn into solid white blobs!
     *  - Brighten dark-neutral text/ink inside mixed colorful logos (e.g. Amazon) ONLY in Dark Mode while
     *    keeping brand colors 100% vibrant.
     */
    private fun buildAdaptiveEntry(bmp: Bitmap): FaviconEntry {
        val w = bmp.width
        val h = bmp.height
        val total = w * h
        if (w < 8 || h < 8 || total > 256 * 256) return FaviconEntry(bmp, bmp, FaviconKind.ADAPTIVE_GLYPH)
        val px = IntArray(total)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val ratio = w.toFloat() / h.toFloat()

        // Full-bleed edge probes
        val midPts = arrayOf(
            (w / 2) to 1.coerceAtMost(h - 1),
            (w / 2) to (h - 2).coerceAtLeast(0),
            1.coerceAtMost(w - 1) to (h / 2),
            (w - 2).coerceAtLeast(0) to (h / 2)
        )
        var opaqueMids = 0
        for ((mx, my) in midPts) if (Color.alpha(px[my * w + mx]) >= 230) opaqueMids++
        val inX = (w * 0.16f).toInt().coerceIn(1, (w - 2).coerceAtLeast(1))
        val inY = (h * 0.16f).toInt().coerceIn(1, (h - 2).coerceAtLeast(1))
        val cornerPts = arrayOf(
            inX to inY, (w - 1 - inX) to inY,
            inX to (h - 1 - inY), (w - 1 - inX) to (h - 1 - inY)
        )
        var opaqueInsetCorners = 0
        for ((cx, cy) in cornerPts) if (Color.alpha(px[cy * w + cx]) >= 230) opaqueInsetCorners++

        // Compute true RGB chroma (immune to dark-grey HSV saturation inflation like GitHub #24292F!)
        var opaqueCnt = 0
        var coloredCnt = 0
        var darkInkCnt = 0
        var lightInkCnt = 0
        for (i in 0 until total) {
            val p = px[i]
            val a = Color.alpha(p)
            if (a < 32) continue
            opaqueCnt++
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            val chroma = maxOf(r, g, b) - minOf(r, g, b)
            val lum = (77 * r + 150 * g + 29 * b) shr 8
            if (chroma >= 28) coloredCnt++
            else {
                if (lum < 110) darkInkCnt++
                else if (lum > 185) lightInkCnt++
            }
        }
        if (opaqueCnt == 0) return FaviconEntry(bmp, bmp, FaviconKind.ADAPTIVE_GLYPH)

        val coverage = opaqueCnt.toFloat() / total.toFloat()
        val coloredFrac = coloredCnt.toFloat() / opaqueCnt.toFloat()
        val darkFrac = darkInkCnt.toFloat() / opaqueCnt.toFloat()
        val lightFrac = lightInkCnt.toFloat() / opaqueCnt.toFloat()

        // 1. Full-bleed colorful/branded square app icon (Instagram, Spotify, Netflix, etc.)
        if (ratio in 0.86f..1.16f && opaqueMids == 4 && opaqueInsetCorners == 4 && coverage >= 0.85f && coloredFrac >= 0.16f) {
            return FaviconEntry(bmp, bmp, FaviconKind.FULL_BLEED)
        }

        // 2. Monochrome / achromatic logo (GitHub #24292F, ChatGPT #000 + trapped white pockets, Apple, X, Notion, Wikipedia)
        if (coloredFrac < 0.08f) {
            // Determine whether the glyph itself is dark-on-light (has trapped white pockets!) or solid dark/light cutout
            val hasBothDarkAndWhite = darkFrac >= 0.12f && lightFrac >= 0.12f
            val darkOut = IntArray(total)
            val lightOut = IntArray(total)
            for (i in 0 until total) {
                val p = px[i]
                val a = Color.alpha(p)
                if (a < 8) {
                    darkOut[i] = 0
                    lightOut[i] = 0
                    continue
                }
                val r = Color.red(p)
                val g = Color.green(p)
                val b = Color.blue(p)
                val lum = (77 * r + 150 * g + 29 * b) shr 8 // 0..255
                val glyphStrength: Int = if (hasBothDarkAndWhite) {
                    // Trapped white background pockets (like ChatGPT's rosette / GitHub white interior) become transparent!
                    // Dark strokes (lum ~ 0..60) become full opacity; white pockets (lum ~ 230..255) become alpha 0!
                    val inv = ((235 - lum) * 255 / 195).coerceIn(0, 255)
                    (a * inv) / 255
                } else {
                    // Pure transparent cutout (all pixels are the logo shape itself)
                    a
                }
                if (glyphStrength < 6) {
                    darkOut[i] = 0
                    lightOut[i] = 0
                } else {
                    // Dark mode: crisp luminous white (#F5F8FF); Light mode: crisp deep graphite (#161B26)
                    darkOut[i] = Color.argb(glyphStrength, 245, 248, 255)
                    lightOut[i] = Color.argb(glyphStrength, 22, 27, 38)
                }
            }
            val dBmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(darkOut, 0, w, 0, 0, w, h) } }.getOrDefault(bmp)
            val lBmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(lightOut, 0, w, 0, 0, w, h) } }.getOrDefault(bmp)
            return FaviconEntry(lBmp, dBmp, FaviconKind.ADAPTIVE_GLYPH)
        }

        // 3. Mixed colorful logo with significant dark neutral ink (e.g. Amazon black 'a' + orange arrow):
        //    keep Light bitmap original, and lift ONLY dark achromatic pixels to luminous silver-white in Dark Mode!
        if (darkFrac >= 0.25f) {
            val darkOut = IntArray(total)
            for (i in 0 until total) {
                val p = px[i]
                val a = Color.alpha(p)
                if (a < 8) { darkOut[i] = 0; continue }
                val r = Color.red(p)
                val g = Color.green(p)
                val b = Color.blue(p)
                val chroma = maxOf(r, g, b) - minOf(r, g, b)
                val lum = (77 * r + 150 * g + 29 * b) shr 8
                if (chroma < 26 && lum < 96) {
                    val lifted = (242 - lum / 2).coerceIn(195, 246)
                    darkOut[i] = Color.argb(a, lifted, lifted + 2, (lifted + 6).coerceAtMost(255))
                } else {
                    darkOut[i] = p
                }
            }
            val dBmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(darkOut, 0, w, 0, 0, w, h) } }.getOrDefault(bmp)
            return FaviconEntry(bmp, dBmp, FaviconKind.ADAPTIVE_GLYPH)
        }

        // 4. Pure vibrant colorful transparent logo (Google, YouTube, Reddit, Play, Gmail):
        //    looks crisp on BOTH dark frosted glass and light frosted glass untouched!
        return FaviconEntry(bmp, bmp, FaviconKind.ADAPTIVE_GLYPH)
    }

    /** Saves a live icon delivered by WebChromeClient.onReceivedIcon directly into memory & disk cache. */
    fun saveFromWebView(context: Context, pageUrl: String?, icon: Bitmap?) {
        if (pageUrl.isNullOrBlank() || icon == null || icon.isRecycled) return
        if (icon.width < 32 || icon.height < 32) return
        val host = runCatching { android.net.Uri.parse(pageUrl).host }.getOrNull().orEmpty()
        val h = key(host)
        if (h.isBlank() || !h.contains('.')) return
        if (h == "reddit.com" || h.endsWith(".reddit.com")) return
        val existing = memory.get(h)
        if (existing != null && !existing.lightBitmap.isRecycled && (existing.lightBitmap.width >= icon.width || existing.lightBitmap.width >= 96)) {
            return
        }
        val snap = runCatching { icon.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return
        val app = context.applicationContext
        runCatching {
            saveExec.execute {
                try {
                    val scaled = scaleBounded(snap) ?: return@execute
                    if (scaled !== snap) runCatching { snap.recycle() }
                    val entry = processBitmap(scaled)
                    putMemory(h, entry)
                    failedAt.remove(h)
                    bumpVersion()
                    runCatching {
                        diskFile(app, h).outputStream().use { out ->
                            scaled.compress(Bitmap.CompressFormat.PNG, 90, out)
                        }
                    }
                    if (scaled !== entry.lightBitmap && scaled !== entry.darkBitmap) {
                        runCatching { scaled.recycle() }
                    }
                } catch (_: Throwable) {
                    runCatching { if (!snap.isRecycled) snap.recycle() }
                }
            }
        }
    }

    private fun scaleBounded(bmp: Bitmap): Bitmap? {
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        val maxSide = maxOf(bmp.width, bmp.height)
        if (maxSide <= maxIconPx()) {
            return runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrDefault(bmp)
        }
        val scale = maxIconPx().toFloat() / maxSide.toFloat()
        val sw = (bmp.width * scale).toInt().coerceAtLeast(1)
        val sh = (bmp.height * scale).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(bmp, sw, sh, true) }.getOrNull()
    }

    private fun decodeBounded(bytes: ByteArray): Bitmap? {
        if (bytes.size < 32) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / (sample * 2) >= maxIconPx() && h / (sample * 2) >= maxIconPx()) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val maxSide = maxOf(bmp.width, bmp.height)
        if (maxSide <= maxIconPx()) return bmp
        val scale = maxIconPx().toFloat() / maxSide.toFloat()
        val sw = (bmp.width * scale).toInt().coerceAtLeast(1)
        val sh = (bmp.height * scale).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(bmp, sw, sh, true) }.getOrDefault(bmp)
    }

    internal suspend fun loadEntry(context: Context, host: String): FaviconEntry? {
        val h = key(host)
        if (h.isBlank() || !h.contains('.')) return null
        cachedEntry(h)?.let { return it }
        val lastFail = failedAt[h]
        if (lastFail != null && System.currentTimeMillis() - lastFail < FAIL_TTL_MS) return null

        val mine = CompletableDeferred<FaviconEntry?>()
        val existing = inFlight.putIfAbsent(h, mine)
        if (existing != null) return existing.await()

        return try {
            val result = withContext(Dispatchers.IO) {
                cachedEntry(h)?.let { return@withContext it }
                val disk = diskFile(context, h)
                if (disk.isFile && disk.length() in 32L..2_000_000L) {
                    val bmp = runCatching { decodeBounded(disk.readBytes()) }.getOrNull()
                    if (bmp != null) {
                        val entry = processBitmap(bmp)
                        putMemory(h, entry)
                        return@withContext entry
                    }
                }
                if (!NetworkAdvisor.isOnline(context)) return@withContext null
                val slow = NetworkAdvisor.isSlowOrDataSaver(context)
                val sources = buildList {
                    when {
                        h == "reddit.com" || h.endsWith(".reddit.com") -> {
                            add("https://www.redditstatic.com/shreddit/assets/favicon/192x192.png")
                            add("https://www.redditstatic.com/desktop2x/img/favicon/android-icon-192x192.png")
                            add("https://www.google.com/s2/favicons?domain_url=https://www.reddit.com&sz=128")
                        }
                        h == "github.com" || h.endsWith(".github.com") -> {
                            add("https://github.githubassets.com/favicons/favicon.png")
                            add("https://github.com/apple-touch-icon.png")
                        }
                    }
                    add("https://www.google.com/s2/favicons?domain_url=https://$h&sz=128")
                    if (!slow) {
                        if (h != "reddit.com" && !h.endsWith(".reddit.com")) {
                            add("https://$h/apple-touch-icon.png")
                        }
                        add("https://icons.duckduckgo.com/ip3/$h.ico")
                        add("https://$h/favicon.ico")
                    } else {
                        add("https://icons.duckduckgo.com/ip3/$h.ico")
                    }
                }.distinct()

                var bestFallback: Bitmap? = null
                var bestFallbackDim = 0
                for (url in sources) {
                    val bmp = fetch(url) ?: continue
                    val minSide = minOf(bmp.width, bmp.height)
                    val isSmallProxy = minSide < 64 && (url.contains("google.com/s2/favicons") || url.contains("duckduckgo.com"))
                    if (isSmallProxy || minSide <= 16) {
                        if (minSide > bestFallbackDim) {
                            bestFallback = bmp
                            bestFallbackDim = minSide
                        }
                        continue
                    }
                    val entry = processBitmap(bmp)
                    putMemory(h, entry)
                    failedAt.remove(h)
                    runCatching {
                        disk.outputStream().use { out ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 92, out)
                        }
                    }
                    return@withContext entry
                }
                if (bestFallback != null) {
                    val entry = processBitmap(bestFallback)
                    putMemory(h, entry)
                    failedAt.remove(h)
                    runCatching {
                        disk.outputStream().use { out ->
                            bestFallback.compress(Bitmap.CompressFormat.PNG, 92, out)
                        }
                    }
                    return@withContext entry
                }
                failedAt[h] = System.currentTimeMillis()
                null
            }
            mine.complete(result)
            result
        } catch (t: Throwable) {
            mine.complete(null)
            null
        } finally {
            inFlight.remove(h, mine)
        }
    }

    suspend fun load(context: Context, host: String): Bitmap? = loadEntry(context, host)?.lightBitmap

    private fun fetch(url: String): Bitmap? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
                .header("Accept", "image/png,image/webp,image/avif,image/x-icon,image/*;q=0.8")
                .build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val ct = r.header("Content-Type").orEmpty().lowercase()
                if (ct.contains("text/html") || ct.contains("application/json")) return@use null
                val body = r.body ?: return@use null
                if (body.contentLength() > 2_000_000L) return@use null
                val bytes = body.bytes()
                if (bytes.size > 2_000_000) return@use null
                decodeBounded(bytes)
            }
        }.getOrNull()
    }
}
