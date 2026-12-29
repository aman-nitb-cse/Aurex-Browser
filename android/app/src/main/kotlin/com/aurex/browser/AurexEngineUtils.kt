package com.aurex.browser

import android.app.DownloadManager as AndroidDownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.CookieManager
import java.io.File
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal object AurexLangBridge {
    @Volatile var translator: ((String) -> String)? = null
    fun t(text: String): String = translator?.invoke(text) ?: text
}

internal object AurexHostBridge {
    const val EXTRA_OPEN = "aurex_open_panel"
    const val EXTRA_FROM_NOTIF = "aurex_from_notif"
    const val EXTRA_VAULT_MODE = "aurex_vault_mode"
    const val EXTRA_RECLAIM_PIP = "aurex_reclaim_pip"
    const val EXTRA_SEAMLESS_EXPAND = "aurex_seamless_expand"
    const val EXTRA_PLAYER_TRANSITION = "aurex_player_transition"
    const val EXTRA_RESUME_VIDEO_URL = "aurex_resume_video_url"
    const val EXTRA_RESUME_VIDEO_MS = "aurex_resume_video_ms"
    const val EXTRA_RESUME_VIDEO_DESKTOP = "aurex_resume_video_desktop"
    const val EXTRA_RESUME_VIDEO_SPEED = "aurex_resume_video_speed"
    const val EXTRA_RESUME_VIDEO_FULLSCREEN = "aurex_resume_video_fullscreen"
    const val EXTRA_RESUME_RETURN_TO_HUB = "aurex_resume_return_to_hub"
    const val EXTRA_RESUME_PREFER_LANDSCAPE = "aurex_resume_prefer_landscape"

    const val ACTION_PIP_AUDIO = "com.aurex.browser.PIP_AUDIO"
    const val ACTION_PIP_PLAY_PAUSE = "com.aurex.browser.PIP_PLAY_PAUSE"
    const val ACTION_PIP_NEXT = "com.aurex.browser.PIP_NEXT"

    @Volatile var onDismissBrowserSystemPip: (() -> Unit)? = null
    @Volatile var onPauseAllBrowserMedia: ((Boolean) -> Unit)? = null
    @Volatile var onPausePlayerForFocusLoss: (() -> Unit)? = null
    @Volatile var onDismissOrphanPip: (() -> Unit)? = null
    @Volatile var onDisableAutoPipNow: (() -> Unit)? = null
    @Volatile var onSyncAutoLandscape: ((Boolean) -> Unit)? = null
    @Volatile var onExpandSystemPipIfHosting: ((String) -> Boolean)? = null
    @Volatile var onPrepareSwitchFromPip: ((Boolean) -> Boolean)? = null
}

internal interface PipHostActivity {
    fun enterBrowserPip(): Boolean
    fun exitWithPip(): Boolean
    fun suppressAutoPipImmediately()
    fun syncPipFromBridge(playing: Boolean, muted: Boolean, hasNext: Boolean)
}

data class ScreenshotData(
    val width: Int,
    val height: Int,
    val fullPage: Boolean,
    val title: String,
    val screens: Float = 1f,
    val background: Int = 0xFF10141F.toInt(),
    val sessionDir: File? = null,
    val strips: List<ShotStrip> = emptyList(),
    val inlineBitmap: Bitmap? = null,
    val readyPngFile: File? = null
) {
    private val activeExports = AtomicInteger(0)
    @Volatile private var pendingDispose = false
    private val cleaned = AtomicBoolean(false)

    fun beginExport(): Boolean {
        if (pendingDispose || cleaned.get()) return false
        activeExports.incrementAndGet()
        if (pendingDispose) { endExport(); return false }
        return true
    }

    fun endExport() {
        if (activeExports.decrementAndGet() <= 0 && pendingDispose) performCleanup()
    }

    fun dispose() {
        pendingDispose = true
        if (activeExports.get() <= 0) performCleanup()
    }

    private fun performCleanup() {
        if (!cleaned.compareAndSet(false, true)) return
        inlineBitmap?.let { if (!it.isRecycled) runCatching { it.recycle() } }
        sessionDir?.let { dir ->
            Thread({ runCatching { dir.deleteRecursively() } }, "aurex-shot-clean").apply { isDaemon = true; start() }
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "—"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun formatSpeed(bps: Long): String = if (bps <= 0) "" else formatBytes(bps) + "/s"

fun hostOf(url: String): String {
    if (url.isBlank()) return ""
    return runCatching { Uri.parse(url).host ?: url }.getOrDefault(url).removePrefix("www.")
}

fun prettyUrl(url: String): String {
    if (url.isBlank()) return ""
    return url.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/').ifBlank { hostOf(url) }
}

private fun decodedUrl(url: String): String =
    runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url).lowercase(Locale.US)

private val MEDIA_EXT_RE = Regex("""\.(m3u8|mpd|mp4|webm|mkv|m4v|mov|mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)""")
private val MEDIA_MIME_RE = Regex("""[?&](mime|type)=(video|audio)/""")
private val MEDIA_FMT_RE = Regex("""[?&](format|type)=(m3u8|mpd|mp4|webm|mpegurl)""")
private val SEG_EXT_RE = Regex("""\.(ts|m4s|cmfv|cmfa)(\?|#|$)""", RegexOption.IGNORE_CASE)
private val SEG_PATH_RE = Regex("""/(seg|segment|chunk|frag|slice)[-_]?\d+""", RegexOption.IGNORE_CASE)
private val AUDIO_EXT_RE = Regex("""\.(mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)""")
private val AUDIO_MIME_RE = Regex("""[?&]mime=audio/""")
private val IPV4_LITERAL_RE = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

private val UNWANTED_MEDIA_HOST_HINTS = arrayOf(
    "tenor.com", "giphy.com", "gfycat.com", "twimg.com/tweet_video",
    "doubleclick.net", "googlesyndication.com", "googleadservices.com", "imasdk.googleapis.com",
    "adnxs.com", "adsrvr.org", "taboola.com", "outbrain.com", "criteo.com", "teads.tv",
    "connatix.com", "primis.tech", "exoclick.com", "trafficjunky.net"
)
private val UNWANTED_MEDIA_PATH_RE = Regex(
    """(?:/|_|-)(?:sfx|sound[-_]?effects?|ui[-_]?sounds?|click[-_]?sounds?|notification[-_]?sound|chime|ding|beep|whoosh|storyboard|sprite|hover[-_]?preview|preroll|pre[-_]?roll|midroll|ad[-_]?video|ad[-_]?break|hero[-_]?bg|bg[-_]?video|background[-_]?video|banner[-_]?vid|lottie|sticker|emoji)(?:/|_|-|\.|\?|$)""",
    RegexOption.IGNORE_CASE
)

fun isSegmentUrl(url: String): Boolean {
    if (url.isBlank()) return false
    val lower = url.lowercase(Locale.US)
    val path = lower.substringBefore('#').substringBefore('?')
    if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return false
    if (SEG_EXT_RE.containsMatchIn(lower)) return true
    if (SEG_PATH_RE.containsMatchIn(path) && !lower.contains("m3u8") && !lower.contains("playlist") && !lower.contains("master")) return true
    return false
}

fun isHlsUrl(url: String, mime: String? = null): Boolean {
    if (mime?.contains("mpegurl", true) == true) return true
    if (url.isBlank() || isSegmentUrl(url)) return false
    val lower = url.lowercase(Locale.US)
    val path = lower.substringBefore('#').substringBefore('?')
    if (path.endsWith(".m3u8") || lower.contains(".m3u8?") || lower.contains(".m3u8&") || lower.contains(".m3u8#")) return true
    if (lower.contains("mpegurl") || lower.contains("format=m3u8") || lower.contains("type=m3u8")) return true
    if (path.endsWith("/m3u8") || path.endsWith("-m3u8") || path.endsWith("_m3u8")) return true
    return false
}

fun isPrivateOrLocalHost(rawHost: String?): Boolean {
    val h = rawHost.orEmpty().trim().lowercase(Locale.US).removePrefix("[").removeSuffix("]")
    if (h.isEmpty()) return true
    if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal") ||
        h == "::1" || h == "0:0:0:0:0:0:0:1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")
    ) return true
    val m = IPV4_LITERAL_RE.matchEntire(h)
    if (m != null) {
        val a = m.groupValues[1].toIntOrNull() ?: return true
        val b = m.groupValues[2].toIntOrNull() ?: return true
        if (a == 0 || a == 10 || a == 127) return true
        if (a == 169 && b == 254) return true
        if (a == 192 && b == 168) return true
        if (a == 172 && b in 16..31) return true
        if (a == 100 && b in 64..127) return true
    }
    return false
}

fun isSafePublicHttpUrl(url: String?): Boolean {
    if (url.isNullOrBlank() || url.length > 4096) return false
    if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return false
    val h = hostOf(url)
    return h.isNotEmpty() && !isPrivateOrLocalHost(h)
}

