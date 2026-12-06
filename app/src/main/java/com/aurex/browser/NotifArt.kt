package com.aurex.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.util.LruCache
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Thumbnail for the download / media notifications: the video's own picture as a rounded 16:9 card.
 *
 *  - YouTube link  -> official i.ytimg.com thumbnail.
 *  - any other page -> the page's og:image / twitter:image (what every site shows when its link is shared).
 *  - nothing found (yet) -> a calm dark card with the Aurex glyph.
 *
 * [card] never blocks: it returns what is cached right now and, when a picture is still missing,
 * loads it in the background and calls [onReady] so the caller can refresh its notification.
 */
object NotifArt {
    const val W = 480
    const val H = 270
    private const val RADIUS = 40f
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private val cards = LruCache<String, Bitmap>(8)
    private val squares = LruCache<String, Bitmap>(8)
    private val rawThumbs = LruCache<String, Bitmap>(8)
    private val waiters = ConcurrentHashMap<String, MutableList<() -> Unit>>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val io = Executors.newFixedThreadPool(2)
    @Volatile private var fallback: Bitmap? = null
    @Volatile private var fallbackSquare: Bitmap? = null

    private fun keyOf(url: String): String = YtThumb.idOf(url)?.let { "yt:$it" } ?: url

    /** True when the real picture of [pageUrl] is already loaded (the calm placeholder card does not count). */
    private fun isSupportedArtUrl(url: String): Boolean =
        url.startsWith("http", true) || url.startsWith("file:", true) || url.startsWith("content:", true)

    fun has(pageUrl: String?): Boolean {
        val url = pageUrl.orEmpty().trim().substringBefore('#')
        if (!isSupportedArtUrl(url)) return false
        return cards.get(keyOf(url)) != null
    }

    fun card(ctx: Context, pageUrl: String?, onReady: () -> Unit): Bitmap {
        val app = ctx.applicationContext
        val url = pageUrl.orEmpty().trim().substringBefore('#')
        if (isSupportedArtUrl(url)) {
            val key = keyOf(url)
            cards.get(key)?.let { return it }
            val failed = failedAt[key]
            val retryOk = failed == null || System.currentTimeMillis() - failed > 90_000L
            if (retryOk) {
                val list = waiters.computeIfAbsent(key) { java.util.Collections.synchronizedList(ArrayList()) }
                val isFirst: Boolean
                synchronized(list) {
                    isFirst = list.isEmpty()
                    list.add(onReady)
                }
                if (isFirst) {
                    io.execute {
                        val raw = runCatching { loadThumb(app, url) }.getOrNull()
                        val bg = raw?.let { runCatching { bakeRawThumb(it) }.getOrNull() }
                        val bmp = raw?.let { runCatching { bake(it) }.getOrNull() }
                        val sq = raw?.let { runCatching { bakeSquare(it) }.getOrNull() }
                        val cbs = waiters.remove(key)
                        if (bmp != null) {
                            cards.put(key, bmp)
                            if (sq != null) squares.put(key, sq)
                            if (bg != null) rawThumbs.put(key, bg)
                            if (cbs != null) {
                                val snap = synchronized(cbs) { cbs.toList() }
                                snap.forEach { cb -> runCatching { cb() } }
                            }
                        } else {
                            failedAt[key] = System.currentTimeMillis()
                        }
                    }
                }
            }
        }
        return fallbackCard(ctx)
    }

    /** Full-bleed 512x512 square artwork for native Notification.MediaStyle & OS Dynamic Islands. */
    fun mediaArt(ctx: Context, pageUrl: String?, onReady: () -> Unit): Bitmap {
        val url = pageUrl.orEmpty().trim().substringBefore('#')
        if (isSupportedArtUrl(url)) {
            val key = keyOf(url)
            squares.get(key)?.let { return it }
            card(ctx, pageUrl, onReady)
            squares.get(key)?.let { return it }
        }
        return fallbackSquareCard(ctx)
    }

    /**
     * Full-bleed thumbnail for the in-app Audio-Only card background art.
     * Returns null when no real thumbnail exists (card falls back cleanly to pure Liquid Glass).
     */
    fun thumbOrNull(ctx: Context, pageUrl: String?, onReady: () -> Unit): Bitmap? {
        val url = pageUrl.orEmpty().trim().substringBefore('#')
        if (!isSupportedArtUrl(url)) return null
        val key = keyOf(url)
        rawThumbs.get(key)?.let { return it }
        card(ctx, pageUrl, onReady)
        return rawThumbs.get(key)
    }

