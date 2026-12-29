package com.aurex.browser

import android.net.Uri
import android.webkit.CookieManager
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal object AurexWebViewMediaSniffer {
    val MEDIA_PROBE_EXEC: ExecutorService = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "aurex-media-probe").apply { isDaemon = true }
    }

    private val UNWANTED_MEDIA_RE = Regex(
        "(?:^|[/_.?&-])(?:sfx|sound[-_]?effects?|ui[-_]?sounds?|click[-_]?sounds?|notification[-_]?sound|hover[-_]?sound|pop[-_]?sound|ui[-_]?chime|chime[-_]?sound|ui[-_]?ding|ding[-_]?(?:sound|sfx)|beep[-_]?(?:sound|sfx)|whoosh[-_]?(?:sound|sfx)|storyboard|sprite[-_]?(?:sheet|anim|thumb|preview)|hover[-_]?preview|thumb[-_]?preview|mini[-_]?preview|vpreview|preroll|pre[-_]?roll|midroll|postroll|ad[-_]?video|ad[-_]?break|vast[-_]?(?:ad|tag|video|xml)|vpaid|hero[-_]?bg|bg[-_]?video|background[-_]?video|ambient[-_]?(?:bg|video|loop)|decorative[-_]?(?:vid|video|bg|loop|anim)|banner[-_]?vid|banner[-_]?video|lottie|(?:loading|ui)[-_]?(?:spinner|loader)|(?:spinner|loader|skeleton|placeholder)[-_]?(?:anim|vid|video|bg|loop|ui)|avatar[-_]?(?:loop|anim|vid|video|clip)|sticker[-_]?(?:pack|anim|loop|vid)|emoji[-_]?(?:anim|loop|vid)|promo[-_]?(?:vid|video|bg|loop)|marketing[-_]?(?:vid|video|bg|loop)|homepage[-_]?(?:vid|video|bg|loop)|landing[-_]?(?:vid|video|bg|loop)|teaser[-_]?(?:vid|video|clip|loop)|reel[-_]?preview|card[-_]?preview|hover[-_]?(?:vid|video)|gifv?)(?:[/_.?&#-]|$)",
        RegexOption.IGNORE_CASE
    )

    fun isLikelyStaticAsset(path: String): Boolean {
        val dot = path.lastIndexOf('.')
        if (dot < 0 || dot >= path.length - 1) return false
        return when (path.substring(dot + 1).lowercase(Locale.US)) {
            "js", "mjs", "css", "png", "jpg", "jpeg", "webp", "gif", "svg", "ico", "woff", "woff2", "ttf", "otf", "html", "htm" -> true
            else -> false
        }
    }

    fun isDisguisedManifestHint(url: String, accept: String?): Boolean {
        val acc = accept.orEmpty().lowercase(Locale.US)
        if (acc.contains("mpegurl") || acc.contains("dash+xml")) return true
        val low = url.lowercase(Locale.US)
        return low.contains(".m3u8") ||
            low.contains(".mpd") ||
            low.contains("mpegurl") ||
            low.contains("dash+xml") ||
            low.contains("/master.txt") ||
            low.contains("/playlist.txt") ||
            low.contains("/index-v1") ||
            low.contains("format=m3u8") ||
            low.contains("format=mpd")
    }

    fun deriveOriginFromUrl(raw: String): String {
        val u = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return ""
        val scheme = u.scheme?.lowercase(Locale.US) ?: return ""
        if (scheme != "http" && scheme != "https") return ""
        val host = u.host?.takeIf { it.isNotBlank() } ?: return ""
        val port = u.port
        val defaultPort = if (scheme == "https") 443 else 80
        return if (port > 0 && port != defaultPort) "$scheme://$host:$port" else "$scheme://$host"
    }

    fun isUnwantedMediaUrl(url: String, bypassExt: Boolean = false): Boolean {
        val low = url.lowercase(Locale.US)
        if (!bypassExt) {
            val path = low.substringBefore('#').substringBefore('?')
            if (path.endsWith(".gif") || path.endsWith(".gifv") || path.endsWith(".webp") || path.endsWith(".apng") || path.endsWith(".lottie")) return true
        }
        if (low.contains("tenor.com") || low.contains("giphy.com") || low.contains("gfycat.com") || low.contains("klipy.co") || low.contains("twimg.com/tweet_video")) return true
        if (low.contains("doubleclick.net") || low.contains("googlesyndication.com") || low.contains("imasdk.googleapis.com") || low.contains("teads.tv") || low.contains("taboola.com") || low.contains("outbrain.com") || low.contains("criteo.com") || low.contains("innovid.com")) return true
        if (low.contains("/ads/") || low.contains("/adserver") || low.contains("/vast/") || low.contains("/vpaid/")) return true
        return UNWANTED_MEDIA_RE.containsMatchIn(low)
    }

    fun classifyMediaUrl(url: String, accept: String? = null): String? {
        val low = url.lowercase(Locale.US)
        val path = low.substringBefore('#').substringBefore('?')
        if (path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".cmfv") || path.endsWith(".cmfa") || path.endsWith(".vtt") || path.endsWith(".srt")) return null
        if (path.endsWith("/init.mp4") || low.contains("/segment") || low.contains("/chunk-")) return null
        val acc = accept.orEmpty().lowercase(Locale.US)
        val kind = when {
            path.endsWith(".m3u8") || path.endsWith("/master.txt") || path.endsWith("/playlist.txt") || low.contains(".m3u8?") || low.contains("format=m3u8") || low.contains("mpegurl") || low.contains(".ism/manifest(format=m3u8") || acc.contains("mpegurl") -> "HLS"
            path.endsWith(".mpd") || low.contains(".mpd?") || low.contains("format=mpd") || low.contains("dash+xml") || low.contains(".ism/manifest(format=mpd") || acc.contains("dash+xml") -> "DASH"
            path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") || path.endsWith(".mkv") || low.contains("mime=video/mp4") || low.contains("mime=video%2fmp4") -> "MP4"
            path.endsWith(".webm") || low.contains("mime=video/webm") || low.contains("mime=video%2fwebm") -> "WEBM"
            path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".aac") || path.endsWith(".ogg") || path.endsWith(".oga") || path.endsWith(".opus") || path.endsWith(".flac") || path.endsWith(".wav") || low.contains("mime=audio/") || low.contains("mime=audio%2f") -> "AUDIO"
            acc.startsWith("video/") -> if (acc.contains("webm")) "WEBM" else "MP4"
            acc.startsWith("audio/") -> "AUDIO"
            else -> null
        } ?: return null
        return if (isUnwantedMediaUrl(url)) null else kind
    }

    fun isYoutubeBrowseFeedUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val u = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val h = u.host?.lowercase(Locale.US).orEmpty()
        if (h == "music.youtube.com") return false
        if (h != "youtube.com" && h != "m.youtube.com" && h != "www.youtube.com" && !h.endsWith(".youtube.com")) return false
        val p = (u.path ?: "/").lowercase(Locale.US)
        return !(p.startsWith("/watch") || p.startsWith("/shorts") || p.startsWith("/live") || p.startsWith("/embed") || p.startsWith("/clip"))
    }

    fun sameRegistrableSite(hostA: String?, hostB: String?): Boolean {
        val a = hostA?.trim()?.lowercase(Locale.US)?.trimEnd('.').orEmpty()
        val b = hostB?.trim()?.lowercase(Locale.US)?.trimEnd('.').orEmpty()
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        fun baseDomain(h: String): String {
            val parts = h.split('.')
            if (parts.size <= 2) return h
            val last = parts.last()
            val sld = parts[parts.size - 2]
            val take = if (last.length == 2 && sld in setOf("co", "com", "org", "net", "gov", "edu", "ac")) 3 else 2
            return parts.takeLast(minOf(parts.size, take)).joinToString(".")
        }
        return baseDomain(a) == baseDomain(b)
    }

    fun probeRangeMediaAsync(
        url: String,
        reqReferer: String,
        reqUa: String,
        reqOrigin: String,
        pageUrlSnap: String,
        incognitoSnap: Boolean,
        isDisposed: () -> Boolean,
        onDetected: (url: String, kind: String, totalSize: Long, reqReferer: String, effUa: String, reqOrigin: String) -> Unit
    ) {
        val effRef = reqReferer.trim().ifBlank { pageUrlSnap }
        val effUa = reqUa.trim().ifBlank { AurexWebViewUaHelper.mobileUa }
        MEDIA_PROBE_EXEC.execute {
            if (isDisposed()) return@execute
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as? HttpURLConnection) ?: return@execute
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 3500
                conn.readTimeout = 3500
                conn.setRequestProperty("Range", "bytes=0-511")
                conn.setRequestProperty("User-Agent", effUa)
                if (effRef.startsWith("http", true)) conn.setRequestProperty("Referer", effRef)
                if (reqOrigin.startsWith("http", true)) conn.setRequestProperty("Origin", reqOrigin)
                val pageHost = runCatching { Uri.parse(pageUrlSnap).host }.getOrNull()
                val urlHost = runCatching { Uri.parse(url).host }.getOrNull()
                if (!incognitoSnap && !AurexAdBlocker.isHandsOffHost(pageHost) && !AurexAdBlocker.isHandsOffHost(urlHost)) {
                    val ck = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
                    if (ck.isNotBlank()) conn.setRequestProperty("Cookie", ck)
                }
                val code = conn.responseCode
                if (code !in 200..299) return@execute
                val ct = conn.contentType.orEmpty().lowercase(Locale.US)
                val cr = conn.getHeaderField("Content-Range").orEmpty()
                val totalSize = cr.substringAfter('/', "").trim().toLongOrNull()
                    ?: conn.contentLengthLong.takeIf { it > 0L && code == 200 }
                    ?: -1L
                val buf = ByteArray(512)
                val n = runCatching { conn.inputStream.use { it.read(buf) } }.getOrDefault(0)
                val headText = if (n > 0) String(buf, 0, n, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n') else ""
                val isMp4Magic = n >= 8 && buf[4] == 'f'.code.toByte() && buf[5] == 't'.code.toByte() && buf[6] == 'y'.code.toByte() && buf[7] == 'p'.code.toByte()
                val isEbmlMagic = n >= 4 && buf[0] == 0x1A.toByte() && buf[1] == 0x45.toByte() && buf[2] == 0xDF.toByte() && buf[3] == 0xA3.toByte()
                val kind = when {
                    ct.contains("mpegurl") || headText.startsWith("#EXTM3U") -> "HLS"
                    ct.contains("dash+xml") || headText.contains("<MPD") -> "DASH"
                    ct.startsWith("video/") || isMp4Magic || isEbmlMagic -> {
                        if (totalSize in 1L..163839L) null
                        else if (ct.contains("webm") || isEbmlMagic) "WEBM" else "MP4"
                    }
                    ct.startsWith("audio/") -> {
                        if (totalSize in 1L..28671L) null else "AUDIO"
                    }
                    else -> null
                } ?: return@execute
                onDetected(url, kind, totalSize, reqReferer, effUa, reqOrigin)
            } catch (_: Throwable) {
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }
}