fun isUnwantedMediaUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return true
    val lower = url.lowercase(Locale.US)
    if (lower.startsWith("blob:") || lower.startsWith("data:")) return false
    for (h in UNWANTED_MEDIA_HOST_HINTS) if (lower.contains(h)) return true
    val path = lower.substringBefore('#').substringBefore('?')
    if (path.endsWith(".gif") || path.endsWith(".gifv") || path.endsWith(".webp") || path.endsWith(".lottie")) return true
    if (lower.contains("/ads/") || lower.contains("/adserver") || lower.contains("/vast/")) return true
    if (UNWANTED_MEDIA_PATH_RE.containsMatchIn(lower)) return true
    return false
}

fun isMediaUrl(url: String): Boolean {
    if (url.isBlank()) return false
    val lower = url.lowercase(Locale.US)
    if (lower.startsWith("blob:") || lower.startsWith("data:")) return false
    if (isSegmentUrl(lower) || isUnwantedMediaUrl(lower)) return false
    if (MEDIA_EXT_RE.containsMatchIn(lower)) return true
    if (isHlsUrl(lower)) return true
    if (lower.contains("googlevideo.com/videoplayback") ||
        lower.contains("manifest.googlevideo.com") ||
        lower.contains("googlevideo.com/api/manifest")
    ) return true
    if (lower.contains("format=mpd")) return true
    if ((lower.contains(".fbcdn.net") || lower.contains("cdninstagram.com")) &&
        (lower.contains(".mp4") || lower.contains(".m4v") || lower.contains("video"))
    ) return true
    if (!lower.contains("mime") && !lower.contains("type=") && !lower.contains("format=")) return false
    val decoded = if (lower.contains('%')) decodedUrl(url) else lower
    return MEDIA_MIME_RE.containsMatchIn(decoded) || MEDIA_FMT_RE.containsMatchIn(decoded)
}

fun mediaKind(url: String): String {
    val lower = decodedUrl(url)
    val path = url.lowercase(Locale.US)
    return when {
        isHlsUrl(lower) -> "HLS"
        lower.contains(".mpd") || lower.contains("dash+xml") -> "DASH"
        AUDIO_EXT_RE.containsMatchIn(path) -> "AUDIO"
        AUDIO_MIME_RE.containsMatchIn(lower) -> "AUDIO"
        else -> "VIDEO"
    }
}

internal fun siteCookie(url: String?): String? {
    if (url.isNullOrBlank() || isNoCookieReplayHost(url)) return null
    return runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
}

internal fun decodeBoundedBitmap(bytes: ByteArray, maxDim: Int): Bitmap? = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    var sample = 1
    while (opts.outWidth / sample > maxDim * 2 || opts.outHeight / sample > maxDim * 2) sample *= 2
    BitmapFactory.decodeByteArray(
        bytes, 0, bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    )
}.getOrNull()

internal fun openDownloadsFolder(ctx: Context): Boolean {
    val intents = listOf(
        Intent(AndroidDownloadManager.ACTION_VIEW_DOWNLOADS),
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"), "vnd.android.document/directory")
        }
    )
    for (i in intents) {
        if (runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)) return true
    }
    return false
}

internal object AurexLiteDark {
    private val EXACT_NATIVE_DARK_HOSTS = setOf(
        "google.com", "google.co.in", "gemini.google.com",
        "mail.google.com", "keep.google.com", "calendar.google.com",
        "contacts.google.com", "photos.google.com", "drive.google.com"
    )
    private val NATIVE_DARK_HOSTS = setOf(
        "youtube.com", "m.youtube.com", "youtu.be", "github.com", "reddit.com", "x.com", "twitter.com",
        "chatgpt.com", "openai.com", "claude.ai", "discord.com", "twitch.tv", "spotify.com",
        "netflix.com", "primevideo.com", "hotstar.com", "jiocinema.com", "instagram.com",
        "web.whatsapp.com", "telegram.org", "web.telegram.org", "duckduckgo.com", "bing.com",
        "stackoverflow.com", "medium.com", "wikipedia.org", "en.m.wikipedia.org"
    )
    private val RELOAD_ON_FLIP = setOf(
        "youtube.com", "m.youtube.com", "github.com", "duckduckgo.com", "bing.com", "reddit.com"
    )
    private val EXACT_RELOAD_ON_FLIP = setOf("google.com", "google.co.in")

    private fun norm(host: String?): String =
        host.orEmpty().trim().lowercase(java.util.Locale.US).removePrefix("www.").removePrefix("m.")