    /**
     * Loads a direct artwork image URL (e.g. Spotify/SoundCloud/YouTube Music `navigator.mediaSession.metadata.artwork`)
     * off the main thread and caches it in [rawThumbs] without scraping page HTML.
     */
    fun directThumbOrNull(ctx: Context, imageUrl: String?, onReady: () -> Unit): Bitmap? {
        @Suppress("UNUSED_EXPRESSION")
        ctx
        val url = imageUrl.orEmpty().trim()
        if (!isSafePublicHttpUrl(url)) return null
        val key = "img:$url"
        rawThumbs.get(key)?.let { return it }
        val failed = failedAt[key]
        if (failed != null && System.currentTimeMillis() - failed <= 15_000L) return null
        val list = waiters.computeIfAbsent(key) { java.util.Collections.synchronizedList(ArrayList()) }
        val isFirst: Boolean
        synchronized(list) {
            isFirst = list.isEmpty()
            list.add(onReady)
        }
        if (isFirst) {
            io.execute {
                val raw = runCatching { httpBitmap(url) }.getOrNull()
                val bg = raw?.let { runCatching { bakeRawThumb(it) }.getOrNull() }
                val cbs = waiters.remove(key)
                if (bg != null) {
                    rawThumbs.put(key, bg)
                    if (cbs != null) {
                        val snap = synchronized(cbs) { cbs.toList() }
                        snap.forEach { cb -> runCatching { cb() } }
                    }
                } else {
                    failedAt[key] = System.currentTimeMillis()
                }
            }
        }
        return rawThumbs.get(key)
    }

    // ── Loading ──────────────────────────────────────────────────────────────

    /** A downloaded video: its own first picture. */
    private fun fileFrame(url: String): Bitmap? {
        val path = Uri.parse(url).path ?: return null
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            r.getFrameAtTime((dur * 1000L / 10L).coerceAtLeast(0L), android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(0L)
        } catch (_: Throwable) { null } finally { runCatching { r.release() } }
    }