    fun isNativeHost(host: String?): Boolean {
        val h = norm(host)
        if (h.isEmpty()) return false
        if (h in EXACT_NATIVE_DARK_HOSTS) return true
        return NATIVE_DARK_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    fun needsReloadOnFlip(host: String?): Boolean {
        val h = norm(host)
        if (h.isEmpty()) return false
        if (h in EXACT_RELOAD_ON_FLIP) return true
        return RELOAD_ON_FLIP.any { h == it || h.endsWith(".$it") }
    }

    fun presetBgHex(presetId: String?): String = when (presetId?.lowercase(java.util.Locale.US)) {
        "oled" -> "#000000"
        "sepia" -> "#1E1710"
        "midnight" -> "#0D1321"
        "softdim" -> "#1C1F26"
        else -> "#181C22"
    }

    fun resolveSurfaceColor(
        sp: android.content.SharedPreferences,
        darkWebEnabled: Boolean,
        presetOverride: String? = null
    ): Int {
        if (!darkWebEnabled) return android.graphics.Color.WHITE
        val cleanOverride = presetOverride?.trim()?.lowercase(java.util.Locale.US)
        val preset = if (!cleanOverride.isNullOrEmpty() && cleanOverride != "auto") {
            cleanOverride
        } else {
            val raw = sp.getString("flutter.darkWebConfig_v2", null)
            if (!raw.isNullOrBlank()) {
                runCatching { org.json.JSONObject(raw).optString("preset", "charcoal") }.getOrDefault("charcoal")
            } else "charcoal"
        }
        return android.graphics.Color.parseColor(presetBgHex(preset))
    }

    fun fastApplyJs(cfgJson: String): String =
        "(function(){try{if(window.__aurexDarkApply){window.__aurexDarkApply($cfgJson);return 1;}}catch(e){}return 0;})()"

    fun standaloneCssJs(enabled: Boolean): String = standaloneCssJs(null, null, enabled)

    fun standaloneCssJs(
        sp: android.content.SharedPreferences?,
        host: String?,
        enabled: Boolean,
        presetOverride: String? = null,
        strategyOverride: String? = null
    ): String {
        val removeJs = "(function(){try{var s=document.getElementById('__axLiteDark');if(s)s.remove();var w=document.getElementById('__axLiteWarm');if(w)w.remove();}catch(e){}})()"
        if (!enabled) {
            return removeJs
        }
        val cleanStrategy = strategyOverride?.trim()?.lowercase(java.util.Locale.US)
        if (cleanStrategy == "native") {
            return removeJs
        }
        val cleanPresetOverride = presetOverride?.trim()?.lowercase(java.util.Locale.US)?.takeIf { it.isNotEmpty() && it != "auto" }
        var resolvedPreset = cleanPresetOverride ?: "charcoal"
        var bg = "#181C22"
        var inv = "0.895"
        var br = 1.0
        var ct = 1.05
        var sep = 0.04
        var gs = 0.0
        var img = 0.90
        var bold = false
        var autoSkip = true
        var forceSiteOverride = false
        var isSepia = false
        val raw = sp?.getString("flutter.darkWebConfig_v2", null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val j = org.json.JSONObject(raw)
                val siteKey = norm(host)
                val rule = j.optJSONObject("siteRules")?.optJSONObject(siteKey)
                val ruleMode = rule?.optString("mode")?.ifBlank { null }
                val mode = ruleMode ?: j.optString("mode", "smart")
                if (cleanStrategy == null && (mode == "off" || mode == "nativeOnly")) {
                    return removeJs
                }
                autoSkip = j.optBoolean("autoSkipDark", true)
                forceSiteOverride = ruleMode == "smart" || ruleMode == "filter"
                val preset = cleanPresetOverride ?: rule?.optString("preset")?.ifBlank { null } ?: j.optString("preset", "charcoal")
                resolvedPreset = preset.lowercase(java.util.Locale.US)
                isSepia = resolvedPreset == "sepia"
                bg = presetBgHex(resolvedPreset)
                inv = when {
                    resolvedPreset == "oled" -> "1.00"
                    isSepia -> "0.90"
                    else -> "0.895"
                }
                br = (rule?.optDouble("brightness", Double.NaN)?.takeIf { !it.isNaN() } ?: j.optDouble("brightness", 1.0)).coerceIn(0.70, 1.20)
                ct = (rule?.optDouble("contrast", Double.NaN)?.takeIf { !it.isNaN() } ?: j.optDouble("contrast", 1.05)).coerceIn(0.85, 1.30)
                val rawSep = (rule?.optDouble("sepia", Double.NaN)?.takeIf { !it.isNaN() } ?: j.optDouble("sepia", 0.04)).coerceIn(0.0, 0.45)
                sep = when {
                    isSepia -> if (rawSep < 0.28) 0.28 else rawSep
                    resolvedPreset == "oled" && rawSep <= 0.05 -> 0.0
                    else -> rawSep
                }
                gs = j.optDouble("grayscale", 0.0).coerceIn(0.0, 1.0)
                val dimOn = j.optBoolean("dimImages", true)
                img = if (dimOn) (rule?.optDouble("imageBrightness", Double.NaN)?.takeIf { !it.isNaN() } ?: j.optDouble("imageBrightness", 0.90)).coerceIn(0.60, 1.0) else 1.0
                bold = j.optBoolean("boldText", false)
            }
        } else if (cleanPresetOverride != null) {
            resolvedPreset = cleanPresetOverride
            isSepia = resolvedPreset == "sepia"
            bg = presetBgHex(resolvedPreset)
            inv = when {
                resolvedPreset == "oled" -> "1.00"
                isSepia -> "0.90"
                else -> "0.895"
            }
            if (isSepia) sep = 0.28 else if (resolvedPreset == "oled") sep = 0.0
        }
        if (cleanStrategy == "force") {
            forceSiteOverride = true
            autoSkip = false
        } else if (cleanStrategy == "smart") {
            autoSkip = true
            forceSiteOverride = false
        }
        val warmOverlayJs = if (isSepia) {
            "var w=document.getElementById('__axLiteWarm');if(!w){w=document.createElement('div');w.id='__axLiteWarm';w.setAttribute('aria-hidden','true');w.style.cssText='position:fixed!important;inset:0!important;pointer-events:none!important;z-index:2147483646!important;background:rgba(255,196,120,0.17)!important;mix-blend-mode:multiply!important;';(document.documentElement||document.body).appendChild(w);}"
        } else {
            "var w=document.getElementById('__axLiteWarm');if(w)w.remove();"
        }
        // For sites with native dark mode (YouTube, GitHub, Google, Reddit, X, etc.),
        // apply accurate Dark / AMOLED / Warm surface CSS without double-inverting.
        if (autoSkip && !forceSiteOverride && isNativeHost(host)) {
            val sf: String
            val cd: String
            val bd: String
            val fg: String
            val mu: String
            when (resolvedPreset) {
                "oled" -> {
                    bg = "#000000"; sf = "#050506"; cd = "#0C0D10"; bd = "#1D2028"; fg = "#F8FAFC"; mu = "#9CA3AF"
                }
                "sepia" -> {
                    bg = "#1E1710"; sf = "#292017"; cd = "#35291D"; bd = "#4A3B2B"; fg = "#F7E7CE"; mu = "#C4AE90"
                }
                else -> {
                    bg = "#181C22"; sf = "#222730"; cd = "#2B313D"; bd = "#3C4454"; fg = "#F0F3F8"; mu = "#AAB4C4"
                }
            }
            val nh = norm(host)
            val isYt = nh == "youtube.com" || nh.endsWith(".youtube.com")
            val nativeCss = if (isYt) {
                ":root,html,html[dark],[dark],body,ytm-app,ytd-app{color-scheme:dark!important;background-color:$bg!important;color:$fg!important;" +
                    "--yt-spec-base-background:$bg!important;--yt-spec-general-background-a:$bg!important;--yt-spec-general-background-b:$sf!important;--yt-spec-general-background-c:$cd!important;" +
                    "--yt-spec-brand-background-solid:$bg!important;--yt-spec-brand-background-primary:$bg!important;--yt-spec-brand-background-secondary:$sf!important;" +
                    "--yt-spec-raised-background:$sf!important;--yt-spec-menu-background:$sf!important;--yt-spec-text-primary:$fg!important;--yt-spec-text-secondary:$mu!important;" +
                    "--yt-spec-icon-active-other:$fg!important;--yt-spec-icon-inactive:$mu!important;--yt-spec-10-percent-layer:$bd!important;--yt-spec-outline:$bd!important;}" +
                    "ytm-watch,ytm-single-column-watch-next-results-renderer,ytm-item-section-renderer,ytm-section-list-renderer,ytm-browse,ytm-search,ytm-video-with-context-renderer,ytm-compact-video-renderer,ytm-rich-item-renderer,ytm-slim-video-metadata-section-renderer,.watch-below-the-player,.page-container{background-color:$bg!important;color:$fg!important;}" +
                    "ytm-comments-entry-point-header-renderer,.comment-simplebox-renderer,ytm-slim-video-information-renderer,ytm-chip-cloud-chip-renderer[chip-style=\"STYLE_DEFAULT\"]{background-color:$sf!important;color:$fg!important;border-color:$bd!important;}" +
                    "ytm-mobile-topbar-renderer,header.mobile-topbar-header,.mobile-topbar-header,ytm-header-bar,ytm-pivot-bar-renderer,ytm-pivot-bar-item-renderer,ytm-chip-cloud-renderer,.chip-bar{background-color:$bg!important;color:$fg!important;border-color:$bd!important;}" +
                    ".mobile-topbar-header .searchbox-input,ytm-searchbox input,.ytSearchboxComponentInputBox,ytm-searchbox,yt-searchbox{background-color:$sf!important;color:$fg!important;border-color:$bd!important;}" +
                    ".sbdd_a,.sbdd_b,.sbsb_a,.sbsb_b,.sbsb_c,.sbqs_c,.gstl_50,.ytSearchboxComponentSuggestionsContainer,.ytSuggestionComponentSuggestion,ytm-searchbox-suggestions,[role=\"listbox\"],[role=\"option\"]{background-color:$sf!important;color:$fg!important;border-color:$bd!important;}" +
                    "bottom-sheet-container,ytm-bottom-sheet-renderer,.bottom-sheet-renderer-wrapper,yt-sheet-view-model,yt-list-view-model,yt-list-item-view-model,tp-yt-paper-dialog,dialog{background-color:$sf!important;color:$fg!important;border-color:$bd!important;}" +
                    (if (isSepia) "img,picture{filter:sepia(0.16)!important;}video:fullscreen,:-webkit-full-screen,:-webkit-full-screen video{filter:none!important;}" else "")
            } else {
                ":root{color-scheme:dark!important;--color-canvas-default:$bg!important;--bgColor-default:$bg!important;--bgColor-muted:$sf!important;--color-canvas-subtle:$sf!important;--XHdtze:$bg!important;--m3c2:$sf!important;--m3c5:$cd!important;}" +
                    "html,body{background-color:$bg!important;color:$fg!important;}" +
                    (if (isSepia) "img,picture{filter:sepia(0.16)!important;}video:fullscreen,:-webkit-full-screen,:-webkit-full-screen video{filter:none!important;}" else "")
            }
            val ytDarkAttr = if (isYt) "document.documentElement.setAttribute('dark','');" else ""
            val escapedNative = org.json.JSONObject.quote(nativeCss)
            return "(function(){try{$ytDarkAttr var s=document.getElementById('__axLiteDark');if(!s){s=document.createElement('style');s.id='__axLiteDark';}s.textContent=$escapedNative;(document.documentElement||document.head).appendChild(s);$warmOverlayJs}catch(e){}})()"
        }
        val sepPart = if (sep > 0.01) " sepia(${String.format(java.util.Locale.US, "%.2f", sep)})" else ""
        val gsPart = if (gs > 0.01) " grayscale(${String.format(java.util.Locale.US, "%.2f", gs)})" else ""
        val boldPart = if (bold) "p,li,article,td{font-weight:500;}" else ""
        val rootFlt = "invert($inv) hue-rotate(180deg) brightness(${String.format(java.util.Locale.US, "%.2f", br)}) contrast(${String.format(java.util.Locale.US, "%.2f", ct)})$sepPart$gsPart"
        val imgWarm = if (isSepia) " sepia(0.10)" else ""
        val imgFlt = "invert(1) hue-rotate(180deg) brightness(${String.format(java.util.Locale.US, "%.2f", img)}) contrast(1.03)$imgWarm"
        val ytHeaderFix = if (norm(host).let { it == "youtube.com" || it.endsWith(".youtube.com") }) {
            "ytm-mobile-topbar-renderer,header.mobile-topbar-header,.mobile-topbar-header,ytm-pivot-bar-renderer,ytm-chip-cloud-renderer{background:$bg!important;color:#f1f1f1!important;}"
        } else ""
        val css = ":root{color-scheme:dark!important;background:$bg!important;filter:$rootFlt!important;}" +
            "body{background:#ffffff;}" +
            "img,video,canvas,iframe,embed,object,svg image,[role=\"img\"],[style*=\"background-image:url\"],[style*=\"background-image: url\"]{filter:$imgFlt!important;}" +
            "picture img,picture video,svg image img,[style*=\"background-image\"] img,video:fullscreen,:-webkit-full-screen,:-webkit-full-screen video{filter:none!important;}" +
            ytHeaderFix +
            boldPart
        val skipDarkGuard = if (autoSkip && !forceSiteOverride) {
            "var bd=document.body,de=document.documentElement,ex=document.getElementById('__axLiteDark');" +
            "var was=ex?ex.disabled:false;if(ex)ex.disabled=true;" +
            "var isDark=false;try{" +
            "var mc=document.querySelector('meta[name=\"color-scheme\"]');" +
            "if(mc&&/^\\s*dark\\s*$/i.test(mc.getAttribute('content')||''))isDark=true;" +
            "if(!isDark){var tg=[bd,de];for(var i=0;i<tg.length;i++){if(!tg[i])continue;var m=getComputedStyle(tg[i]).backgroundColor.match(/rgba?\\(\\s*(\\d+),\\s*(\\d+),\\s*(\\d+)(?:,\\s*([\\d.]+))?\\s*\\)/);if(m){var a=m[4]!==undefined?parseFloat(m[4]):1;if(a>=0.5){var lum=(0.2126*(+m[1])+0.7152*(+m[2])+0.0722*(+m[3]))/255;if(lum<0.28)isDark=true;break;}}}}" +
            "}catch(_){}finally{if(ex)ex.disabled=was;}" +
            "if(isDark){if(ex)ex.remove();return;}"
        } else ""
        return "(function(){try{$skipDarkGuard" +
            "var id='__axLiteDark',s=document.getElementById(id);" +
            "if(!s){s=document.createElement('style');s.id=id;(document.head||document.documentElement).appendChild(s);}" +
            "s.textContent=${org.json.JSONObject.quote(css)};}catch(e){}})()"
    }
}

enum class BlockCategory(val label: String) {
    AD("Ad"),
    TRACKER("Tracker"),
    POPUP("Popup"),
    BADWARE("Threat")
}

private val HANDS_OFF_DOMAINS = arrayOf(
    "instagram.com", "instagr.am", "cdninstagram.com", "fbcdn.net",
    "facebook.com", "fb.com", "fb.me", "fb.watch", "fbsbx.com",
    "meta.com", "threads.net", "threads.com", "messenger.com",
    "whatsapp.com", "wa.me",
    "tiktok.com", "tiktokv.com", "tiktokcdn.com", "tiktokcdn-us.com",
    "byteoversea.com", "ibytedtos.com", "muscdn.com",
    "snapchat.com", "snap.com", "sc-cdn.net",
    "linkedin.com", "licdn.com",
    "discord.com", "discordapp.com", "discordapp.net",
    "telegram.org"
)

private val META_CDN_DOMAINS = arrayOf(
    "instagram.com", "instagr.am", "cdninstagram.com", "fbcdn.net"
)

private val NO_COOKIE_REPLAY_DOMAINS = arrayOf(
    "x.com", "twitter.com", "twimg.com", "t.co",
    "reddit.com", "redd.it", "redditstatic.com", "redditmedia.com",
    "pinterest.com", "pinimg.com",
    "twitch.tv", "quora.com", "tumblr.com", "bsky.app", "mastodon.social"
)

private val FP_EXEMPT_DOMAINS = arrayOf(
    "google.com", "google.co.in", "youtube.com", "github.com", "gitlab.com",
    "chatgpt.com", "openai.com", "claude.ai", "anthropic.com",
    "apple.com", "icloud.com", "microsoft.com", "live.com", "microsoftonline.com",
    "imdb.com", "amazon.in", "amazon.com", "primevideo.com", "netflix.com",
    "hotstar.com", "jiocinema.com", "flipkart.com", "spotify.com",
    "mercadolibre.com", "mercadolibre.com.ar", "mercadolibre.com.mx",
    "mercadolibre.com.co", "mercadolibre.cl", "mercadolibre.com.pe",
    "mercadolibre.com.uy", "mercadolibre.com.ve", "mercadolibre.com.ec",
    "mercadolivre.com.br", "mercadopago.com", "mercadopago.com.ar",
    "mercadopago.com.mx", "mercadopago.com.br", "mercadopago.com.co",
    "mercadopago.cl", "meli.com",
    "auth0.com", "okta.com", "duosecurity.com", "passkeys.io", "webauthn.io",
    "dropbox.com", "notion.so", "proton.me", "protonmail.com",
    "bitwarden.com", "1password.com",
    "binance.com", "coinbase.com",
    "paypal.com", "stripe.com", "razorpay.com", "paytm.com", "phonepe.com",
    "sbi.co.in", "onlinesbi.sbi", "hdfcbank.com", "icicibank.com",
    "axisbank.com", "kotak.com"
)

private val AUTH_SUBDOMAIN_PREFIXES = arrayOf(
    "accounts.", "account.", "login.", "signin.", "sign-in.", "auth.", "sso.",
    "id.", "oauth.", "verify.", "passkey.", "passkeys.", "webauthn.", "2fa.",
    "mfa.", "security."
)

private fun extractHostPolicyFast(urlOrHost: String?): String {
    val s = urlOrHost?.trim().orEmpty()
    if (s.isEmpty()) return ""
    val sch = s.indexOf("://")
    val start = if (sch >= 0) sch + 3 else 0
    var end = s.length
    for (i in start until end) {
        val c = s[i]
        if (c == '/' || c == '?' || c == '#' || c == ':') { end = i; break }
        if (c == '@') return extractHostPolicyFast(s.substring(i + 1))
    }
    return (if (start == 0 && end == s.length) s else s.substring(start, end)).lowercase(java.util.Locale.US)
}

private fun hostMatchesDomains(urlOrHost: String?, domains: Array<String>): Boolean {
    val h = extractHostPolicyFast(urlOrHost)
    if (h.isEmpty()) return false
    for (d in domains) {
        if (h == d || h.endsWith(".$d")) return true
    }
    return false
}

fun isHandsOffHost(urlOrHost: String?): Boolean = hostMatchesDomains(urlOrHost, HANDS_OFF_DOMAINS)

fun isMetaCdnHost(urlOrHost: String?): Boolean = hostMatchesDomains(urlOrHost, META_CDN_DOMAINS)

fun isNoCookieReplayHost(urlOrHost: String?): Boolean =
    isHandsOffHost(urlOrHost) || hostMatchesDomains(urlOrHost, NO_COOKIE_REPLAY_DOMAINS)

fun isSocialOrAuthFpExemptHost(urlOrHost: String?): Boolean {
    if (isNoCookieReplayHost(urlOrHost) || hostMatchesDomains(urlOrHost, FP_EXEMPT_DOMAINS)) return true
    val h = extractHostPolicyFast(urlOrHost)
    if (h.isEmpty()) return false
    for (p in AUTH_SUBDOMAIN_PREFIXES) {
        if (h.startsWith(p)) return true
    }
    return false
}

/**
 * YouTube-only SponsorBlock engine for Standalone Shortcut WebApps.
 * Full feature, pref-key, HTTP (6-hex SHA-256 prefix via AurexHttp), and m.youtube.com
 * seekbar/skip/toast parity with main Browser's SponsorBlockEngine (sponsor_block.dart).
 * Zero allocations / zero threads / zero JS on any non-YouTube host.
 * Bounded 24-video LRU cache cleared on Activity destroy.
 */
internal object AurexLiteSponsorBlock {
    private const val DEFAULT_SERVER = "https://sponsor.ajay.app"
    private const val FLUTTER_DOUBLE_PREFIX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBEb3VibGUu"
    private const val FLUTTER_LIST_JSON_PREFIX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIGxpc3Qu!"

    private val VID_RE = Regex("^[A-Za-z0-9_-]{11}$")
    private val ALL_CATEGORIES = arrayOf(
        "sponsor", "selfpromo", "interaction", "intro",
        "outro", "preview", "filler", "music_offtopic"
    )
    private val DEFAULT_ACTIONS = mapOf(
        "sponsor" to "skip",
        "selfpromo" to "skip",
        "interaction" to "off",
        "intro" to "off",
        "outro" to "off",
        "preview" to "off",
        "filler" to "off",
        "music_offtopic" to "off",
    )
    private val CAT_META = mapOf(
        "sponsor" to Pair("Sponsor", "#00D400"),
        "selfpromo" to Pair("Self-promotion", "#FFFF00"),
        "interaction" to Pair("Interaction reminder", "#CC00FF"),
        "intro" to Pair("Intermission / Intro", "#00FFFF"),
        "outro" to Pair("Endcards / Credits", "#2B6CFF"),
        "preview" to Pair("Preview / Recap", "#008FD6"),
        "filler" to Pair("Filler tangent", "#7300FF"),
        "music_offtopic" to Pair("Non-music section", "#FF9900"),
    )