    /** MediaStore content:// video: fast OS thumbnail on API 29+ with MediaMetadataRetriever fallback. */
    private fun contentFrame(ctx: Context, url: String): Bitmap? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            runCatching {
                ctx.contentResolver.loadThumbnail(uri, android.util.Size(480, 480), null)
            }.getOrNull()?.let { return it }
        }
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            r.getFrameAtTime((dur * 1000L / 10L).coerceAtLeast(0L), android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(0L)
        } catch (_: Throwable) { null } finally { runCatching { r.release() } }
    }

    /** Blocking background thumbnail loader (checks in-memory cache first, then fetches & caches). */
    fun loadThumbSync(ctx: Context, pageUrl: String?): Bitmap? {
        val url = pageUrl.orEmpty().trim().substringBefore('#')
        if (!(url.startsWith("http://", true) || url.startsWith("https://", true))) return null
        val key = keyOf(url)
        rawThumbs.get(key)?.let { return it }
        val raw = runCatching { loadThumb(ctx.applicationContext, url) }.getOrNull() ?: return null
        val bg = runCatching { bakeRawThumb(raw) }.getOrNull() ?: raw
        rawThumbs.put(key, bg)
        return bg
    }

    private fun loadThumb(ctx: Context, url: String): Bitmap? {
        if (url.startsWith("file:", true)) return fileFrame(url)
        if (url.startsWith("content:", true)) return contentFrame(ctx, url)
        YtThumb.idOf(url)?.let { return YtThumb.download(it) }
        val html = httpHtml(url) ?: return null
        val img = ogImage(html, url) ?: return null
        return httpBitmap(img)
    }

    private fun open(url: String): HttpURLConnection {
        if (!isSafePublicHttpUrl(url)) throw java.io.IOException("Blocked non-public URL")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6_000
        c.readTimeout = 8_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "en")
        return c
    }

    /** First ~300 KB of an HTML page (the <head> is all that is needed); null for anything that is not HTML. */
    private fun httpHtml(url: String): String? {
        val c = runCatching { open(url) }.getOrNull() ?: return null
        return try {
            if (c.responseCode != 200) return null
            val type = c.contentType.orEmpty().lowercase()
            if (!type.contains("html")) return null
            c.inputStream.use { ins ->
                val buf = ByteArray(300 * 1024)
                var n = 0
                while (n < buf.size) {
                    val r = ins.read(buf, n, buf.size - n)
                    if (r <= 0) break
                    n += r
                }
                String(buf, 0, n, Charsets.UTF_8)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { c.disconnect() }
        }
    }

    private fun httpBitmap(url: String): Bitmap? {
        val c = runCatching { open(url) }.getOrNull() ?: return null
        return try {
            if (c.responseCode != 200) return null
            val bytes = c.inputStream.use { ins ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                val maxBytes = 4 * 1024 * 1024
                while (true) {
                    val r = ins.read(buf)
                    if (r <= 0) break
                    total += r
                    if (total > maxBytes) return null
                    out.write(buf, 0, r)
                }
                out.toByteArray()
            }
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) {
                sample *= 2
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sample
            })
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { c.disconnect() }
        }
    }

    private val META_RX = Regex("<meta\\s[^>]*>", RegexOption.IGNORE_CASE)
    private val KEY_RX = Regex("(?:property|name)\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val CONTENT_RX = Regex("content\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)

    private fun ogImage(html: String, base: String): String? {
        var twitter: String? = null
        for (m in META_RX.findAll(html)) {
            val tag = m.value
            val key = KEY_RX.find(tag)?.groupValues?.get(1)?.lowercase() ?: continue
            val content = CONTENT_RX.find(tag)?.groupValues?.get(1)?.trim().orEmpty()
            if (content.isEmpty()) continue
            val abs = absolute(base, content.replace("&amp;", "&")) ?: continue
            when (key) {
                "og:image", "og:image:url", "og:image:secure_url" -> return abs
                "twitter:image", "twitter:image:src" -> if (twitter == null) twitter = abs
            }
        }
        return twitter
    }

    private fun absolute(base: String, ref: String): String? =
        runCatching { URL(URL(base), ref).toString() }.getOrNull()?.takeIf { it.startsWith("http") }

    // ── Drawing ──────────────────────────────────────────────────────────────

    /** Centre-crops [src] to 16:9 and rounds the corners (with a hairline edge, like Apple's thumbnails). */
    private fun bake(src: Bitmap): Bitmap {
        val sr = src.width.toFloat() / src.height
        val cw: Float
        val ch: Float
        if (sr > 16f / 9f) { ch = src.height.toFloat(); cw = ch * 16f / 9f } else { cw = src.width.toFloat(); ch = cw * 9f / 16f }
        val sx = ((src.width - cw) / 2f).toInt()
        val sy = ((src.height - ch) / 2f).toInt()
        val srcRect = Rect(sx, sy, sx + cw.toInt(), sy + ch.toInt())
        val dst = RectF(0f, 0f, W.toFloat(), H.toFloat())

        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawRoundRect(dst, RADIUS, RADIUS, p)
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        c.drawBitmap(src, srcRect, dst, p)
        p.xfermode = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f
        p.color = 0x2EFFFFFF
        c.drawRoundRect(RectF(1f, 1f, W - 1f, H - 1f), RADIUS, RADIUS, p)
        return out
    }

    private fun fallbackCard(ctx: Context): Bitmap {
        fallback?.let { return it }
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, H.toFloat(), 0xFF3A3A3C.toInt(), 0xFF1C1C1E.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(0f, 0f, W.toFloat(), H.toFloat()), RADIUS, RADIUS, p)
        ContextCompat.getDrawable(ctx, R.drawable.ic_stat_aurex)?.mutate()?.let { d ->
            val s = (H * 0.42f).toInt()
            val l = (W - s) / 2
            val t = (H - s) / 2
            d.setBounds(l, t, l + s, t + s)
            d.alpha = 235
            d.draw(c)
        }
        fallback = out
        return out
    }

    /** Lightweight 320px-wide full-bleed crop for card background art (zero wasted RAM). */
    private fun bakeRawThumb(src: Bitmap): Bitmap {
        val maxW = 320
        if (src.width <= maxW) return src
        val scale = maxW.toFloat() / src.width.toFloat()
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, maxW, h, true)
    }

    private fun bakeSquare(src: Bitmap): Bitmap {
        val side = minOf(src.width, src.height).coerceAtLeast(1)
        val sx = (src.width - side) / 2
        val sy = (src.height - side) / 2
        val out = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(src, Rect(sx, sy, sx + side, sy + side), RectF(0f, 0f, 512f, 512f), p)
        return out
    }

    private fun fallbackSquareCard(ctx: Context): Bitmap {
        fallbackSquare?.let { return it }
        val out = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 512f, 512f, 0xFF14223D.toInt(), 0xFF0A0D18.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, 512f, 512f, p)
        ContextCompat.getDrawable(ctx, R.drawable.ic_stat_aurex)?.mutate()?.let { d ->
            val s = 216
            val l = (512 - s) / 2
            d.setBounds(l, l, l + s, l + s)
            d.alpha = 240
            d.draw(c)
        }
        fallbackSquare = out
        return out
    }

    /** "https://www.example.com/x" -> "example.com" (for the grey line under the title). */
    fun hostOf(url: String?): String =
        runCatching { Uri.parse(url.orEmpty()).host }.getOrNull().orEmpty().removePrefix("www.")
}