    private val sbHttpClient: okhttp3.OkHttpClient by lazy {
        AurexHttp.shared.newBuilder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(7, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    data class FetchResult(val segments: org.json.JSONArray, val ok: Boolean)

    private val cacheLock = Any()
    private val cache = object : java.util.LinkedHashMap<String, org.json.JSONArray>(28, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, org.json.JSONArray>?): Boolean = size > 24
    }
    @Volatile private var lastPrewarmMs: Long = 0L

    fun clearCache() {
        synchronized(cacheLock) { cache.clear() }
    }

    fun isYoutubeHost(urlOrHost: String?): Boolean {
        val h = extractHostPolicyFast(urlOrHost)
        return h == "youtube.com" || h == "youtu.be" || h.endsWith(".youtube.com") || h.endsWith(".youtube-nocookie.com")
    }

    fun extractVideoId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        if (VID_RE.matches(trimmed)) return trimmed
        if (!isYoutubeHost(trimmed)) return null
        val uri = runCatching { android.net.Uri.parse(trimmed) }.getOrNull() ?: return null
        val host = uri.host.orEmpty().lowercase(java.util.Locale.US)
        if (host == "youtu.be") {
            val seg = uri.pathSegments.firstOrNull()?.trim().orEmpty()
            return if (VID_RE.matches(seg)) seg else null
        }
        val v = uri.getQueryParameter("v")?.trim().orEmpty()
        if (VID_RE.matches(v)) return v
        val segs = uri.pathSegments
        if (segs.size >= 2 && (segs[0] == "shorts" || segs[0] == "embed" || segs[0] == "live" || segs[0] == "v")) {
            val id = segs[1].trim()
            if (VID_RE.matches(id)) return id
        }
        return null
    }

    fun isEnabled(sp: android.content.SharedPreferences): Boolean = sp.getBoolean("flutter.sb_enabled", true)

    private fun readFlutterDouble(sp: android.content.SharedPreferences, key: String, fallback: Double): Double {
        return runCatching {
            val raw = sp.all[key]
            when (raw) {
                is Double -> raw
                is Float -> raw.toDouble()
                is Long -> raw.toDouble()
                is Int -> raw.toDouble()
                is String -> {
                    val clean = if (raw.startsWith(FLUTTER_DOUBLE_PREFIX)) raw.removePrefix(FLUTTER_DOUBLE_PREFIX) else raw
                    clean.toDoubleOrNull() ?: fallback
                }
                else -> fallback
            }
        }.getOrDefault(fallback)
    }

    private fun readAllowlistedChannels(sp: android.content.SharedPreferences): org.json.JSONArray {
        val out = org.json.JSONArray()
        runCatching {
            val raw = sp.getString("flutter.sb_allow_channels", null) ?: return@runCatching
            if (raw.startsWith(FLUTTER_LIST_JSON_PREFIX)) {
                val arr = org.json.JSONArray(raw.removePrefix(FLUTTER_LIST_JSON_PREFIX))
                for (i in 0 until arr.length()) {
                    val norm = arr.optString(i).trim().trimStart('@').lowercase(java.util.Locale.US)
                    if (norm.isNotEmpty()) out.put(norm)
                }
            }
        }
        return out
    }

    private fun readActions(sp: android.content.SharedPreferences): Map<String, String> {
        val out = HashMap(DEFAULT_ACTIONS)
        val raw = sp.getString("flutter.sb_actions", null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val obj = org.json.JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k).trim().lowercase(java.util.Locale.US)
                    if (v == "skip" || v == "manual" || v == "show" || v == "off") out[k] = v
                }
            }
        }
        return out
    }

    private fun resolveServer(sp: android.content.SharedPreferences): String =
        sp.getString("flutter.sb_server", null)?.trim()?.trimEnd('/')
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: DEFAULT_SERVER

    fun prewarm(sp: android.content.SharedPreferences) {
        if (!isEnabled(sp)) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPrewarmMs < 90_000L) return
        lastPrewarmMs = now
        val server = resolveServer(sp)
        Thread({
            runCatching {
                val req = okhttp3.Request.Builder()
                    .url("$server/api/status")
                    .head()
                    .header("User-Agent", "AurexBrowser/1.0 (Android)")
                    .build()
                sbHttpClient.newCall(req).execute().close()
            }
        }, "ax-wa-sb-warm").apply { isDaemon = true; start() }
    }

    fun recordSkip(sp: android.content.SharedPreferences, secondsSaved: Double) {
        runCatching {
            val prevCount = (sp.all["flutter.sb_count"] as? Number)?.toLong() ?: 0L
            val prevSaved = readFlutterDouble(sp, "flutter.sb_saved", 0.0)
            val addSec = secondsSaved.coerceIn(0.0, 1800.0)
            sp.edit()
                .putLong("flutter.sb_count", prevCount + 1L)
                .putString("flutter.sb_saved", "$FLUTTER_DOUBLE_PREFIX${prevSaved + addSec}")
                .apply()
        }
    }

    private fun filterAndSortRaw(rawList: org.json.JSONArray, minDur: Double): org.json.JSONArray {
        val seen = HashSet<String>()
        val items = ArrayList<Pair<Double, org.json.JSONObject>>()
        for (i in 0 until rawList.length()) {
            val s = rawList.optJSONObject(i) ?: continue
            val seg = s.optJSONArray("segment") ?: continue
            if (seg.length() < 2) continue
            val start = seg.optDouble(0, -1.0)
            val end = seg.optDouble(1, -1.0)
            if (start < 0.0 || end - start < minDur) continue
            val uuid = s.optString("UUID").ifBlank { "${start}_$end" }
            if (!seen.add(uuid)) continue
            items.add(start to s)
        }
        items.sortBy { it.first }
        val out = org.json.JSONArray()
        for ((_, obj) in items) out.put(obj)
        return out
    }

    fun fetchRawSegments(sp: android.content.SharedPreferences, videoId: String): FetchResult {
        if (!VID_RE.matches(videoId)) return FetchResult(org.json.JSONArray(), ok = true)
        synchronized(cacheLock) { cache[videoId]?.let { return FetchResult(it, ok = true) } }
        val empty = org.json.JSONArray()
        val actions = readActions(sp)
        val activeCats = ALL_CATEGORIES.filter { (actions[it] ?: "off") != "off" }
        if (activeCats.isEmpty()) return FetchResult(empty, ok = true)
        val minDur = readFlutterDouble(sp, "flutter.sb_min_dur", 1.0).coerceIn(0.5, 15.0)
        return runCatching {
            val server = resolveServer(sp)
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(videoId.toByteArray(Charsets.UTF_8))
            // 6-hex-char SHA-256 prefix (3 bytes): ~256x smaller payload while preserving k-anonymity
            val prefix = String.format(java.util.Locale.US, "%02x%02x%02x", digest[0], digest[1], digest[2])
            val catsJson = org.json.JSONArray(activeCats).toString()
            val catsParam = java.net.URLEncoder.encode(catsJson, "UTF-8")
            val endpoint = "$server/api/skipSegments/$prefix?categories=$catsParam"
            val req = okhttp3.Request.Builder()
                .url(endpoint)
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", "AurexBrowser/1.0 (Android)")
                .build()
            sbHttpClient.newCall(req).execute().use { resp ->
                val code = resp.code
                if (code == 404) {
                    synchronized(cacheLock) { cache[videoId] = empty }
                    return@runCatching FetchResult(empty, ok = true)
                }
                if (code == 200) {
                    val body = resp.body?.string().orEmpty()
                    val arr = org.json.JSONArray(body)
                    var matched: org.json.JSONArray? = null
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val itemId = item.optString("videoID")
                        val rawSegs = item.optJSONArray("segments") ?: empty
                        if (itemId == videoId) {
                            matched = filterAndSortRaw(rawSegs, minDur)
                        } else if (VID_RE.matches(itemId)) {
                            val parsedOther = filterAndSortRaw(rawSegs, minDur)
                            synchronized(cacheLock) {
                                if (!cache.containsKey(itemId)) cache[itemId] = parsedOther
                            }
                        }
                    }
                    val finalSegs = matched ?: empty
                    synchronized(cacheLock) { cache[videoId] = finalSegs }
                    return@runCatching FetchResult(finalSegs, ok = true)
                }
                if (code >= 500) {
                    val directReq = okhttp3.Request.Builder()
                        .url("$server/api/skipSegments?videoID=$videoId&categories=$catsParam")
                        .get()
                        .header("Accept", "application/json")
                        .header("User-Agent", "AurexBrowser/1.0 (Android)")
                        .build()
                    sbHttpClient.newCall(directReq).execute().use { resp2 ->
                        if (resp2.code == 404) {
                            synchronized(cacheLock) { cache[videoId] = empty }
                            return@runCatching FetchResult(empty, ok = true)
                        }
                        if (resp2.code == 200) {
                            val parsed = filterAndSortRaw(org.json.JSONArray(resp2.body?.string().orEmpty()), minDur)
                            synchronized(cacheLock) { cache[videoId] = parsed }
                            return@runCatching FetchResult(parsed, ok = true)
                        }
                    }
                }
                FetchResult(empty, ok = false)
            }
        }.getOrElse { FetchResult(empty, ok = false) }
    }

    const val CLEAR_JS =
        "(function(){try{" +
            "window.__axSbId='';window.__axSbSegs=[];window.__axSbDone={};window.__axSbJsActive=0;" +
            "if(window.__axSbTimer){clearInterval(window.__axSbTimer);window.__axSbTimer=0;}" +
            "if(window.__axSbMut){try{window.__axSbMut.disconnect();}catch(e){}window.__axSbMut=null;}" +
            "var p=document.getElementById('__axSbPill');if(p&&p.parentNode)p.parentNode.removeChild(p);" +
            "var ms=document.querySelectorAll('.__axSbLayer,.__axSbMark');for(var i=0;i<ms.length;i++){ms[i].parentNode&&ms[i].parentNode.removeChild(ms[i]);}" +
        "}catch(e){}})();"

    const val WATCHER_JS =
        "(function(){try{" +
            "var h=(location.hostname||'').toLowerCase();" +
            "if(h!=='youtube.com'&&h!=='youtu.be'&&!h.endsWith('.youtube.com')&&!h.endsWith('.youtube-nocookie.com'))return;" +
            "if(window.__axSbWatch)return;window.__axSbWatch=1;" +
            "var last='';" +
            "function getV(){try{" +
                "var m=location.href.match(/(?:[?&]v=|\\/shorts\\/|\\/live\\/|\\/embed\\/|\\/v\\/|youtu\\.be\\/)([A-Za-z0-9_-]{11})/);" +
                "if(m&&m[1])return m[1];" +
                "var mp=document.getElementById('movie_player');" +
                "if(mp&&typeof mp.getVideoData==='function'){var vd=mp.getVideoData();if(vd&&vd.video_id)return vd.video_id;}" +
            "}catch(e){}return '';}" +
            "function ping(){if(document.hidden)return;var v=getV();if(v!==last){last=v;try{if(window.AurexMedia&&window.AurexMedia.ytVid)window.AurexMedia.ytVid(v);}catch(e){}}}" +
            "['pushState','replaceState'].forEach(function(fn){try{var orig=history[fn];if(typeof orig==='function'){history[fn]=function(){var r=orig.apply(this,arguments);setTimeout(ping,60);return r;};}}catch(e){}});" +
            "window.addEventListener('yt-navigate-finish',function(){setTimeout(ping,80);},true);" +
            "window.addEventListener('yt-page-data-updated',function(){setTimeout(ping,80);},true);" +
            "window.addEventListener('popstate',function(){setTimeout(ping,80);},true);" +
            "setInterval(ping,2500);ping();" +
        "}catch(e){}})();"

    fun buildInjectJs(sp: android.content.SharedPreferences, videoId: String, rawSegs: org.json.JSONArray): String {
        val actions = readActions(sp)
        val toast = sp.getBoolean("flutter.sb_toast", true)
        val bar = sp.getBoolean("flutter.sb_seekbar", true)
        val once = sp.getBoolean("flutter.sb_skip_once", true)
        val shorts = sp.getBoolean("flutter.sb_skip_shorts", true)
        val allowlist = readAllowlistedChannels(sp)
        val segArr = org.json.JSONArray()
        for (i in 0 until rawSegs.length()) {
            val s = rawSegs.optJSONObject(i) ?: continue
            val cat = s.optString("category")
            val act = actions[cat] ?: "off"
            if (act == "off") continue
            val seg = s.optJSONArray("segment") ?: continue
            if (seg.length() < 2) continue
            val start = seg.optDouble(0, -1.0)
            val end = seg.optDouble(1, -1.0)
            if (start < 0.0 || end <= start) continue
            val meta = CAT_META[cat] ?: Pair("Sponsor", "#00D400")
            segArr.put(org.json.JSONObject().apply {
                put("s", start)
                put("e", end)
                put("l", meta.first)
                put("a", act)
                put("c", meta.second)
                put("cat", cat)
                put("u", s.optString("UUID"))
            })
        }
        val vidQ = org.json.JSONObject.quote(videoId)
        val segQ = segArr.toString()
        val optsQ = org.json.JSONObject().apply {
            put("toast", toast)
            put("bar", bar)
            put("once", once)
            put("shorts", shorts)
            put("wl", allowlist)
        }.toString()
        return "(function(){try{" +
            "var vid=$vidQ,segs=$segQ,opts=$optsQ;" +
            "var sameVid=(window.__axSbId===vid);" +
            "window.__axSbId=vid;window.__axSbSegs=segs;window.__axSbOpts=opts;" +
            "if(!sameVid){window.__axSbDone={};window.__axSbUndo=null;window.__axSbManIdx=-1;}" +
            "else{window.__axSbDone=window.__axSbDone||{};}" +
            "window.__axSbBarSig='';window.__axSbJsActive=1;" +
            "if(!sameVid){var oldP=document.getElementById('__axSbPill');if(oldP&&oldP.parentNode)oldP.parentNode.removeChild(oldP);}" +
            "var oldM=document.querySelectorAll('.__axSbLayer,.__axSbMark');for(var j=0;j<oldM.length;j++){oldM[j].parentNode&&oldM[j].parentNode.removeChild(oldM[j]);}" +
            "if(window.__axSbHooked){" +
            " if(window.__axSbEnsureMut)window.__axSbEnsureMut();" +
            " if(!window.__axSbTimer&&(window.__axSbGuardedTick||window.__axSbTick))window.__axSbTimer=setInterval(window.__axSbGuardedTick||window.__axSbTick,350);" +
            " if(window.__axSbRepaint)window.__axSbRepaint();" +
            " if(window.__axSbTick)window.__axSbTick();" +
            " return;" +
            "}" +
            "window.__axSbHooked=1;" +
            "function getVid(){" +
            " try{" +
            "  var m=location.href.match(/(?:[?&]v=|\\/shorts\\/|\\/live\\/|\\/embed\\/|\\/v\\/|youtu\\.be\\/)([A-Za-z0-9_-]{11})/);" +
            "  if(m&&m[1])return m[1];" +
            "  var mp=document.getElementById('movie_player');" +
            "  if(mp&&typeof mp.getVideoData==='function'){var vd=mp.getVideoData();if(vd&&vd.video_id)return vd.video_id;}" +
            "  var ipr=window.ytInitialPlayerResponse;" +
            "  if(ipr&&ipr.videoDetails&&ipr.videoDetails.videoId)return ipr.videoDetails.videoId;" +
            " }catch(e){}" +
            " return '';" +
            "}" +
            "function fmtDur(sec){" +
            " var s=Math.max(1,Math.round(sec||0));" +
            " if(s<60)return s+'s';" +
            " var m=Math.floor(s/60),r=s%60;" +
            " return r===0?(m+'m'):(m+'m '+r+'s');" +
            "}" +
            "function isWhitelisted(){" +
            " try{" +
            "  var o=window.__axSbOpts;if(!o||!o.wl||!o.wl.length)return false;" +
            "  var cands=[];" +
            "  var sels=['ytm-slim-owner-renderer a[href*=\"/@\"]','ytd-channel-name a','a[href*=\"/@\"]','ytm-slim-owner-renderer .slim-owner-channel-name','.ytm-slim-owner-channel-name'];" +
            "  for(var i=0;i<sels.length;i++){" +
            "   var el=document.querySelector(sels[i]);if(!el)continue;" +
            "   var txt=(el.textContent||'').trim().toLowerCase().replace(/^@/,'');" +
            "   if(txt)cands.push(txt);" +
            "   var href=(el.getAttribute('href')||'').toLowerCase();" +
            "   var hm=href.match(/\\/@([^/?#]+)/);" +
            "   if(hm&&hm[1])cands.push(hm[1]);" +
            "  }" +
            "  for(var a=0;a<o.wl.length;a++){" +
            "   var w=o.wl[a];" +
            "   for(var b=0;b<cands.length;b++){" +
            "    if(cands[b]===w||cands[b].indexOf(w)>=0)return true;" +
            "   }" +
            "  }" +
            " }catch(e){}" +
            " return false;" +
            "}" +
            "function activeVideo(){" +
            " var list=document.querySelectorAll('video.html5-main-video,video');" +
            " if(!list.length)return null;" +
            " var best=null;" +
            " for(var i=0;i<list.length;i++){" +
            "  var v=list[i];" +
            "  if(!v||!isFinite(v.currentTime))continue;" +
            "  var r=v.getBoundingClientRect();" +
            "  var vis=r.width>20&&r.height>20&&r.bottom>0&&r.top<(window.innerHeight||900);" +
            "  if(!v.paused&&!v.ended&&vis)return v;" +
            "  if(!v.paused&&!v.ended&&!best)best=v;" +
            " }" +
            " if(best)return best;" +
            " for(var j=0;j<list.length;j++){" +
            "  var v2=list[j],r2=v2.getBoundingClientRect();" +
            "  if(r2.width>20&&r2.height>20&&isFinite(v2.currentTime))return v2;" +
            " }" +
            " return list[0];" +
            "}" +
            "function seekTo(v,t){" +
            " var mp=document.getElementById('movie_player');" +
            " try{" +
            "  if(mp&&typeof mp.seekTo==='function')mp.seekTo(t,true);" +
            "  if(v&&Math.abs((v.currentTime||0)-t)>0.6)v.currentTime=t;" +
            " }catch(e){try{if(v)v.currentTime=t;}catch(e2){}}" +
            "}" +
            "function hidePill(){" +
            " var p=document.getElementById('__axSbPill');" +
            " if(p&&p.parentNode)p.parentNode.removeChild(p);" +
            "}" +
            "function showPill(titleText,durText,btnText,colorHex,onClick,onDismiss){" +
            " hidePill();" +
            " if(window.__lqPipOn)return;" +
            " var col=colorHex||'#00D400';" +
            " var wrap=document.createElement('div');" +
            " wrap.id='__axSbPill';" +
            " wrap.style.cssText='position:fixed;left:12px;bottom:84px;z-index:2147483645;display:flex;align-items:center;gap:6px;max-width:calc(100vw - 24px);padding:6px 8px 6px 11px;border-radius:999px;border:1px solid rgba(255,255,255,0.20);background:rgba(16,19,28,0.88);color:#fff;font:600 12px/1.15 -apple-system,BlinkMacSystemFont,Roboto,sans-serif;box-shadow:0 8px 22px rgba(0,0,0,0.42);backdrop-filter:blur(16px);-webkit-backdrop-filter:blur(16px);';" +
            " var dot=document.createElement('span');" +
            " dot.style.cssText='width:7px;height:7px;border-radius:999px;background:'+col+';box-shadow:0 0 6px '+col+';flex-shrink:0;';" +
            " var txt=document.createElement('span');" +
            " txt.style.cssText='white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:175px;letter-spacing:-0.1px;';" +
            " txt.textContent=titleText+(durText?(' \\u00B7 '+durText):'');" +
            " var act=document.createElement('button');" +
            " act.type='button';" +
            " act.textContent=btnText;" +
            " act.style.cssText='appearance:none;border:1px solid '+col+';background:rgba(255,255,255,0.12);color:#fff;font:700 11.5px/1 -apple-system,BlinkMacSystemFont,Roboto,sans-serif;padding:4px 9px;border-radius:999px;flex-shrink:0;cursor:pointer;';" +
            " act.addEventListener('click',function(ev){ev.preventDefault();ev.stopPropagation();onClick();},true);" +
            " var sx=0;" +
            " wrap.addEventListener('touchstart',function(ev){if(ev.touches&&ev.touches[0])sx=ev.touches[0].clientX;},{passive:true});" +
            " wrap.addEventListener('touchend',function(ev){var t=ev.changedTouches&&ev.changedTouches[0];if(t&&Math.abs(t.clientX-sx)>36){hidePill();if(onDismiss)onDismiss();}},{passive:true});" +
            " wrap.appendChild(dot);wrap.appendChild(txt);wrap.appendChild(act);" +
            " (document.body||document.documentElement).appendChild(wrap);" +
            "}" +
            "function findAllVisibleBars(){" +
            " var sels=['.ytProgressBarLineProgressBarLine','.ytChapteredProgressBarChapteredPlayerBarRenderer','.ytPlayerProgressBarProgressBar','.progress-bar-line','.ytm-progress-bar-line','.ytp-progress-list','.ytp-chapters-container','.ytp-progress-bar','.ytProgressBarLineHost','.ytPlayerProgressBarDragContainer','.ytPlayerProgressBarHost','yt-progress-bar-line','yt-progress-bar','ytm-progress-bar'];" +
            " var out=[],seen=[];" +
            " function pushCand(el){" +
            "  if(!el||seen.indexOf(el)>=0)return;" +
            "  var cs=getComputedStyle(el);" +
            "  if(cs.display==='none')return;" +
            "  var r=el.getBoundingClientRect();" +
            "  var h=r.height;" +
            "  if(r.width>=40&&h<0.5){" +
            "   var bg=el.querySelector('.progress-bar-background,.ytProgressBarLineProgressBarBackground,.ytProgressBarLineProgressBarPlayed,.progress-bar-played');" +
            "   if(bg){var br=bg.getBoundingClientRect();if(br.width>=40&&br.height>=1)h=br.height;}" +
            "  }" +
            "  if(r.width<40||h<0.5||h>72)return;" +
            "  seen.push(el);out.push({el:el,h:h,w:r.width});" +
            " }" +
            " for(var i=0;i<sels.length;i++){var ns=document.querySelectorAll(sels[i]);for(var j=0;j<ns.length;j++)pushCand(ns[j]);}" +
            " var bgs=document.querySelectorAll('.progress-bar-background,.ytProgressBarLineProgressBarBackground');" +
            " for(var bi=0;bi<bgs.length;bi++){if(bgs[bi]&&bgs[bi].parentElement)pushCand(bgs[bi].parentElement);}" +
            " if(!out.length){" +
            "  var sliders=document.querySelectorAll('[role=\"slider\"], ytm-progress-bar, yt-progress-bar, .ytm-progress-bar');" +
            "  for(var k=0;k<sliders.length;k++){" +
            "   var sl=sliders[k];if(!sl)continue;" +
            "   if(getComputedStyle(sl).display==='none')continue;" +
            "   var sr=sl.getBoundingClientRect();" +
            "   if(sr.width<40||sr.height<1||sr.height>80)continue;" +
            "   var best=sl,bestH=sr.height;" +
            "   var kids=sl.querySelectorAll('div, span, yt-progress-bar-line');" +
            "   for(var c=0;c<kids.length;c++){var kr=kids[c].getBoundingClientRect();if(kr.width>=sr.width*0.65&&kr.height>=2&&kr.height<=14&&kr.height<=bestH){best=kids[c];bestH=kr.height;}}" +
            "   if(seen.indexOf(best)<0){seen.push(best);out.push({el:best,h:bestH,w:sr.width});}" +
            "  }" +
            " }" +
            " if(!out.length)return [];" +
            " out.sort(function(a,b){var aT=(a.h<=12)?0:1,bT=(b.h<=12)?0:1;if(aT!==bT)return aT-bT;return b.w-a.w;});" +
            " var chosen=[];" +
            " for(var x=0;x<out.length;x++){" +
            "  var cand=out[x].el,nested=false;" +
            "  for(var y=0;y<chosen.length;y++){if(chosen[y].el.contains(cand)||cand.contains(chosen[y].el)){nested=true;break;}}" +
            "  if(!nested)chosen.push(out[x]);" +
            " }" +
            " return chosen;" +
            "}" +
            "function parseTimeTxt(t){if(!t)return 0;var m=String(t).trim().match(/(\\d+):(\\d{2})(?::(\\d{2}))?/);if(!m)return 0;return m[3]!==undefined?(+m[1]*3600 + +m[2]*60 + +m[3]):(+m[1]*60 + +m[2]);}" +
            "function resolveDuration(v){" +
            " if(v&&isFinite(v.duration)&&v.duration>0)return v.duration;" +
            " try{var mp=document.getElementById('movie_player');if(mp&&typeof mp.getDuration==='function'){var md=mp.getDuration();if(isFinite(md)&&md>0)return md;}}catch(e){}" +
            " try{var ipr=window.ytInitialPlayerResponse;if(ipr&&ipr.videoDetails&&ipr.videoDetails.videoId===window.__axSbId){var ls=Number(ipr.videoDetails.lengthSeconds);if(isFinite(ls)&&ls>0)return ls;}}catch(e){}" +
            " try{var td=document.querySelector('.time-second,.ytp-time-duration');if(td){var pd=parseTimeTxt(td.textContent);if(pd>0)return pd;}}catch(e){}" +
            " return 0;" +
            "}" +
            "function paintSeekbar(v){" +
            " try{" +
            "  var o=window.__axSbOpts,s=window.__axSbSegs;" +
            "  if(!o||!o.bar||!s||!s.length)return;" +
            "  var dur=resolveDuration(v);if(!isFinite(dur)||dur<=0)return;" +
            "  var bars=findAllVisibleBars();if(!bars.length)return;" +
            "  var sig=window.__axSbId+':'+Math.round(dur)+':'+s.length;" +
            "  var needPaint=false;" +
            "  for(var b=0;b<bars.length;b++){" +
            "   var ex=bars[b].el.querySelector(':scope > .__axSbLayer');" +
            "   if(!ex||bars[b].el.getAttribute('data-ax-sb-sig')!==sig){needPaint=true;break;}" +
            "   if(bars[b].el.lastElementChild!==ex)bars[b].el.appendChild(ex);" +
            "  }" +
            "  if(!needPaint&&window.__axSbBarSig===sig)return;" +
            "  window.__axSbBarSig=sig;" +
            "  for(var b2=0;b2<bars.length;b2++){" +
            "   var bar=bars[b2].el,barH=bars[b2].h;" +
            "   var oldL=bar.querySelectorAll('.__axSbLayer,.__axSbMark');" +
            "   for(var i=0;i<oldL.length;i++){oldL[i].parentNode&&oldL[i].parentNode.removeChild(oldL[i]);}" +
            "   var bcs=getComputedStyle(bar);" +
            "   if(bcs.position==='static')bar.style.setProperty('position','relative','important');" +
            "   if(bcs.display==='inline')bar.style.setProperty('display','block','important');" +
            "   bar.setAttribute('data-ax-sb-sig',sig);" +
            "   var layer=document.createElement('div');" +
            "   layer.className='__axSbLayer sb-ax-layer';layer.setAttribute('data-ax-sb','1');" +
            "   var vPos=barH>10?'top:50%!important;transform:translateY(-50%)!important;height:4px!important;':'top:0!important;bottom:0!important;height:100%!important;min-height:3px!important;';" +
            "   layer.style.cssText='position:absolute!important;left:0!important;right:0!important;width:100%!important;'+vPos+'pointer-events:none!important;z-index:2147483640!important;overflow:visible!important;display:block!important;visibility:inherit!important;opacity:inherit;background:transparent!important;';" +
            "   for(var k=0;k<s.length;k++){" +
            "    var seg=s[k],col=seg.c||'#00D400';" +
            "    var lPct=Math.max(0,Math.min(100,(seg.s/dur)*100));" +
            "    var wPct=Math.max(0.8,Math.min(100-lPct,((seg.e-seg.s)/dur)*100));" +
            "    var m=document.createElement('div');" +
            "    m.className='__axSbMark sb-ax-mark';m.setAttribute('data-ax-sb','1');" +
            "    m.style.cssText='position:absolute!important;top:0!important;bottom:0!important;left:'+lPct.toFixed(2)+'%!important;width:'+wPct.toFixed(2)+'%!important;min-width:3px!important;background:'+col+'!important;background-color:'+col+'!important;opacity:0.98!important;visibility:inherit!important;display:block!important;pointer-events:none!important;border-radius:2px!important;box-shadow:0 0 0 0.5px rgba(0,0,0,0.45)!important;';" +
            "    layer.appendChild(m);" +
            "   }" +
            "   bar.appendChild(layer);" +
            "  }" +
            " }catch(e){}" +
            "}" +
            "function bindVideoEvents(v){" +
            " if(!v||v.__axSbBound)return;v.__axSbBound=1;" +
            " var onMeta=function(){paintSeekbar(v);requestAnimationFrame(function(){paintSeekbar(v);});};" +
            " v.addEventListener('loadedmetadata',onMeta,true);" +
            " v.addEventListener('loadeddata',onMeta,true);" +
            " v.addEventListener('canplay',onMeta,true);" +
            " v.addEventListener('playing',onMeta,true);" +
            " v.addEventListener('durationchange',onMeta,true);" +
            " v.addEventListener('timeupdate',function(){if(!window.__axSbBarSig)paintSeekbar(v);},true);" +
            "}" +
            "function tick(){" +
            " try{" +
            "  var s=window.__axSbSegs,o=window.__axSbOpts;" +
            "  if(!s||!s.length||!o)return;" +
            "  if(window.__lqPipOn){hidePill();return;}" +
            "  var curId=getVid();" +
            "  if(!curId||!window.__axSbId||curId!==window.__axSbId){hidePill();return;}" +
            "  if(!o.shorts&&location.pathname.indexOf('/shorts/')===0){hidePill();return;}" +
            "  if(isWhitelisted()){hidePill();return;}" +
            "  if(window.__axSbEnsureMut)window.__axSbEnsureMut();" +
            "  var v=activeVideo();" +
            "  if(v)bindVideoEvents(v);" +
            "  paintSeekbar(v);" +
            "  if(!v||!isFinite(v.currentTime)||v.paused||v.ended)return;" +
            "  var now=Date.now();" +
            "  if(window.__axSbUndo&&now>window.__axSbUndo.until){window.__axSbUndo=null;if(window.__axSbManIdx<0)hidePill();}" +
            "  var t=v.currentTime,inMan=-1;" +
            "  for(var i=0;i<s.length;i++){" +
            "   var seg=s[i],k=window.__axSbId+':'+i;" +
            "   if(seg.a==='show')continue;" +
            "   if(t>=seg.s&&t<seg.e-0.35){" +
            "    if(seg.a==='skip'){" +
            "     if(o.once&&window.__axSbDone[k])continue;" +
            "     window.__axSbDone[k]=1;" +
            "     var backTo=seg.s,durS=Math.max(0,seg.e-seg.s);" +
            "     seekTo(v,seg.e);" +
            "     try{if(window.AurexMedia&&window.AurexMedia.sbSkipped)window.AurexMedia.sbSkipped(durS);}catch(e){}" +
            "     if(o.toast){" +
            "      window.__axSbUndo={t:backTo,k:k,until:now+4500};" +
            "      window.__axSbManIdx=-1;" +
            "      showPill('Skipped '+(seg.l||'Sponsor'),fmtDur(durS),'Undo',seg.c,function(){" +
            "       window.__axSbDone[k]=1;window.__axSbUndo=null;hidePill();seekTo(v,backTo);" +
            "      },function(){window.__axSbUndo=null;});" +
            "     }" +
            "     return;" +
            "    }else if(seg.a==='manual'){" +
            "     inMan=i;" +
            "     if(window.__axSbManIdx!==i){" +
            "      window.__axSbManIdx=i;window.__axSbUndo=null;" +
            "      (function(segRef,idxRef){" +
            "       showPill(segRef.l||'Segment',fmtDur(segRef.e-segRef.s),'Skip',segRef.c,function(){" +
            "        window.__axSbDone[window.__axSbId+':'+idxRef]=1;window.__axSbManIdx=-1;hidePill();seekTo(v,segRef.e);" +
            "        try{if(window.AurexMedia&&window.AurexMedia.sbSkipped)window.AurexMedia.sbSkipped(Math.max(0,segRef.e-segRef.s));}catch(e){}" +
            "       },function(){window.__axSbManIdx=-1;});" +
            "      })(seg,i);" +
            "     }" +
            "     break;" +
            "    }" +
            "   }" +
            "  }" +
            "  if(inMan<0&&window.__axSbManIdx>=0){window.__axSbManIdx=-1;if(!window.__axSbUndo)hidePill();}" +
            " }catch(e){}" +
            "}" +
            "var repaint=function(){var v=activeVideo();if(v)bindVideoEvents(v);paintSeekbar(v);};" +
            "window.__axSbTick=tick;window.__axSbRepaint=repaint;" +
            "var mutTm=0;" +
            "function ensureMut(){" +
            " try{" +
            "  var target=document.getElementById('movie_player')||document.querySelector('.html5-video-player')||document.body||document.documentElement;if(!target)return;" +
            "  if(window.__axSbMut&&window.__axSbMutTarget===target)return;" +
            "  if(window.__axSbMut){try{window.__axSbMut.disconnect();}catch(e){}}" +
            "  window.__axSbMut=new MutationObserver(function(){if(document.hidden||mutTm)return;mutTm=setTimeout(function(){mutTm=0;if(!document.hidden)repaint();},250);});" +
            "  window.__axSbMutTarget=target;" +
            "  window.__axSbMut.observe(target,{childList:true,subtree:true});" +
            " }catch(e){}" +
            "}" +
            "window.__axSbEnsureMut=ensureMut;ensureMut();" +
            "if(!document.body){document.addEventListener('DOMContentLoaded',function(){ensureMut();repaint();},{once:true});}" +
            "window.addEventListener('yt-navigate-finish',function(){window.__axSbBarSig='';ensureMut();repaint();requestAnimationFrame(repaint);setTimeout(repaint,120);setTimeout(repaint,320);},true);" +
            "var fastTouch=function(){if(!document.hidden){repaint();setTimeout(repaint,140);}};" +
            "document.addEventListener('pointerdown',fastTouch,true);" +
            "document.addEventListener('click',fastTouch,true);" +
            "repaint();requestAnimationFrame(repaint);setTimeout(repaint,90);setTimeout(repaint,260);setTimeout(repaint,650);tick();" +
            "if(window.__axSbTimer)clearInterval(window.__axSbTimer);" +
            "var burstEnd=Date.now()+2200;" +
            "function guardedTick(){if(document.hidden)return;var v=activeVideo();if(!v||v.paused||v.ended)return;tick();}" +
            "window.__axSbGuardedTick=guardedTick;" +
            "window.__axSbTimer=setInterval(function(){guardedTick();if(Date.now()>burstEnd){clearInterval(window.__axSbTimer);window.__axSbTimer=setInterval(guardedTick,350);}},120);" +
        "}catch(e){}})();"
    }
}
