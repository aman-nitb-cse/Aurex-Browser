package com.aurex.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Locale
import kotlin.math.abs

// Compiled once; building a Regex on every call is wasted work on hot paths.
private val YT_VIDEO_ID_RE = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/live/)([A-Za-z0-9_-]{11})""")
private val VERTICAL_FEED_URL_RE = Regex(
    """^https?://(?:[a-z0-9-]+\.)*(?:(?:youtube(?:-nocookie)?\.com/shorts(?:/|\?|#|$))|(?:instagram\.com/(?:reels?|stories)(?:/|\?|#|$))|(?:facebook\.com/(?:reels?|stories)(?:/|\?|#|$))|(?:tiktok\.com(?:/|\?|#|$))|(?:(?:story\.)?snapchat\.com/(?:spotlight|stories|s/)))""",
    RegexOption.IGNORE_CASE
)

private fun isVerticalSwipeFeedUrl(url: String?): Boolean =
    !url.isNullOrBlank() && VERTICAL_FEED_URL_RE.containsMatchIn(url)
private val IPV4_HOST_RE = Regex("""^(\d{1,3}\.){3}\d{1,3}(:\d+)?(/.*)?$""")

// ── Models ───────────────────────────────────────────────────────────────────

class Tab(val id: Int, val incognito: Boolean) {
    var title by mutableStateOf(if (incognito) "Private tab" else "New tab")
    /** Optional user-defined tab label set via 3-dot -> Rename tab (blank = use live page title). */
    var customTitle by mutableStateOf("")
    val displayTitle: String
        get() = customTitle.ifBlank {
            if (isHome) (if (incognito) "Private tab" else "New tab")
            else title.ifBlank { url }
        }
    var url by mutableStateOf("")
    var progress by mutableFloatStateOf(1f)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var findCurrent by mutableIntStateOf(0)
    var findTotal by mutableIntStateOf(0)
    var favicon by mutableStateOf<Bitmap?>(null)

    /** Colour sampled from this site's theme-color / favicon for the dynamic accent. */

    /** Media discovered through the network layer. */
    val media = mutableStateListOf<String>()
    /** Links a <video> element really loaded, in ANY frame (embed players too): trusted as media even with no file extension. */
    val videoSrcs = HashSet<String>()
    /** Address of the frame that requested a link (its Referer). Hotlink-protected hosts only answer with that one. */
    val mediaRef = HashMap<String, String>()

    /** Set when the page reports that a video/audio element actually started playing. */
    var videoActive by mutableStateOf(false)
    /** A real, visible <video> (not audio, not a hidden preview) is playing right now. Drives PiP. */
    var videoPlaying by mutableStateOf(false)
    /** The same video exists but is paused (PiP stays open and shows a play button). */
    var videoPaused by mutableStateOf(false)
    /** True when the active video actually has audible sound (not muted / not a silent GIF/animation). */
    var videoAudible by mutableStateOf(false)
    /** Duration in seconds of the active video (0 = live or unknown). */
    var videoDurationSec by mutableIntStateOf(0)
    /** Duration in seconds of the active audio stream (0 = live or unknown). */
    var audioDurationSec by mutableIntStateOf(0)
    /**
     * A video is on this page. [videoActive] is only set by the script of the TOP frame; a player inside an <iframe>
     * (most streaming / blog sites) reports through [videoPlaying] / [videoPaused] instead, so all three count.
     */
    val hasVideo: Boolean get() = videoActive || videoPlaying || videoPaused
    /**
     * Epoch-ms when the current video FIRST became stably playing (not an ad thumbnail flip).
     * 0 means not playing. Used by auto-PiP to require ≥3 s of genuine play before entering
     * PiP — this stops YouTube mid-roll ads from firing PiP every time the user leaves the app.
     */
    var videoPlayingStableSince by mutableLongStateOf(0L)
    /** Epoch-ms when playback last stopped; a quick stop/start (buffering, seek, PiP return) keeps the stable clock. */
    var videoStoppedAt = 0L
    /** Universal streaming audio state (Spotify, SoundCloud, JioSaavn, YouTube Music, podcasts, <audio>). */
    var audioPlaying by mutableStateOf(false)
    var audioPaused by mutableStateOf(false)
    var audioPlayingStableSince = 0L
    var audioStoppedAt = 0L
    var mediaHasNext by mutableStateOf(false)
    var mediaTitle by mutableStateOf("")
    var mediaArtist by mutableStateOf("")
    var mediaArtUrl by mutableStateOf("")
    var activeMedia by mutableStateOf<String?>(null)
    /** Which desktop/mobile mode this tab's current page was loaded in (null = Start Page / not yet loaded). */
    var loadedDesktop: Boolean? = null
    /** Which dark-website state this tab's current page was loaded in (null = Start Page / not yet loaded). */
    var loadedDarkWeb: Boolean? = null
    /** Transient in-memory overrides for Private tabs only (never written to SharedPreferences). */
    var privateDesktopOverride by mutableStateOf<Boolean?>(null)
    var privateDarkOverride by mutableStateOf<Boolean?>(null)
    /** Monotonically incremented on EVERY top-level navigation so stale async video snapshots can NEVER taint a new page! */
    var navGen: Long = 0L
    /** One-shot auto-seek + auto-play environment used when resuming a video from Continue Watching in Browser. */
    var pendingResumeVideoMs: Long = -1L
    var pendingResumeSpeed: Float = 1f
    var pendingResumeFullscreen: Boolean = true
    var pendingResumeDesktop: Boolean? = null
    var pendingResumeGen: Long = 0L
    var pendingResumeUntilMs: Long = 0L
    /** Confirmed HLS playlists detected via `#EXTM3U` response inspection (even when disguised without `.m3u8`). */
    val hlsUrls = mutableSetOf<String>()
    /** Confirmed multi-variant `#EXT-X-STREAM-INF` master playlists (always outrank single chunks & trailers). */
    val hlsMasterUrls = mutableSetOf<String>()
    /** Total `#EXTINF` duration (seconds) parsed from media playlists (>0 = known length; distinguishes full episodes from 15s trailers). */
    val hlsDuration = HashMap<String, Int>()
    /** Monotonic detection sequence so the latest played episode wins on SPA streaming sites. */
    val hlsOrder = HashMap<String, Int>()
    /** Live-captured `#EXTM3U` playlist text (handles disguised extensions, one-time tokens & decrypted blob: HLS). */
    val hlsText = LinkedHashMap<String, String>()
    /** Incremented whenever an HLS master/media playlist or inline `#EXTM3U` arrives so InlinePlayer updates qualities immediately. */
    var hlsCatalogVersion by mutableIntStateOf(0)
    /** Network-sniffed subtitle / caption URLs (`.vtt`, `.srt`, `/api/timedtext`) -> referer. */
    val subUrls = LinkedHashMap<String, String>()
    /** Live-intercepted YouTube timedtext payloads (`baseLang|isAuto` -> raw json3/vtt/xml) with valid PO token. */
    val ytSubPayloads = LinkedHashMap<String, String>()
    var ytSubVersion by mutableIntStateOf(0)
    var hlsSeq: Int = 0
    /** Uptime-ms of the last real finger touch on this WebView (keeps legitimate 302/JS app launches working). */
    var lastUserTouchAt: Long = 0L
    /** Last vertical tap coordinate inside the WebView (drives smooth GPU keyboard lift). */
    var lastTouchY: Float = -1f
    var lastTouchViewH: Float = 0f
    /** Pull-to-refresh gesture progress (0f = idle, >= 1f = armed to reload). */
    var ptrProgress by mutableFloatStateOf(0f)
    /** True briefly after a pull-to-refresh release while the page starts reloading. */
    var ptrRefreshing by mutableStateOf(false)
    /** Set by EARLY_TOUCH_JS on touchstart when the touched element is inside an inner scroll container, zoomed viewport, modal, map, or slider. */
    @Volatile var ptrDomBlocked: Boolean = false
    /** Native WebView zoom tracking so pinch-zoomed panning never triggers pull-to-refresh. */
    @Volatile var webBaseScale: Float = 0f
    @Volatile var webScale: Float = 0f
    /** IO-thread-safe flag so shouldInterceptRequest never reads Compose SnapshotStateList off main thread. */
    @Volatile var hasGoogleVideo: Boolean = false
    /** True while reloading after a Desktop/Mobile mode flip so HTTP cache is bypassed once and restored on finish. */
    var freshReloadOnce: Boolean = false
    /** One-shot cached back navigation: restores normal cacheMode on next onPageFinished/Error. */
    var restoreCacheOnFinish: Boolean = false
    /** Last playing video's intrinsic size and on-page bounds (0..1 fractions). */
    var videoWidth by mutableIntStateOf(0)
    var videoHeight by mutableIntStateOf(0)
    var videoRectLeft by mutableFloatStateOf(0f)
    var videoRectTop by mutableFloatStateOf(0f)
    var videoRectRight by mutableFloatStateOf(0f)
    var videoRectBottom by mutableFloatStateOf(0f)

    /** Tab that opened this one through window.open (so closing it returns there). */
    var openerId by mutableIntStateOf(-1)
    /** Until this time a window opened by a page is vetted against the ad lists. */
    var popupGuardUntil = 0L
    /** Host of the page that opened this window (the source of its first jump, see PopupGuard). */
    var openerHost = ""
    /** A window a page opened that is still hidden: it is shown once its first address passed the guard (no flash-and-vanish). */
    var hiddenPopup by mutableStateOf(false)
    /**
     * Addresses of pages in this tab's history that sent the tab on by themselves, without a tap (auto-redirect pages).
     * Back skips them (like Chrome's history-manipulation intervention), otherwise back lands on the page that
     * redirects again and the user is stuck.
     */
    val autoRedirectUrls = HashSet<String>()
    /** Set when the tab goes back to the start screen: the blank page's history is wiped so Back cannot ping-pong into the old page. */
    var wipeHistoryOnBlank = false

    /** Compose state so waking a hibernated tab attaches its fresh WebView immediately in WebHost. */
    var web by mutableStateOf<WebView?>(null)
    /** Restored or hibernated tab whose page reloads cleanly when next shown. */
    var pendingUrl: String? = null
    /** Last foreground touch timestamp used for LRU tab hibernation on memory-constrained phones. */
    var lastUsedMs: Long = System.currentTimeMillis()
    /** Pinned tabs stay at the top and are protected from Close All, duplicate merge & auto-close. */
    var pinned by mutableStateOf(false)
    /** Optional TabGroup id (null = ungrouped). */
    var groupId by mutableStateOf<Int?>(null)
    val isHome: Boolean get() = url.isBlank()
    /** True when the tab's WebView has been suspended to save RAM and will wake transparently on tap. */
    val isSleeping: Boolean get() = web == null && !isHome && !pendingUrl.isNullOrBlank()
    /** Requests blocked on this tab's current page (shown in Site Security Sheet). */
    var blockedOnTab by mutableIntStateOf(0)
}

data class TabGroup(
    val id: Int,
    val name: String,
    val color: Int,
    val icon: String = "folder"
)

data class ClosedTab(
    val url: String,
    val title: String,
    val closedAt: Long,
    val groupId: Int? = null
)

data class SavedSession(
    val id: Long,
    val name: String,
    val tabs: List<Pair<String, String>>,
    val savedAt: Long
)

data class InlineSkipEvent(
    val id: Long,
    val label: String,
    val backToMs: Long,
    val showToast: Boolean
)

data class TabMemStats(
    val activeWebViews: Int,
    val sleepingTabs: Int,
    val totalTabs: Int,
    val appRamMb: Int
)

val TAB_GROUP_COLORS = listOf(
    0xFF0A84FF.toInt(), // Blue
    0xFFBF5AF2.toInt(), // Purple
    0xFFFF375F.toInt(), // Pink
    0xFFFF453A.toInt(), // Red
    0xFFFF9F0A.toInt(), // Orange
    0xFFFFD60A.toInt(), // Yellow
    0xFF30D158.toInt(), // Green
    0xFF64D2FF.toInt()  // Teal
)

val TAB_GROUP_ICONS = listOf("folder", "work", "star", "video", "code", "book", "news", "search")

data class Bookmark(val url: String, val title: String, val time: Long, val folder: String = "")
private val historyEntryIdSeq = java.util.concurrent.atomic.AtomicInteger(1)
data class HistoryEntry(val url: String, val title: String, val time: Long) {
    val id: Int = historyEntryIdSeq.getAndIncrement()
}
data class ScreenshotData(
    val width: Int,
    val height: Int,
    val fullPage: Boolean,
    val title: String,
    val screens: Float = 1f,
    val background: Int = 0xFF10141F.toInt(),
    val sessionDir: java.io.File? = null,
    val strips: List<ShotStrip> = emptyList(),
    val inlineBitmap: Bitmap? = null,
    val readyPngFile: java.io.File? = null
) {
    private val activeExports = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var pendingDispose = false
    private val cleaned = java.util.concurrent.atomic.AtomicBoolean(false)

    fun beginExport(): Boolean {
        if (pendingDispose || cleaned.get()) return false
        activeExports.incrementAndGet()
        if (pendingDispose) {
            endExport()
            return false
        }
        return true
    }

    fun endExport() {
        if (activeExports.decrementAndGet() <= 0 && pendingDispose) {
            performCleanup()
        }
    }

    fun dispose() {
        pendingDispose = true
        if (activeExports.get() <= 0) {
            performCleanup()
        }
    }

    private fun performCleanup() {
        if (!cleaned.compareAndSet(false, true)) return
        inlineBitmap?.let { if (!it.isRecycled) runCatching { it.recycle() } }
        sessionDir?.let { dir ->
            Thread { runCatching { dir.deleteRecursively() } }.apply { isDaemon = true; start() }
        }
    }
}
data class HomeShortcutPrompt(val url: String, val defaultLabel: String, val favicon: Bitmap?)
data class Snack(val id: Long, val text: String, val actionLabel: String? = null, val onAction: (() -> Unit)? = null)
data class JsDialogState(
    val title: String,
    val message: String,
    val defaultValue: String,
    val isPrompt: Boolean,
    /** Small caption under the title ("Website dialog" for pages, the app's own name for app prompts). */
    val source: String = "Website dialog",
    /** Hide the typed text (PIN prompts). */
    val secret: Boolean = false,
    val result: (Boolean, String?) -> Unit
)

data class LinkContextMenuState(
    val tabId: Int,
    val url: String,
    val title: String = "",
    val imageUrl: String? = null
)

/** Everything that can appear as a menu row or be pinned to the menu's quick area. */
enum class MenuAction(val id: String, val label: String) {
    DOWNLOADS("downloads", "Downloads"),
    TABS("tabs", "Tabs"),
    NEW_TAB("newtab", "New tab"),
    PRIVATE("private", "Private tab"),
    BOOKMARK("bookmark", "Bookmark"),
    HISTORY("history", "History"),
    SHARE("share", "Share"),
    FIND("find", "Find in page"),
    HOME("home", "Home"),
    DESKTOP("desktop", "Desktop site"),
    DARKSITE("darksite", "Dark mode"),
    READER("reader", "Reader mode"),
    TTS("tts", "Read aloud"),
    PASSWORDS("passwords", "Passwords"),
    PRINT("print", "Print / PDF"),
    SPLIT("split", "Split screen"),
    ADD_HOME("add_home", "Add to home screen"),
    HIDE_ITEMS("hide_items", "Hide distracting items"),
    SCREENSHOT("screenshot", "Long screenshot"),
    SETTINGS("settings", "Settings");

    companion object {
        fun byId(id: String): MenuAction? = values().firstOrNull { it.id == id }
        val defaultPinned = listOf(
            "newtab", "private", "history",
            "bookmark", "downloads", "find", "desktop", "darksite",
            "hide_items", "share", "reader", "split", "screenshot", "add_home", "passwords", "settings"
        )
    }
}

const val DEFAULT_TOOLBAR_ITEMS = "newtab,tabs,download"

/**
 * Sites Aurex leaves completely alone: no injected scripts (document-start or later), no ad /
 * tracker request filtering, no background look-ups with the account's cookies. Instagram (Meta)
 * checks patched page natives (fetch / XHR / media / visibility APIs) and blocked telemetry, and
 * flags the logged-in account when it sees them.
 */
internal fun isHandsOffHost(urlOrHost: String?): Boolean = hostMatches(urlOrHost, HANDS_OFF_DOMAINS)

/**
 * Instagram's own hosts and Meta's media CDNs only (no Facebook pages / tracker hosts). Used where a REQUEST is
 * judged on its own: a Facebook pixel or SDK on some other website must still be blocked as before.
 */
internal fun isMetaCdnHost(urlOrHost: String?): Boolean = hostMatches(urlOrHost, META_CDN_DOMAINS)

/**
 * The whole Meta family shares one login (Accounts Center, "Continue with Facebook", the same device cookies), and
 * Meta correlates its apps: a flag raised on Facebook or Threads follows the Instagram account. So every Meta
 * site is left alone as a PAGE: no scripts, no bridges, no cookies replayed, real user agent, real visibility.
 */
/**
 * Strict hands-off social accounts: zero JS injection, zero exposed Aurex bridges, zero telemetry/ad blocking,
 * zero synthetic headers, real visibility/focus, and zero external cookie replay.
 * Prevents anti-bot / integrity / automation flags and account bans across Meta, TikTok, Snapchat, LinkedIn,
 * Discord, WhatsApp Web, and Telegram Web.
 */
private val HANDS_OFF_DOMAINS = arrayOf(
    "instagram.com", "instagr.am", "cdninstagram.com", "fbcdn.net",
    "facebook.com", "fb.com", "fb.me", "fb.watch", "fbsbx.com",
    "meta.com", "threads.net", "threads.com", "messenger.com",
    "whatsapp.com", "wa.me",
    "tiktok.com", "tiktokv.com", "tiktokcdn.com", "tiktokcdn-us.com", "byteoversea.com", "ibytedtos.com", "muscdn.com",
    "snapchat.com", "snap.com", "sc-cdn.net",
    "linkedin.com", "licdn.com",
    "discord.com", "discordapp.com", "discordapp.net",
    "telegram.org"
)
private val META_CDN_DOMAINS = arrayOf("instagram.com", "instagr.am", "cdninstagram.com", "fbcdn.net")

/**
 * Extended social & high-security account domains whose session cookies must NEVER be replayed by a second
 * HTTP client (OkHttp / yt-dlp / Downloader / Stream Sniffer), and which must NEVER receive Canvas/WebGL/Audio
 * fingerprint spoofing or fetch/XHR monkey-patching.
 */
private val NO_COOKIE_REPLAY_DOMAINS = arrayOf(
    "x.com", "twitter.com", "twimg.com", "t.co",
    "reddit.com", "redd.it", "redditstatic.com", "redditmedia.com",
    "pinterest.com", "pinimg.com",
    "twitch.tv", "quora.com", "tumblr.com", "bsky.app", "mastodon.social"
)
private val FP_EXEMPT_ACCOUNT_DOMAINS = arrayOf(
    "google.com", "google.co.in", "youtube.com", "github.com", "gitlab.com",
    "chatgpt.com", "openai.com", "claude.ai", "anthropic.com",
    "apple.com", "icloud.com", "microsoft.com", "live.com", "microsoftonline.com",
    "imdb.com", "amazon.in", "amazon.com", "primevideo.com", "netflix.com", "hotstar.com", "jiocinema.com",
    "flipkart.com", "spotify.com",
    "paypal.com", "stripe.com", "razorpay.com", "paytm.com", "phonepe.com",
    "sbi.co.in", "onlinesbi.sbi", "hdfcbank.com", "icicibank.com", "axisbank.com", "kotak.com"
)

internal fun isNoCookieReplayHost(urlOrHost: String?): Boolean =
    isHandsOffHost(urlOrHost) || hostMatches(urlOrHost, NO_COOKIE_REPLAY_DOMAINS)

internal fun isSocialOrAuthFpExemptHost(urlOrHost: String?): Boolean =
    isNoCookieReplayHost(urlOrHost) || hostMatches(urlOrHost, FP_EXEMPT_ACCOUNT_DOMAINS)
private val TRUSTED_DOWNLOAD_DOMAINS = arrayOf(
    "github.com", "githubusercontent.com", "githubassets.com",
    "gitlab.com", "codeberg.org", "bitbucket.org",
    "f-droid.org", "izzysoft.de", "apkmirror.com", "apkpure.com", "apkpure.net",
    "uptodown.com", "sourceforge.net", "orionstore.in", "openapk.net",
    "drive.google.com", "googleusercontent.com", "dropbox.com", "dropboxusercontent.com",
    "mediafire.com", "mega.nz", "telegram.org", "t.me", "whatsapp.com"
)
private fun isTrustedDownloadHost(hostOrUrl: String?): Boolean = hostMatches(hostOrUrl, TRUSTED_DOWNLOAD_DOMAINS)

private fun extractHostFast(urlOrHost: String): String {
    val sch = urlOrHost.indexOf("://")
    val start = if (sch >= 0) sch + 3 else 0
    var end = urlOrHost.length
    var i = start
    while (i < end) {
        val c = urlOrHost[i]
        if (c == '/' || c == '?' || c == '#' || c == ':') { end = i; break }
        if (c == '@') { return extractHostFast(urlOrHost.substring(i + 1)) }
        i++
    }
    return if (start == 0 && end == urlOrHost.length) urlOrHost.lowercase()
    else urlOrHost.substring(start, end).lowercase()
}

private fun hostMatches(urlOrHost: String?, domains: Array<String>): Boolean {
    if (urlOrHost.isNullOrBlank()) return false
    val host = extractHostFast(urlOrHost)
    if (host.isEmpty()) return false
    for (d in domains) if (host == d || host.endsWith(".$d")) return true
    return false
}

/**
 * The ONLY place WebView cookies are read for our own requests (downloads, player, look-ups).
 * Instagram gets none: its session must never be replayed by another client.
 */
internal fun siteCookie(url: String?): String? {
    if (url.isNullOrBlank() || isNoCookieReplayHost(url)) return null
    return runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
}

/** Most controls the toolbar can hold, not counting the 3-dot menu button. */
const val TOOLBAR_MAX_ITEMS = 5

// ── Search engines + scripts ─────────────────────────────────────────────────

/** Desktop-site user agent; the Chrome major version follows the phone's real WebView so it is never stale. */
val DESKTOP_UA: String by lazy {
    val major = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 26)
            android.webkit.WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull()
        else null
    }.getOrNull()?.takeIf { it in 80..400 } ?: 124
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
}

data class SearchEngine(val name: String, val url: String)

val ENGINES = listOf(
    SearchEngine("Google", "https://www.google.com/search?q="),
    SearchEngine("DuckDuckGo", "https://duckduckgo.com/?q="),
    SearchEngine("Brave", "https://search.brave.com/search?q="),
    SearchEngine("Bing", "https://www.bing.com/search?q="),
    SearchEngine("Startpage", "https://www.startpage.com/sp/search?query="),
    SearchEngine("Ecosia", "https://www.ecosia.org/search?q="),
    SearchEngine("Yahoo", "https://search.yahoo.com/search?p=")
)

private const val MEDIA_JS = """(function(){
if(window.__aurexMedia)return;window.__aurexMedia=1;
var seen={};
var JUNK_MEDIA_RE=/(tenor\.com|giphy\.com|gfycat\.com|twimg\.com\/tweet_video|doubleclick\.net|googlesyndication\.com|imasdk\.googleapis\.com|\/(ads|adserver|vast|sfx|ui[-_]?sounds?)\/|[-_\/](sfx|sound[-_]?effect|ui[-_]?sound|click[-_]?sound|notification[-_]?sound|chime|ding|beep|whoosh|sprite|storyboard|hover[-_]?preview|preroll|pre[-_]?roll|midroll|ad[-_]?video|ad[-_]?break|hero[-_]?bg|bg[-_]?video|background[-_]?video|banner[-_]?vid|lottie|sticker|emoji)[-_.\/?])/i;
function isMedia(u){
if(!u||u.indexOf('blob:')===0||u.indexOf('data:')===0)return false;
if(JUNK_MEDIA_RE.test(u))return false;
if(/\.(m3u8|mpd|mp4|webm|mkv|m4v|mov|mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)/i.test(u))return true;
if(/googlevideo\.com\/(videoplayback|api\/manifest)|manifest\.googlevideo\.com/i.test(u))return true;
if(/[?&](mime|type|format)=(video|audio|m3u8|mpd|mp4|webm|mpegurl)/i.test(u))return true;
if(/\.fbcdn\.net\/.+\.(mp4|m4v)/i.test(u))return true;
if(/cdninstagram\.com\/.+\.(mp4|m4v)/i.test(u))return true;
return false;
}
function send(u){
try{
if(!isMedia(u))return;
var key=u;
if(u.indexOf('googlevideo.com/videoplayback')>-1){
key='gv:'+((u.match(/[?&]id=([^&]+)/)||[])[1]||'')+':'+((u.match(/[?&]itag=(\d+)/)||[])[1]||'');
}
if(seen[key])return;
seen[key]=1;
if(Object.keys(seen).length>200)seen={};
window.AurexMedia.found(u);
}catch(e){}
}
function isDecorativeMedia(v){
try{
if(!v)return true;
if(v.tagName==='AUDIO'){
var ad=v.duration;
return !!(v.muted||v.volume<0.01||(isFinite(ad)&&ad>0&&ad<3.5));
}
if(v.tagName!=='VIDEO')return true;
var mp=document.getElementById('movie_player')||document.getElementById('shorts-player');
if(mp&&mp.contains&&mp.contains(v)){
if(mp.classList&&(mp.classList.contains('ad-showing')||mp.classList.contains('ad-interrupting')))return true;
return false;
}
if(v.closest&&v.closest('ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player,.vjs-ad-playing,.jw-flag-ads,.ima-ad-container,[class*="ad-container" i],[class*="ad-slot" i]'))return true;
if((v.videoWidth>0&&v.videoWidth<200)||(v.videoHeight>0&&v.videoHeight<140))return true;
var dur=v.duration;
if(isFinite(dur)&&dur>0&&dur<5.0)return true;
var rl=(v.getAttribute('role')||'').toLowerCase();
if(v.getAttribute('aria-hidden')==='true'||rl==='presentation'||rl==='img')return true;
var src=(v.currentSrc||v.getAttribute('src')||'').toLowerCase();
if(src&&/(tenor\.com|giphy\.com|twimg\.com\/tweet_video|lottiefiles\.com|lordicon\.com|doubleclick\.net|googlesyndication\.com|imasdk\.googleapis\.com|\.(?:gif|gifv|apng)(?:[?#]|$))/.test(src))return true;
var inRealP=!!(v.controls||(v.closest&&v.closest('.html5-video-player,.jwplayer,.video-js,.plyr,.artplayer-app,.dplayer,.xgplayer,.shaka-video-container,.clappr-player,[data-plyr],.vjs-tech')));
var silent=!!(v.muted||v.volume<0.01);
var noAudio=(typeof v.webkitAudioDecodedByteCount==='number'&&v.currentTime>1.2&&v.webkitAudioDecodedByteCount===0);
var cid='';
try{var pe=v.parentElement,gp=pe&&pe.parentElement;cid=((typeof v.className==='string'?v.className:'')+' '+(v.id||'')+' '+(pe&&typeof pe.className==='string'?pe.className:'')+' '+(gp&&typeof gp.className==='string'?gp.className:'')).toLowerCase();}catch(ec){}
if(/(?:^|[\s_-])(ad-video|preroll|midroll|sponsor-video)(?:$|[\s_-])/.test(cid))return true;
if(!inRealP&&(silent||noAudio)){
var isBgCover=false;
try{var cs=getComputedStyle(v);isBgCover=(cs.objectFit==='cover'&&(cs.position==='fixed'||cs.position==='absolute'||parseInt(cs.zIndex,10)<0||cs.pointerEvents==='none'));}catch(ecs){}
if(v.loop&&isBgCover)return true;
if(v.loop&&(!isFinite(dur)||dur<=60))return true;
if(isBgCover&&(!isFinite(dur)||dur<=45))return true;
if(/(?:^|[\s_-])(hero|banner|background|bg-?vid|ambient|decorative|showcase|promo|feature-vid|gif|sticker|emoji|avatar|hover|preview|thumb|thumbnail|teaser|spinner|loader)(?:$|[\s_-])/.test(cid)&&(!isFinite(dur)||dur<=60))return true;
if(v.closest&&v.closest('a[href],button,header,nav')&&(!isFinite(dur)||dur<=45))return true;
}
if(isFinite(dur)&&dur>=30&&(!v.videoWidth||(v.videoWidth>=200&&v.videoHeight>=140)))return false;
if(src&&/(?:\/|[-_])(?:bg-?vid|ambient|decorative|spinner|loader|sticker|emoji|hover-?preview)(?:\/|[-_.]|$)/.test(src))return true;
if(v.autoplay&&(silent||noAudio)&&!inRealP&&(v.loop||(isFinite(dur)&&dur>0&&dur<=20)))return true;
if(!(window.__lqPipOn&&v.hasAttribute&&v.hasAttribute('data-lq-pip'))&&(silent||noAudio)&&(!isFinite(dur)||dur<20)&&v.videoWidth<360){
try{if(getComputedStyle(v).pointerEvents==='none')return true;}catch(e){}
}
return false;
}catch(e){return false;}
}
function isAudibleMedia(v){
try{
if(!v||v.muted||v.volume<0.01)return false;
if(v.tagName==='VIDEO'&&typeof v.webkitAudioDecodedByteCount==='number'&&v.currentTime>1.0&&v.webkitAudioDecodedByteCount===0&&(v.loop||!v.controls))return false;
return true;
}catch(e){return false;}
}
function playing(u,t,v){
try{
if(v&&isDecorativeMedia(v))return;
var src = u || (v && (v.currentSrc || v.src)) || window.location.href || 'playing';
var w=0,h=0,r=null,aud=v?isAudibleMedia(v):true,dur=0;
if(v){
var isYtm=location.hostname.toLowerCase()==='music.youtube.com';
var ytmAudio=false;
if(isYtm){
try{
var pl=document.querySelector('ytmusic-player');
var pm=pl?(pl.getAttribute('playback-mode')||''):'';
var ui=pl?(pl.getAttribute('player-ui-state')||''):'';
var si=document.getElementById('song-image');
var siVis=false;
if(si){var ics=getComputedStyle(si),ir=si.getBoundingClientRect();siVis=!!(ics&&ics.display!=='none'&&ics.visibility!=='hidden'&&parseFloat(ics.opacity)>0.4&&ir.width>90&&ir.height>90);}
if(pm==='ATV_PREFERRED'||pm==='AUDIO_ONLY'||ui==='PLAYER_BAR_ONLY'||ui==='MINIPLAYER'||siVis)ytmAudio=true;
}catch(e){}
}
var pureAud=/(spotify\.com|soundcloud\.com|music\.apple\.com|music\.amazon\.|jiosaavn\.com|gaana\.com|wynk\.in|tidal\.com|deezer\.com|pandora\.com|bandcamp\.com|mixcloud\.com)/i.test(location.hostname);
if(v.tagName==='VIDEO'&&!pureAud&&!ytmAudio){
w=v.videoWidth||0;h=v.videoHeight||0;
}
if(isFinite(v.duration)&&v.duration>0)dur=Math.round(v.duration);
try{var b=v.getBoundingClientRect(),iw=window.innerWidth||1,ih=window.innerHeight||1;
r=[b.left/iw,b.top/ih,b.right/iw,b.bottom/ih];}catch(e){}
}
window.AurexMedia.playing(src,t||document.title||'',w||0,h||0,
r?r[0]:0,r?r[1]:0,r?r[2]:0,r?r[3]:0,!!aud,dur);
}catch(e){}
}
function notPlaying(){try{window.AurexMedia.stopped();}catch(e){}}
var resIdx=0,hasPO=false;
try{
new PerformanceObserver(function(l){
var es=l.getEntries();
for(var i=0;i<es.length;i++)send(es[i].name);
}).observe({type:'resource',buffered:true});
hasPO=true;
}catch(e){}
function scanResources(){
try{
var es=performance.getEntriesByType('resource');
if(es.length<resIdx)resIdx=0;
var start=Math.max(resIdx,es.length-220);
for(var i=start;i<es.length;i++)send(es[i].name);
resIdx=es.length;
}catch(e){}
}
function scanPlayerResponse(){
try{
var pr=window.ytInitialPlayerResponse||null;
if(!pr&&window.ytplayer&&window.ytplayer.config)pr=window.ytplayer.config.args&&window.ytplayer.config.args.player_response;
if(typeof pr==='string')pr=JSON.parse(pr);
var sd=pr&&pr.streamingData;if(!sd)return;
(sd.formats||[]).concat(sd.adaptiveFormats||[]).forEach(function(f){
if(f&&f.url)send(f.url);
var sig=f&&(f.signatureCipher||f.cipher);
if(sig){try{var p=new URLSearchParams(sig);var su=p.get('url');if(su)send(decodeURIComponent(su));}catch(e){}}
});
var hls=sd.hlsManifestUrl;if(hls)send(hls);
var dash=sd.dashManifestUrl;if(dash)send(dash);
}catch(e){}
}
var addl=window.__additionalDataLoaded;
if(!addl){
window.__additionalDataLoaded=function(endpoint,data){
try{JSON.stringify(data).replace(/"video_url":"([^"]+)"/g,function(m,u){send(decodeURIComponent(u));});}catch(e){}
};
}
}catch(e){}
}
(function(){
try{
var XHR=XMLHttpRequest.prototype;
var open0=XHR.open,send0=XHR.send;
XHR.open=function(method,url){this.__lqUrl=url;return open0.apply(this,arguments);};
XHR.send=function(){
var self=this,url=String(self.__lqUrl||'');
var isYt=/youtube\.com\/(get_video_info|youtubei\/v1\/player)/i.test(url);
var isIg=/instagram\.com\/(api\/v1\/media|graphql\/query)/i.test(url);
if((isYt||isIg)&&self.addEventListener){
self.addEventListener('load',function(){
try{
if(self.responseType&&self.responseType!=='text')return;
var body=self.responseText;
if(!body)return;
if(isYt){
try{var j=JSON.parse(body);var sd=j&&j.streamingData;
if(sd){(sd.formats||[]).concat(sd.adaptiveFormats||[]).forEach(function(f){if(f&&f.url)send(f.url);});
if(sd.hlsManifestUrl)send(sd.hlsManifestUrl);}
}catch(e){}
body.replace(/url_encoded_fmt_stream_map=([^&]+)/i,function(m,v){
try{decodeURIComponent(v).split(',').forEach(function(s){var p=new URLSearchParams(s);var u=p.get('url');if(u)send(decodeURIComponent(u));});}catch(e){}
});
}
if(isIg){
try{body.replace(/"video_url":"([^"]+)"/g,function(m,u){send(decodeURIComponent(u));});}catch(e){}
}
}catch(ex){}
});
}
return send0.apply(this,arguments);
};
}catch(e){}
})();
(function(){
try{
var origFetch=window.fetch;
window.fetch=function(input,init){
var url=typeof input==='string'?input:(input&&input.url)||'';
var isYt=/youtube\.com\/youtubei\/v1\/player/i.test(url);
var isIg=/instagram\.com\/(api\/v1\/media|graphql\/query)/i.test(url);
var p=origFetch.apply(this,arguments);
if(isYt||isIg){
p.then(function(resp){
try{
if(!resp||!resp.ok)return;
var ct=(resp.headers&&resp.headers.get('content-type'))||'';
if(ct.indexOf('json')<0)return;
resp.clone().text().then(function(body){
if(isYt){try{var j=JSON.parse(body);var sd=j&&j.streamingData;
if(sd){(sd.formats||[]).concat(sd.adaptiveFormats||[]).forEach(function(f){if(f&&f.url)send(f.url);});
if(sd.hlsManifestUrl)send(sd.hlsManifestUrl);}
}catch(e){}}
if(isIg){try{body.replace(/"video_url":"([^"]+)"/g,function(m,u){send(decodeURIComponent(u));});}catch(e){}}
}).catch(function(){});
}catch(e){}
}).catch(function(){});
}
return p;
};
}catch(e){}
})();
var wasActive=false;
function scan(){
if(window.__lqPipOn||document.hidden)return;
document.querySelectorAll('video,audio,source').forEach(function(e){var hostEl=(e.tagName==='SOURCE')?e.parentElement:e;if(hostEl&&isDecorativeMedia(hostEl))return;send(e.currentSrc||e.getAttribute('src')||'');});
if(!hasPO)scanResources();
var active=null;
document.querySelectorAll('video,audio').forEach(function(v){
if(!v.paused&&!v.ended&&v.readyState>=2&&!isDecorativeMedia(v)){
if(!active||isAudibleMedia(v))active=v;
}
});
if(active){wasActive=true;playing(active.currentSrc||active.src||'',document.title||'',active);}
else if(wasActive){wasActive=false;notPlaying();}
}
['play','playing','loadedmetadata','durationchange','volumechange'].forEach(function(ev){
document.addEventListener(ev,function(e){
var v=e.target;
if(v&&(v.tagName==='VIDEO'||v.tagName==='AUDIO')){
if(!isDecorativeMedia(v)){
if(ev!=='volumechange')send(v.currentSrc||v.src||'');
if(ev==='play'||ev==='playing'||(ev==='volumechange'&&!v.paused&&!v.ended&&v.readyState>=2)){
playing(v.currentSrc||v.src,document.title||'',v);
}
}
}
},true);
});
['pause','ended'].forEach(function(ev){
document.addEventListener(ev,function(e){
var v=e.target;
if(v&&(v.tagName==='VIDEO'||v.tagName==='AUDIO')){
setTimeout(function(){
var any=false;
document.querySelectorAll('video,audio').forEach(function(m){if(!m.paused&&!m.ended&&m.readyState>=2&&!isDecorativeMedia(m))any=true;});
if(!any)notPlaying();
},220);
}
},true);
});
document.addEventListener('yt-navigate-finish',function(){setTimeout(scanPlayerResponse,400);},{passive:true});
scanPlayerResponse();scan();setTimeout(scanPlayerResponse,2500);setInterval(function(){if(!document.hidden)scan();},7000);
})()"""

/**
 * Runs before any script of the page. Marks the page as "manipulation" only, which removes the
 * double-tap-to-zoom wait: without it Chromium holds every tap back ~300 ms to see if a second
 * one follows (the "touch delay").
 */
private const val EARLY_TOUCH_JS = """(function(){
try{
 var CSS='html,body,a,button,input,select,textarea,label,summary,[role=button],[onclick]{touch-action:manipulation}';
 function add(){
  var de=document.documentElement;
  if(!de)return false;
  if(document.getElementById('lq-touch'))return true;
  var st=document.createElement('style');st.id='lq-touch';st.textContent=CSS;
  (document.head||de).appendChild(st);
  return true;
 }
 if(!add()){
  var mo=new MutationObserver(function(){if(add())mo.disconnect();});
  mo.observe(document,{childList:true,subtree:true});
 }
 if(window===window.top&&!window.__lqPtrGuard){
  window.__lqPtrGuard=1;
  document.addEventListener('touchstart',function(ev){
   try{
    var b=window.AurexMedia;
    if(!b||!b.ptrGuard)return;
    var blk=false;
    var locP=(location.pathname||'').toLowerCase(),locH=(location.hostname||'').toLowerCase();
    if(locP.indexOf('/shorts')===0||locP.indexOf('/reel')===0||locP.indexOf('/stories')===0||locH.indexOf('tiktok.com')>=0){blk=true;}
    if(!blk&&ev.touches&&ev.touches.length>1){blk=true;}
    if(!blk&&window.visualViewport&&window.visualViewport.scale>1.04){blk=true;}
    if(!blk){
     var se=document.scrollingElement||document.documentElement;
     if((window.scrollY||0)>1||(se&&se.scrollTop>1)||(document.body&&document.body.scrollTop>1))blk=true;
    }
    if(!blk&&window.getSelection){
     var sel=window.getSelection();
     if(sel&&String(sel).length>0)blk=true;
    }
    if(!blk){
     var el=ev.target;
     if(el&&el.nodeType===3)el=el.parentElement;
     var steps=0;
     while(el&&el.nodeType===1&&steps<18){
      steps++;
      var tn=el.tagName;
      if(tn==='CANVAS'||tn==='TEXTAREA'||el.isContentEditable||tn==='YTM-REEL-VIDEO-RENDERER'||tn==='YTD-REEL-VIDEO-RENDERER'||tn==='YTM-SHORTS-PAGE'||tn==='REEL-VIDEO-IN-SEQUENCE'||tn==='REEL-VIDEO-IN-SEQUENCE-NEW'){blk=true;break;}
      if(el.id==='shorts-container'||el.id==='shorts-player'){blk=true;break;}
      if(tn==='INPUT'&&el.type==='range'){blk=true;break;}
      var role=el.getAttribute&&el.getAttribute('role');
      if(role==='slider'||role==='dialog'||(el.getAttribute&&el.getAttribute('aria-modal')==='true')){blk=true;break;}
      if(el!==document.documentElement&&el!==document.body){
       if(el.scrollTop>1&&el.scrollHeight>el.clientHeight+2){blk=true;break;}
       if(el.clientHeight<=0){el=el.parentElement;continue;}
       var cs=getComputedStyle(el);
       if(cs){
        var ob=cs.overscrollBehaviorY||cs.overscrollBehavior||'';
        if(ob==='none'||ob==='contain'){blk=true;break;}
        var ta=cs.touchAction||'';
        if(ta==='none'||ta==='pan-x'||ta==='pinch-zoom'){blk=true;break;}
        var sst=cs.scrollSnapType||'';
        if(sst&&(sst.indexOf('y')>=0||sst.indexOf('both')>=0||sst.indexOf('block')>=0)){blk=true;break;}
       }
      }else{
       var cs2=getComputedStyle(el);
       if(cs2){
        var ob2=cs2.overscrollBehaviorY||cs2.overscrollBehavior||'';
        if(ob2==='none'||ob2==='contain'){blk=true;break;}
       }
      }
      el=el.parentElement;
     }
    }
    b.ptrGuard(!!blk);
    // Speculative link-tap DNS prewarm (~80-150ms BEFORE click navigates -> hides DNS lookup inside finger tap!)
    if(b.prewarmHost){
     var aEl=ev.target;
     if(aEl&&aEl.nodeType===3)aEl=aEl.parentElement;
     var lnk=aEl&&aEl.closest?aEl.closest('a[href]'):null;
     if(lnk&&lnk.hostname&&lnk.hostname!==location.hostname&&(lnk.protocol==='https:'||lnk.protocol==='http:')){
      b.prewarmHost(lnk.hostname);
     }
    }
   }catch(e){}
  },{capture:true,passive:true});
 }
}catch(e){}
})();
"""

/**
 * YouTube only: hide VP9 / AV1 so the player picks H.264. Every phone decodes H.264 in hardware;
 * VP9 / AV1 fall back to the CPU on many devices, which is exactly what makes video (and PiP)
 * stop and go. H.264 tops out at 1080p, which is all a phone screen needs.
 */
private const val EARLY_H264_JS = """(function(){
try{
 var h=location.hostname||'';
 if(h.indexOf('youtube')<0&&h.indexOf('youtu.be')<0)return;
 var bad=/vp0?9|av01/i;
 var ms=window.MediaSource;
 if(ms&&ms.isTypeSupported){
  var o=ms.isTypeSupported.bind(ms);
  ms.isTypeSupported=function(t){try{if(t&&bad.test(String(t)))return false;}catch(e){}return o(t);};
 }
 var cp=HTMLMediaElement.prototype.canPlayType;
 HTMLMediaElement.prototype.canPlayType=function(t){try{if(t&&bad.test(String(t)))return '';}catch(e){}return cp.call(this,t);};
 var mc=navigator.mediaCapabilities;
 if(mc&&mc.decodingInfo){
  var od=mc.decodingInfo.bind(mc);
  mc.decodingInfo=function(c){
   try{var ct=c&&c.video&&c.video.contentType;
    if(ct&&bad.test(String(ct)))return Promise.resolve({supported:false,smooth:false,powerEfficient:false});}catch(e){}
   return od(c);
  };
 }
}catch(e){}
})();
"""

/**
 * JS expression: true when THIS frame is an Instagram frame, or sits inside one. The document-start script is
 * installed for every origin ("*"), so the test has to hold in every kind of frame: an about:blank / srcdoc /
 * blob frame that Instagram creates itself has an empty hostname (and is same-origin with the page, which can
 * reach into it), so the hostname alone is not enough - the frame's ancestors and referrer are checked too.
 */
private const val HANDS_OFF_FRAME_JS = """(function(){
 var re=/(^|\.)(instagram\.com|instagr\.am|cdninstagram\.com|fbcdn\.net|facebook\.com|fb\.com|fb\.me|fb\.watch|fbsbx\.com|meta\.com|threads\.net|threads\.com|messenger\.com|whatsapp\.com|wa\.me|tiktok\.com|tiktokv\.com|tiktokcdn\.com|tiktokcdn-us\.com|byteoversea\.com|ibytedtos\.com|muscdn\.com|snapchat\.com|snap\.com|sc-cdn\.net|linkedin\.com|licdn\.com|discord\.com|discordapp\.com|discordapp\.net|telegram\.org)$/i;
 function host(o){try{return String(o).replace(/^[a-z-]+:\/\//i,'').split(/[\/:?#]/)[0];}catch(e){return '';}}
 try{if(re.test(location.hostname||''))return true;}catch(e){}
 try{var a=location.ancestorOrigins;if(a){for(var i=0;i<a.length;i++){if(re.test(host(a[i])))return true;}}}catch(e){}
 try{if(window.top!==window&&re.test(window.top.location.hostname||''))return true;}catch(e){}
 try{if(!location.hostname&&re.test(host(document.referrer)))return true;}catch(e){}
 return false;
})()"""

/**
 * Runs in EVERY frame (document-start script). A <video> reports the link it really loaded (currentSrc / src / <source>)
 * with the address of its own frame. Embed players (iframes on other hosts) were invisible before: the page script that
 * lists media ran in the top frame only, and a link with no file extension never passed the address test.
 */
private const val SRC_JS = """(function(){
if(window.__aurexSrc)return;window.__aurexSrc=1;
var seen={},hlsSeen={};
var FONT_SKIP_RE=/\.(?:woff2?|ttf|otf|eot|wasm)(?:[?#]|${'$'})/i;
function abs(u){try{return new URL(u,document.baseURI).href;}catch(e){return String(u);}}
function frameUrl(){var h=location.href||'';return h.indexOf('http')===0?h:(document.referrer||'');}
var MANIFEST_HINT_RE=/(?:m3u8|mpd|playlist|master|manifest|chunklist|index\.(?:txt|m3u|php|json))/i;
function isSeg(u){
 var p=String(u||'').toLowerCase().split('#')[0].split('?')[0];
 return /\.(ts|m4s|cmfv|cmfa|mp4|m4v|webm|mkv|aac|mp3|ogg|bin|key|webp|avif|gif|ico|svg)${'$'}/.test(p);
}
function isRangeReq(inp,init){
 try{
  var h=(init&&init.headers)||(inp&&typeof inp==='object'&&inp.headers);
  if(!h)return false;
  if(typeof h.get==='function')return !!h.get('range');
  for(var k in h){if(String(k).toLowerCase()==='range')return true;}
 }catch(e){}
 return false;
}
function peekManifest(resp,fu){
 try{
  var body=resp&&resp.body;
  if(!body||typeof body.getReader!=='function')return;
  var rd=body.getReader();
  var chunks=[],total=0,checked=false;
  function pump(){
   rd.read().then(function(st){
    try{
     if(!st||st.done){
      if(checked&&total>=7){
       var merged=new Uint8Array(total),off=0;
       for(var i=0;i<chunks.length;i++){merged.set(chunks[i],off);off+=chunks[i].length;}
       var txt=decodeBuf(merged.buffer);
       if(txt)inspectText(fu,txt);
      }
      return;
     }
     var v=st.value;
     if(!v||!v.byteLength){pump();return;}
     if(!checked){
      checked=true;
      if(!looksLikeTextManifestBuf(v.buffer.slice(v.byteOffset,v.byteOffset+Math.min(v.byteLength,96)))){
       try{rd.cancel();}catch(ec){}
       return;
      }
     }
     total+=v.byteLength;
     if(total>393216){try{rd.cancel();}catch(ec2){}return;}
     chunks.push(v);
     pump();
    }catch(e){try{rd.cancel();}catch(ec3){}}
   }).catch(function(){});
  }
  pump();
 }catch(e){}
}
function send(u){
 try{
  if(!u)return;u=abs(u);
  if(u.indexOf('http')!==0||isSeg(u)||seen[u])return;
  seen[u]=1;
  var M=window.AurexMedia;
  if(M&&M.src)M.src(u,frameUrl());
 }catch(e){}
}
function sendHls(u,master,dur,rawText){
 try{
  if(!u)return;
  var isBlob=String(u).indexOf('blob:')===0;
  if(!isBlob)u=abs(u);
  if(!isBlob&&u.indexOf('http')!==0)return;
  var d=Math.max(0,Math.round(dur||0));
  var k=u+'|'+(master?'1':'0')+'|'+(d>0?1:0)+'|'+(rawText?1:0);
  if(hlsSeen[k])return;
  hlsSeen[k]=1;
  var M=window.AurexMedia;
  if(rawText&&rawText.length<=450000&&M&&M.hlsText)M.hlsText(u,frameUrl(),!!master,d,rawText);
  else if(!isBlob&&M&&M.hls)M.hls(u,frameUrl(),!!master,d);
  else if(!isBlob&&M&&M.src)M.src(u,frameUrl());
 }catch(e){}
}
function captureYtSub(u,txt){
 try{
  if(!u||u.indexOf('/api/timedtext')<0)return;
  var pm=u.match(/[?&]pot=([^&]+)/);
  if(pm&&pm[1])window.__axYtPot=pm[1];
  if(!txt||txt.length<20)return;
  var lm=u.match(/[?&]tlang=([^&]+)/)||u.match(/[?&]lang=([^&]+)/);
  var lang=lm?decodeURIComponent(lm[1]).toLowerCase():'';
  var isA=/[?&]kind=asr\b/i.test(u)?1:0;
  var k=(lang.replace('_','-').split('-')[0]||'und')+'|'+isA;
  window.__axYtSubCache=window.__axYtSubCache||{};
  window.__axYtSubCache[k]=txt;
  var M=window.AurexMedia;
  if(M&&M.ytSub)M.ytSub(u,txt);
 }catch(e){}
}
function hlsDur(txt){
 var sum=0,re=/#EXTINF:([0-9.]+)/g,m;
 while((m=re.exec(txt))!==null){var v=parseFloat(m[1]);if(isFinite(v)&&v>0)sum+=v;}
 return Math.round(sum);
}
function extractJsonStreams(txt){
 try{
  if(!txt||txt.length<16||txt.length>200000)return;
  var c0=txt.charAt(0);
  if(c0!=='{'&&c0!=='[')return;
  var clean=txt.replace(/\\\//g,'/');
  var re=/https?:\/\/[^\s"'<>\\]+\.(?:m3u8|mpd|mp4|m4v|webm)(?:[^\s"'<>\\]*)?/gi;
  var m,found=0;
  while((m=re.exec(clean))!==null&&found<4){
   var hit=m[0];
   if(!hit||isSeg(hit))continue;
   if(/\.m3u8(?:[?#]|${'$'})/i.test(hit))sendHls(hit,false,0,'');
   else send(hit);
   found++;
  }
 }catch(e){}
}
function inspectText(u,txt){
 if(!txt||txt.length<7)return;
 var head=txt.slice(0,512).replace(/^[\uFEFF\s]+/,'');
 if(head.indexOf('#EXTM3U')===0){
  var master=txt.indexOf('#EXT-X-STREAM-INF')>=0;
  var dur=master?0:hlsDur(txt);
  if(master||txt.indexOf('#EXTINF:')>=0||txt.indexOf('#EXT-X-TARGETDURATION')>=0){
   sendHls(u,master,dur,txt);
  }
 }else if(head.indexOf('<MPD')===0&&txt.indexOf('</MPD>')>=0){
  send(u);
 }else if(head.charAt(0)==='{'||head.charAt(0)==='['){
  extractJsonStreams(head.length===txt.length?head:txt);
 }
}
function looksLikeTextManifestBuf(ab){
 try{
  if(!ab||ab.byteLength<7||ab.byteLength>384000)return false;
  var u8=new Uint8Array(ab),i=0,lim=Math.min(u8.length,64);
  if(u8.length>=3&&u8[0]===239&&u8[1]===187&&u8[2]===191)i=3;
  while(i<lim&&(u8[i]===32||u8[i]===9||u8[i]===10||u8[i]===13))i++;
  if(i+6>=u8.length)return false;
  if(u8[i]===35&&u8[i+1]===69&&u8[i+2]===88&&u8[i+3]===84&&u8[i+4]===77&&u8[i+5]===51&&u8[i+6]===85)return true;
  if(u8[i]===60&&u8[i+1]===77&&u8[i+2]===80&&u8[i+3]===68)return true;
 }catch(e){}
 return false;
}
function decodeBuf(ab){
 try{
  if(!ab||!ab.byteLength||ab.byteLength>650000)return '';
  var u8=new Uint8Array(ab);
  if(u8.length<7)return '';
  if(typeof TextDecoder!=='undefined')return new TextDecoder('utf-8').decode(u8);
  var lim=Math.min(u8.length,65536),s='';
  for(var i=0;i<lim;i++)s+=String.fromCharCode(u8[i]);
  return s;
 }catch(e){return '';}
}
function isSkippableCt(ct){
 if(!ct)return false;
 return ct.indexOf('font/')>=0||ct.indexOf('image/svg')>=0||ct.indexOf('application/wasm')>=0;
}
function hookHlsProto(){
 try{
  var H=window.Hls;
  if(H&&H.prototype&&typeof H.prototype.loadSource==='function'&&!H.prototype.loadSource.__axHook){
   var oLs=H.prototype.loadSource;
   var wLs=function(src){
    try{
     window.__axHlsInst=this;
     if(typeof src==='string'&&src.indexOf('http')===0)sendHls(src,false,0,'');
    }catch(e){}
    return oLs.apply(this,arguments);
   };
   wLs.__axHook=1;
   H.prototype.loadSource=wLs;
  }
 }catch(e){}
}
try{
 hookHlsProto();
 if(window.fetch&&!window.fetch.__axHls){
  var oF=window.fetch;
  var wF=function(inp,init){
   var p=oF.apply(this,arguments);
   try{
    if(p&&p.then){
     var reqU=typeof inp==='string'?inp:(inp&&inp.url?inp.url:'');
     p.then(function(r){
      try{
       if(!r||!r.ok)return;
       var fu=r.url||reqU;
       if(!fu||fu.indexOf('http')!==0)return;
       var ct=String((r.headers&&r.headers.get&&r.headers.get('content-type'))||'').toLowerCase();
       var cl=parseInt((r.headers&&r.headers.get&&r.headers.get('content-length'))||'0',10)||0;
       if(ct.indexOf('video/')===0||(ct.indexOf('audio/')===0&&cl>200000)){
        send(fu);return;
       }
       if(ct.indexOf('mpegurl')>=0||ct.indexOf('dash+xml')>=0){
        r.clone().text().then(function(t){inspectText(fu,t);}).catch(function(){if(ct.indexOf('mpegurl')>=0)sendHls(fu,false,0,'');else send(fu);});
        return;
       }
       if(fu.indexOf('/api/timedtext')>=0){
        r.clone().text().then(function(t){captureYtSub(fu,t);}).catch(function(){});
        return;
       }
       if(cl>262144||isRangeReq(inp,init)||isSeg(fu)||FONT_SKIP_RE.test(fu)||isSkippableCt(ct))return;
       if(ct.indexOf('application/octet-stream')===0&&!MANIFEST_HINT_RE.test(fu))return;
       if(ct.indexOf('image/')===0&&(cl>98304||(cl===0&&!MANIFEST_HINT_RE.test(fu))))return;
       if(ct.indexOf('application/json')>=0){
        if(cl>0&&cl<=262144)r.clone().text().then(function(tj){extractJsonStreams(tj);}).catch(function(){});
        return;
       }
       if(MANIFEST_HINT_RE.test(fu)&&cl>=0&&cl<=262144){
        if(r.body&&typeof r.body.getReader==='function'){
         peekManifest(r.clone(),fu);
        }else if(cl>0){
         r.clone().arrayBuffer().then(function(ab){
          if(looksLikeTextManifestBuf(ab)){
           var t=decodeBuf(ab);
           if(t)inspectText(fu,t);
          }
         }).catch(function(){});
        }
       }
      }catch(e){}
     }).catch(function(){});
    }
   }catch(e){}
   return p;
  };
  wF.__axHls=1;
  window.fetch=wF;
 }
 if(window.XMLHttpRequest&&XMLHttpRequest.prototype&&!XMLHttpRequest.prototype.open.__axHls){
  var oOpen=XMLHttpRequest.prototype.open,oSend=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open=function(m,u){
   try{this.__axU=u?abs(String(u)):'';}catch(e){}
   return oOpen.apply(this,arguments);
  };
  XMLHttpRequest.prototype.open.__axHls=1;
  XMLHttpRequest.prototype.send=function(){
   try{
    var x=this;
    x.addEventListener('load',function(){
     try{
      if(x.status<200||x.status>=300)return;
      var u=x.responseURL||x.__axU||'';
      if(!u||u.indexOf('http')!==0)return;
      var xct=String((x.getResponseHeader&&x.getResponseHeader('content-type'))||'').toLowerCase();
      var isYtTt=u.indexOf('/api/timedtext')>=0;
      if(xct.indexOf('video/')===0){send(u);return;}
      if(!isYtTt&&(isSeg(u)||FONT_SKIP_RE.test(u)||isSkippableCt(xct)))return;
      if(!x.responseType||x.responseType==='text'){
       var t=x.responseText;
       if(t&&t.length>=7&&t.length<=650000){
        if(isYtTt)captureYtSub(u,t);
        else inspectText(u,t);
       }
      }else if(x.responseType==='json'&&x.response){
       try{
        var tj=JSON.stringify(x.response);
        if(tj&&tj.length<=1200000){
         if(isYtTt)captureYtSub(u,tj);
         else extractJsonStreams(tj);
        }
       }catch(e2){}
      }else if(x.responseType==='arraybuffer'&&x.response){
       if(isYtTt&&x.response.byteLength<=1200000){
        var t2=decodeBuf(x.response);if(t2)captureYtSub(u,t2);
       }else if(looksLikeTextManifestBuf(x.response)){
        var t3=decodeBuf(x.response);if(t3)inspectText(u,t3);
       }
      }else if(x.responseType==='blob'&&x.response&&x.response.size>=7&&x.response.size<=650000&&typeof x.response.arrayBuffer==='function'){
       x.response.arrayBuffer().then(function(ab){
        if(looksLikeTextManifestBuf(ab)){var tb=decodeBuf(ab);if(tb)inspectText(u,tb);}
       }).catch(function(){});
      }
     }catch(e){}
    });
   }catch(e){}
   return oSend.apply(this,arguments);
  };
 }
 var axBlobMap=window.__axBlobMap=window.__axBlobMap||{};
 var axBlobOrder=window.__axBlobOrder=window.__axBlobOrder||[];
 var axDlNames=window.__axDlNames=window.__axDlNames||{};
 var axLastDl={name:'',at:0};
 function rememberDlName(href,dn){
  try{
   var n=String(dn||'').trim();
   if(!n)return;
   if(href&&(href.indexOf('blob:')===0||href.indexOf('data:')===0)){
    axDlNames[href.slice(0,256)]=n;
   }
   axLastDl.name=n;axLastDl.at=Date.now();
  }catch(e){}
 }
 function trackAnchorDl(a){
  try{
   if(!a||a.tagName!=='A')return;
   var href=a.getAttribute('href')||a.href||'';
   if(href.indexOf('blob:')!==0&&href.indexOf('data:')!==0)return;
   var dn=a.getAttribute('download')||a.download||'';
   if(dn)rememberDlName(href,dn);
  }catch(e){}
 }
 try{
  if(window.HTMLAnchorElement&&HTMLAnchorElement.prototype&&!HTMLAnchorElement.prototype.click.__axDl){
   var oAClick=HTMLAnchorElement.prototype.click;
   var wAClick=function(){trackAnchorDl(this);return oAClick.apply(this,arguments);};
   wAClick.__axDl=1;
   HTMLAnchorElement.prototype.click=wAClick;
  }
  document.addEventListener('click',function(e){
   try{
    var el=e&&e.target;
    while(el&&el.tagName!=='A'&&el!==document)el=el.parentElement;
    if(el&&el.tagName==='A')trackAnchorDl(el);
   }catch(x){}
  },true);
 }catch(e){}
 window.__axTakeDlName=function(urlPrefix){
  try{
   var k=String(urlPrefix||'').slice(0,256);
   if(k&&axDlNames[k])return axDlNames[k];
   if(axLastDl.name&&(Date.now()-axLastDl.at)<6000)return axLastDl.name;
  }catch(e){}
  return '';
 };
 function streamBlobToNative(blob,url,suggestedName,fallbackMime,pageUrl){
  var B=window.AurexMedia;
  if(!B||typeof B.blobBegin!=='function'||!blob)return false;
  var bMime=String(blob.type||fallbackMime||'').trim();
  var size=Number(blob.size)||0;
  var dlId=B.blobBegin(String(url||''),String(suggestedName||''),bMime,size,String(pageUrl||location.href||''));
  if(!(dlId>0))return true;
  var CHUNK=524288,off=0;
  function cleanup(){try{delete axBlobMap[url];}catch(e){}}
  function nextChunk(){
   try{
    if(off>=size){
     B.blobDone(dlId);
     cleanup();
     return;
    }
    var slice=blob.slice(off,Math.min(off+CHUNK,size));
    var fr=new FileReader();
    fr.onload=function(){
     try{
      var res=String(fr.result||'');
      var ci=res.indexOf(',');
      var b64=ci>=0?res.slice(ci+1):res;
      var ok=B.blobChunk(dlId,b64);
      if(!ok){cleanup();return;}
      off+=CHUNK;
      setTimeout(nextChunk,0);
     }catch(ex){
      try{B.blobFail(dlId,String(ex));}catch(e2){}
      cleanup();
     }
    };
    fr.onerror=function(){
     try{B.blobFail(dlId,'Read failed');}catch(e2){}
     cleanup();
    };
    fr.readAsDataURL(slice);
   }catch(ex2){
    try{B.blobFail(dlId,String(ex2));}catch(e3){}
    cleanup();
   }
  }
  nextChunk();
  return true;
 }
 window.__axExportBlob=function(url,cdName,mime,pageUrl){
  try{
   var u=String(url||'');
   var ent=axBlobMap[u];
   var fname=String(cdName||'').trim()||axDlNames[u]||(ent&&ent.name)||((Date.now()-axLastDl.at)<6000?axLastDl.name:'')||'';
   if(ent&&ent.b){
    streamBlobToNative(ent.b,u,fname,mime,pageUrl);
    return;
   }
   fetch(u).then(function(r){
    if(!r||!r.ok)throw new Error('HTTP '+(r?r.status:0));
    return r.blob();
   }).then(function(b){
    streamBlobToNative(b,u,fname,mime,pageUrl);
   }).catch(function(err){
    if(window===window.top){
     var ifs=document.getElementsByTagName('iframe');
     var forwarded=false;
     for(var i=0;i<ifs.length;i++){
      try{ifs[i].contentWindow.postMessage({__axBlobDl:1,url:u,cdName:fname,mime:mime||'',pageUrl:pageUrl||location.href||''},'*');forwarded=true;}catch(ef){}
     }
     if(!forwarded&&window.AurexMedia&&typeof window.AurexMedia.blobError==='function'){
      window.AurexMedia.blobError(String(err||'Blob expired'));
     }
    }
   });
  }catch(e){
   try{if(window===window.top&&window.AurexMedia&&typeof window.AurexMedia.blobError==='function')window.AurexMedia.blobError(String(e));}catch(e2){}
  }
 };
 window.addEventListener('message',function(ev){
  try{
   var d=ev&&ev.data;
   if(d&&d.__axBlobDl===1&&d.url){
    if(axBlobMap[d.url]&&axBlobMap[d.url].b){
     window.__axExportBlob(d.url,d.cdName,d.mime,d.pageUrl);
    }else if(String(d.url).indexOf(location.origin)===5){
     window.__axExportBlob(d.url,d.cdName,d.mime,d.pageUrl);
    }else{
     var ifs=document.getElementsByTagName('iframe');
     for(var i=0;i<ifs.length;i++){try{ifs[i].contentWindow.postMessage(d,'*');}catch(ef){}}
    }
   }
  }catch(e){}
 },false);
 if(window.URL&&typeof URL.createObjectURL==='function'&&!URL.createObjectURL.__axBlob){
  var oBlobUrl=URL.createObjectURL;
  var wBlobUrl=function(obj){
   var res=oBlobUrl.apply(this,arguments);
   try{
    if(res&&typeof res==='string'&&res.indexOf('blob:')===0&&obj&&typeof Blob!=='undefined'&&(obj instanceof Blob)){
     axBlobMap[res]={b:obj,name:(typeof obj.name==='string'?obj.name:''),at:Date.now()};
     axBlobOrder.push(res);
     while(axBlobOrder.length>12){
      var oldU=axBlobOrder.shift();
      if(oldU&&oldU!==res)delete axBlobMap[oldU];
     }
     var bt=String(obj.type||'').toLowerCase();
     if(obj.size>=16&&obj.size<=650000&&!/^(?:video|audio|image|font)\//.test(bt)){
      if(typeof obj.arrayBuffer==='function'){
       obj.arrayBuffer().then(function(ab){
        if(looksLikeTextManifestBuf(ab)){
         var txt=decodeBuf(ab);
         if(txt)inspectText(res,txt);
        }
       }).catch(function(){});
      }
     }
    }
   }catch(e){}
   return res;
  };
  wBlobUrl.__axBlob=1;
  URL.createObjectURL=wBlobUrl;
 }
 if(window.URL&&typeof URL.revokeObjectURL==='function'&&!URL.revokeObjectURL.__axRevoke){
  var oRevoke=URL.revokeObjectURL;
  var wRevoke=function(u){
   try{
    if(typeof u==='string'&&axBlobMap[u]){
     setTimeout(function(){try{delete axBlobMap[u];}catch(e){}try{oRevoke.call(URL,u);}catch(e2){}},15000);
     return;
    }
   }catch(e){}
   return oRevoke.apply(this,arguments);
  };
  wRevoke.__axRevoke=1;
  URL.revokeObjectURL=wRevoke;
 }
}catch(e){}
function scan(v){
 try{
  send(v.currentSrc);send(v.getAttribute('src'));
  var s=v.getElementsByTagName('source');
  for(var i=0;i<s.length;i++)send(s[i].src||s[i].getAttribute('src'));
 }catch(e){}
}
function scanPlayers(){
 try{
  hookHlsProto();
  var hlsList=[window.__axHlsInst,window.hls,window.hlsPlayer,window.HlsPlayer,window.player&&window.player.hls,window.art&&window.art.hls,window.dp&&window.dp.hls];
  for(var hi=0;hi<hlsList.length;hi++){
   var h=hlsList[hi];
   if(h&&typeof h.url==='string'&&h.url.indexOf('http')===0)sendHls(h.url,true,0,'');
  }
  if(typeof window.jwplayer==='function'){
   var jw=window.jwplayer();
   var item=jw&&typeof jw.getPlaylistItem==='function'?jw.getPlaylistItem():null;
   if(item){
    if(typeof item.file==='string')send(item.file);
    if(Array.isArray(item.sources)){for(var ji=0;ji<item.sources.length;ji++){if(item.sources[ji]&&item.sources[ji].file)send(item.sources[ji].file);}}
   }
  }
  if(window.videojs&&typeof window.videojs.getAllPlayers==='function'){
   var vps=window.videojs.getAllPlayers()||[];
   for(var vi=0;vi<vps.length;vi++){
    var vu=vps[vi]&&typeof vps[vi].currentSrc==='function'?vps[vi].currentSrc():'';
    if(vu)send(vu);
   }
  }
  if(window.art&&typeof window.art.url==='string')send(window.art.url);
  if(window.player&&typeof window.player.src==='string')send(window.player.src);
  if(window.performance&&performance.getEntriesByType){
   var ents=performance.getEntriesByType('resource')||[];
   for(var ri=ents.length-1;ri>=0&&ri>=ents.length-80;ri--){
    var rn=ents[ri]&&ents[ri].name;
    if(!rn||rn.indexOf('http')!==0||isSeg(rn))continue;
    if(/\.(?:m3u8|mpd|mp4|m4v|webm)(?:[?#]|${'$'})/i.test(rn)){
     if(/\.m3u8(?:[?#]|${'$'})/i.test(rn))sendHls(rn,false,0,'');
     else send(rn);
    }
   }
  }
 }catch(e){}
}
['loadedmetadata','loadeddata','playing'].forEach(function(t){
 document.addEventListener(t,function(e){var v=e.target;if(v&&v.tagName==='VIDEO'){scan(v);scanPlayers();}},true);
});
function scanAll(){try{var vs=document.getElementsByTagName('video');for(var i=0;i<vs.length;i++)scan(vs[i]);scanPlayers();}catch(e){}}
window.__aurexScanMedia=scanAll;
window.addEventListener('message',function(e){try{if(e.data&&e.data.ax==='scanMedia'){scanAll();var ifs=document.getElementsByTagName('iframe');for(var k=0;k<ifs.length;k++){try{ifs[k].contentWindow.postMessage({ax:'scanMedia'},'*');}catch(ex){}}}}catch(ex){}});
setTimeout(hookHlsProto,500);setTimeout(scanAll,1500);setTimeout(scanAll,4500);
})();"""

/**
 * Document-start Desktop Mode viewport & screen adapter (runs ONLY when Desktop Mode is ON):
 *  - Rewrites/injects `<meta name="viewport" content="width=1280, user-scalable=yes">` so modern
 *    responsive websites (YouTube, GitHub, Reddit, Google, Flipkart, Amazon, Tailwind/Bootstrap)
 *    render their true desktop layout neatly scaled to the screen instead of a stretched mobile page.
 *  - Softly reports desktop screen dimensions (`>= 1280x800`) to JS breakpoint scripts.
 */
private const val DESKTOP_VIEWPORT_JS = """(function(){try{
if(window!==window.top)return;
var TARGET='width=1280, user-scalable=yes';
function applyVp(){
 try{
  var h=document.head||document.documentElement;if(!h)return;
  var ms=document.querySelectorAll('meta[name="viewport" i]');
  if(ms.length===0){
   var m=document.createElement('meta');m.name='viewport';m.content=TARGET;h.appendChild(m);
  }else{
   for(var i=0;i<ms.length;i++){if(ms[i].getAttribute('content')!==TARGET)ms[i].setAttribute('content',TARGET);}
  }
 }catch(e){}
}
try{
 var sw=Math.max(1280,screen.width||1280),sh=Math.max(800,screen.height||800);
 Object.defineProperty(screen,'width',{get:function(){return sw;},configurable:true});
 Object.defineProperty(screen,'availWidth',{get:function(){return sw;},configurable:true});
 Object.defineProperty(screen,'height',{get:function(){return sh;},configurable:true});
 Object.defineProperty(screen,'availHeight',{get:function(){return sh;},configurable:true});
}catch(e){}
applyVp();
if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',applyVp,{once:true});}
try{
 new MutationObserver(function(muts){
  for(var i=0;i<muts.length;i++){
   var m=muts[i];
   if(m.type==='attributes'&&m.target&&m.target.tagName==='META'&&/^viewport$/i.test(m.target.name||'')){applyVp();return;}
   var a=m.addedNodes;
   for(var j=0;a&&j<a.length;j++){if(a[j].nodeType===1&&(a[j].tagName==='META'||a[j].tagName==='HEAD')){applyVp();return;}}
  }
 }).observe(document.documentElement||document,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});
}catch(e){}
}catch(e){}})();"""

/** Instant phone-width viewport snap executed right as Desktop Mode turns OFF (before mobile reload paints). */
private const val MOBILE_RESET_JS = """(function(){try{
var ms=document.querySelectorAll('meta[name="viewport" i]');
var t='width=device-width, initial-scale=1.0';
if(ms.length===0){
 var h=document.head||document.documentElement;
 if(h){var m=document.createElement('meta');m.name='viewport';m.content=t;h.appendChild(m);}
}else{
 for(var i=0;i<ms.length;i++)ms[i].setAttribute('content',t);
}
}catch(e){}})();"""

/**
 * Standard Chrome-compatibility shim for document-start (runs in top pages AND cross-origin video embed iframes):
 *  - Provides `window.chrome` (present in Chrome for Android, undefined in raw WebView).
 *  - Rewrites any residual "Android WebView" brand in `navigator.userAgentData` to "Google Chrome".
 *  - Skipped on Instagram/Meta via [HANDS_OFF_FRAME_JS].
 */
private const val EARLY_CHROME_COMPAT_JS = """(function(){
try{
 if(typeof window.chrome==='undefined'){
  Object.defineProperty(window,'chrome',{
   value:{app:{isInstalled:false},csi:function(){return {};},loadTimes:function(){return {};}},
   writable:true,configurable:true,enumerable:true
  });
 }
}catch(e){}
try{
 var uad=navigator.userAgentData;
 if(uad&&Array.isArray(uad.brands)){
  var hasWv=false;
  var fixB=function(arr){
   return arr.map(function(b){
    if(b&&typeof b.brand==='string'&&/webview/i.test(b.brand)){
     hasWv=true;
     return {brand:'Google Chrome',version:b.version};
    }
    return b;
   });
  };
  var cleanBrands=fixB(uad.brands);
  if(hasWv){
   var origGet=uad.getHighEntropyValues?uad.getHighEntropyValues.bind(uad):null;
   var proxy={
    brands:cleanBrands,
    mobile:!!uad.mobile,
    platform:uad.platform||'Android',
    toJSON:function(){return {brands:cleanBrands,mobile:!!uad.mobile,platform:uad.platform||'Android'};},
    getHighEntropyValues:function(hints){
     if(!origGet)return Promise.resolve({brands:cleanBrands,mobile:!!uad.mobile,platform:uad.platform||'Android'});
     return origGet(hints).then(function(r){
      if(!r||typeof r!=='object')return r;
      var o=Object.assign({},r);
      if(Array.isArray(o.brands))o.brands=fixB(o.brands);
      if(Array.isArray(o.fullVersionList))o.fullVersionList=fixB(o.fullVersionList);
      return o;
     });
    }
   };
   Object.defineProperty(navigator,'userAgentData',{get:function(){return proxy;},configurable:true});
  }
 }
}catch(e){}
})();"""

/**
 * Scroll-clearance helper for Floating Bottom Toolbar mode ONLY:
 * ensures the very bottom of scrollable articles/pages can always scroll cleanly above Aurex's
 * translucent bottom navigation bar, while staying completely inert in fullscreen / PiP / docked mode.
 */
private const val FLOATING_BAR_INSET_JS = """(function(){try{
if(window!==window.top)return;
function apply(){
 var h=document.head||document.documentElement;if(!h)return;
 var st=document.getElementById('__axFloatPad');
 if(!st){st=document.createElement('style');st.id='__axFloatPad';h.appendChild(st);}
 st.textContent='html{scroll-padding-bottom:84px!important;}body::after{content:"";display:block;height:76px;pointer-events:none;background:transparent;}@media(display-mode:fullscreen){body::after{height:0!important;}}:fullscreen body::after{height:0!important;}';
}
if(document.head||document.documentElement)apply();
else document.addEventListener('DOMContentLoaded',apply,{once:true});
}catch(e){}})();"""

/**
 * Lightweight Slow-Network DOM optimizer (only injected when Network-Aware Loading is ON
 * and the device is on a slow/congested/Data-Saver link):
 *  - Marks off-screen <img> and <iframe> as loading="lazy" + decoding="async"
 *  - Prevents unplayed <video>/<audio> elements from eagerly preloading megabytes in the background
 *  - Removes speculative <link rel="prefetch"> / <link rel="prerender"> waste
 */
private const val SLOW_NET_JS = """(function(){try{
if(window.__axSlowNet)return;window.__axSlowNet=1;
function slim(root){
 try{
  if(!root||!root.querySelectorAll)return;
  var vh=window.innerHeight||800;
  var imgs=root.querySelectorAll('img:not([decoding])');
  for(var i=0;i<imgs.length&&i<140;i++){
   try{imgs[i].setAttribute('decoding','async');}catch(e){}
  }
  var frs=root.querySelectorAll('iframe:not([loading])');
  for(var j=0;j<frs.length&&j<24;j++){
   try{
    var fr=frs[j],rf=fr.getBoundingClientRect();
    var fsrc=String(fr.getAttribute('src')||'').toLowerCase();
    var isVidFrame=fr.hasAttribute('allowfullscreen')||/(?:embed|player|video|stream|watch|play|hls|vid)/.test(fsrc);
    if(!isVidFrame&&rf.top>vh*1.05)fr.setAttribute('loading','lazy');
   }catch(e){}
  }
  var meds=root.querySelectorAll('video:not([autoplay]),audio:not([autoplay])');
  for(var k=0;k<meds.length&&k<24;k++){
   try{
    var me=meds[k],mr=me.getBoundingClientRect();
    var isMainPlayer=me.tagName==='VIDEO'&&(mr.width>=200||mr.height>=120||me.hasAttribute('controls'));
    if(!isMainPlayer&&me.paused&&me.getAttribute('preload')!=='none')me.setAttribute('preload','none');
   }catch(e){}
  }
  var pfs=root.querySelectorAll('link[rel="prefetch"],link[rel="prerender"]');
  for(var m=0;m<pfs.length;m++){try{pfs[m].remove();}catch(e){}}
 }catch(e){}
}
function startSlim(){
 slim(document);
 try{
  var tm=0;
  var mo=new MutationObserver(function(){
   if(tm)return;
   tm=setTimeout(function(){tm=0;slim(document);},220);
  });
  if(document.documentElement){
   mo.observe(document.documentElement,{childList:true,subtree:true});
   setTimeout(function(){try{mo.disconnect();}catch(e){}},3500);
  }
 }catch(e){}
}
if(document.readyState==='loading'){
 document.addEventListener('DOMContentLoaded',startSlim,{once:true});
}else{startSlim();}
}catch(e){}})();"""


/**
 * YouTube UX Enhancer (document-start on YouTube / Mobile YouTube / Embeds):
 *  1. Video previews OFF: blocks inline muted feed preview players on Home & Search (keeps thumbnails crisp & clickable).
 *  2. Watch / Shorts / Live / Embed initially UNMUTED: automatically unmutes videos on load/play/navigation
 *     while respecting ads (`ad-showing`) and explicit user mute taps for the current video.
 */
private const val YT_UX_JS = """(function(){
try{
 var h=(location.hostname||'').toLowerCase();
 if(!/(^|\.)youtube(-nocookie)?\.com${'$'}/.test(h)&&h!=='youtu.be')return;
 if(window.__axYtUx)return;window.__axYtUx=1;
 var isYtMusic=h==='music.youtube.com';
 function navKey(){return (location.pathname||'')+(location.search||'');}
 function isWatchUrl(){
  if(isYtMusic)return true;
  var p=(location.pathname||'').toLowerCase();
  return p.indexOf('/watch')===0||p.indexOf('/shorts')===0||p.indexOf('/live')===0||p.indexOf('/embed')===0;
 }
 function isPreviewEl(v){
  try{
   if(!v||isYtMusic)return false;
   if(v.closest&&v.closest('ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player,ytm-media-item-thumbnail-overlay-inline-preview'))return true;
   if(!isWatchUrl()){
    var mp=document.getElementById('movie_player')||document.getElementById('shorts-player');
    if(!mp||!mp.contains||!mp.contains(v))return true;
    if(mp.closest&&mp.closest('ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player'))return true;
   }
  }catch(e){}
  return false;
 }
 function injectPreviewOffCss(){
  try{
   if(isYtMusic||document.getElementById('__axYtNoPrev'))return;
   var st=document.createElement('style');
   st.id='__axYtNoPrev';
   st.textContent='ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player,ytm-media-item-thumbnail-overlay-inline-preview,ytd-moving-thumbnail-renderer{display:none!important;visibility:hidden!important;pointer-events:none!important;opacity:0!important}';
   (document.head||document.documentElement).appendChild(st);
  }catch(e){}
 }
 injectPreviewOffCss();
 document.addEventListener('DOMContentLoaded',injectPreviewOffCss,{once:true});
 // Strip inlinePlaybackEndpoint from ytInitialData even when AdBlock is disabled
 if(!isYtMusic&&!window.__lqYtPrune){
  function stripPrev(o,d){
   if(!o||typeof o!=='object'||d>14)return;
   if(Array.isArray(o)){for(var i=0;i<o.length;i++)stripPrev(o[i],d+1);return;}
   if('inlinePlaybackEndpoint' in o){try{delete o.inlinePlaybackEndpoint;}catch(e){}}
   if('movingThumbnailDetails' in o){try{delete o.movingThumbnailDetails;}catch(e){}}
   for(var k in o){if(Object.prototype.hasOwnProperty.call(o,k)){var v=o[k];if(v&&typeof v==='object')stripPrev(v,d+1);}}
  }
  try{
   var ytd=window.ytInitialData;
   if(ytd&&typeof ytd==='object')stripPrev(ytd,0);
   var _vd=ytd;
   Object.defineProperty(window,'ytInitialData',{get:function(){return _vd;},set:function(x){try{stripPrev(x,0);}catch(e){}_vd=x;},configurable:true});
  }catch(e){}
 }
 // Block preview <video>.play() on Home/Search feeds
 try{
  var oPlay=HTMLMediaElement.prototype.play;
  if(typeof oPlay==='function'&&!oPlay.__axYtPrev){
   var wPlay=function(){
    if(this&&this.tagName==='VIDEO'&&isPreviewEl(this)){
     try{this.pause();this.muted=true;this.removeAttribute('src');}catch(e){}
     return Promise.resolve();
    }
    return oPlay.apply(this,arguments);
   };
   wPlay.__axYtPrev=1;
   HTMLMediaElement.prototype.play=wPlay;
  }
 }catch(e){}
 // Unmute management for real Watch / Shorts / Live / Embed videos
 var lastKey=navKey(),navAt=Date.now(),userMutedKey='';
 function syncNav(){
  var k=navKey();
  if(k!==lastKey){
   lastKey=k;navAt=Date.now();userMutedKey='';
   window.__axYtUserMutedKey='';
  }
 }
 function isAdNow(){
  try{
   var mp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');
   return !!(mp&&mp.classList&&(mp.classList.contains('ad-showing')||mp.classList.contains('ad-interrupting')));
  }catch(e){return false;}
 }
 function userMuted(){
  syncNav();
  var k=lastKey;
  return (userMutedKey&&userMutedKey===k)||(window.__axYtUserMutedKey&&window.__axYtUserMutedKey===k);
 }
 // Respect explicit user clicks on YouTube's mute/unmute controls
 document.addEventListener('click',function(e){
  try{
   if(!e||!e.isTrusted)return;
   var el=e.target&&e.target.closest?e.target.closest('button,[role="button"]'):null;
   if(!el)return;
   var al=String(el.getAttribute('aria-label')||el.getAttribute('title')||'').toLowerCase();
   var cls=String(el.className||'').toLowerCase();
   if(al.indexOf('unmute')>=0||cls.indexOf('unmute')>=0){
    userMutedKey='';window.__axYtUserMutedKey='';
   }else if(al.indexOf('mute')>=0||cls.indexOf('mute-button')>=0){
    var v=document.querySelector('#movie_player video,video.html5-main-video,video');
    var willMute=v?!v.muted:true;
    var k=navKey();
    userMutedKey=willMute?k:'';
    window.__axYtUserMutedKey=userMutedKey;
   }
  }catch(ex){}
 },true);
 function clickUnmuteOverlay(){
  try{
   var sels=['.ytp-unmute','.ytm-unmute-button','.ytp-autonav-unmute','button[aria-label*="Tap to unmute" i]','button[aria-label*="Unmute" i]'];
   for(var i=0;i<sels.length;i++){
    var b=document.querySelector(sels[i]);
    if(b&&b.offsetWidth>0&&b.offsetHeight>0){
     try{b.click();}catch(e){}
     return;
    }
   }
  }catch(e){}
 }
 function ensureUnmuted(v){
  try{
   syncNav();
   if(!isWatchUrl()||isAdNow()||userMuted())return;
   if(v&&isPreviewEl(v)){try{v.pause();}catch(ep){}return;}
   var mp=document.getElementById('movie_player')||document.getElementById('shorts-player')||document.querySelector('.html5-video-player');
   var target=v||(mp&&mp.querySelector&&mp.querySelector('video'))||document.querySelector('video.html5-main-video,video');
   if(!target||isPreviewEl(target))return;
   if(target.dataset&&target.dataset.lqmuted==='1')return;
   if(target.muted||target.volume<0.05){
    try{target.muted=false;}catch(e1){}
    try{if(target.volume<0.05)target.volume=1;}catch(e2){}
    try{if(mp&&typeof mp.unMute==='function')mp.unMute();}catch(e3){}
    try{if(mp&&typeof mp.getVolume==='function'&&mp.getVolume()<5&&typeof mp.setVolume==='function')mp.setVolume(100);}catch(e4){}
    clickUnmuteOverlay();
   }
  }catch(e){}
 }
 ['loadedmetadata','canplay','play','playing'].forEach(function(ev){
  document.addEventListener(ev,function(e){
   var t=e&&e.target;
   if(!t||t.tagName!=='VIDEO')return;
   if(isPreviewEl(t)){try{t.pause();t.muted=true;}catch(ep){}return;}
   ensureUnmuted(t);
   setTimeout(function(){ensureUnmuted(t);},80);
   setTimeout(function(){ensureUnmuted(t);},320);
  },true);
 });
 document.addEventListener('volumechange',function(e){
  var t=e&&e.target;
  if(!t||t.tagName!=='VIDEO'||isPreviewEl(t))return;
  if((t.muted||t.volume<0.05)&&(Date.now()-navAt)<5000&&!userMuted()&&!isAdNow()){
   ensureUnmuted(t);
  }
 },true);
 ['yt-navigate-finish','yt-page-data-updated','popstate'].forEach(function(ev){
  document.addEventListener(ev,function(){
   syncNav();
   if(isWatchUrl()){
    setTimeout(function(){ensureUnmuted(null);},120);
    setTimeout(function(){ensureUnmuted(null);},520);
   }
  },{passive:true});
 });
}catch(e){}
})();"""

private fun earlyScript(h264: Boolean, desktopMode: Boolean, floatingBottom: Boolean, slowNet: Boolean, adScripts: String): String {
    // PasswordVault.PASSWORD_JS is deferred to post-paint onPageFinished so it never slows First Paint or sub-iframes!
    val body = EARLY_CHROME_COMPAT_JS + "\n;" + DarkEngine.JS + "\n;" + DistractionEngine.BOOT_JS + "\n;" + EARLY_TOUCH_JS +
        (if (slowNet) "\n;" + SLOW_NET_JS else "") +
        (if (floatingBottom) "\n;" + FLOATING_BAR_INSET_JS else "") +
        (if (desktopMode) "\n;" + DESKTOP_VIEWPORT_JS else "") +
        (if (h264) EARLY_H264_JS else "") + "\n;" + YT_UX_JS + "\n;" + PIP_JS +
        "\n;" + SRC_JS +
        (if (adScripts.isEmpty()) "" else "\n;" + adScripts)
    // Installed for every origin, but nothing of it may run on Instagram (nor in a frame Instagram created).
    return "if(!" + HANDS_OFF_FRAME_JS + "){\n" + body + "\n}"
}

/**
 * Picture-in-picture helper. Reports ONLY real video playback (audio and hidden previews are
 * ignored) and, while the window is in PiP, stretches that one <video> over the whole page so
 * the small window shows nothing but the picture.
 */
private val PIP_JS_P1 = """(function(){
if(window.__lqPip)return;
var ATTR='data-lq-pip',ANC='data-lq-pip-a';
var vid=null,st=null,last=null,sig='',asig='',pipOn=false,audioPipOn=false,userPaused=false,audioUserPaused=false,marked=[];
var mediaEls=[],lastAudio=null,msHandlers={};
var kidAst=null,kidAstAt=0;
var retUntil=0,retStart=0,retVid=null,retPlay=false,lastPlayAt=0,pipTransUntil=0,skipLoadUntil=0,skipAt=0,skipSawLoad=false,skipBefore=null,lastCreatedMeta=null,lastCreatedMetaAt=0,spMsT='',spMsAt=0,spRawMsT='',spRawMsAt=0,spDomT='',spDomAt=0,spDocT='',spDocAt=0,spDomArt='',spDomArtAt=0,spMsArt='',spMsArtAt=0,spNetT='',spNetAr='',spNetArt='',spNetAt=0;
var hold=false,holdVid=null,syncVid=null,syncIv=0;
var isTop=(window===window.top);
if(!isTop&&(innerWidth<160||innerHeight<90))return;
var kids=[],kidRoute=null,frameMode=false,kidInfo='',kidInfoAt=0,kidQ='',kidQAt=0,kidCaps='',kidCapsAt=0;
function frameElOf(win){
try{
var fs=document.getElementsByTagName('iframe');
for(var i=0;i<fs.length;i++){if(fs[i].contentWindow===win)return fs[i];}
}catch(e){}
return null;
}
function kidState(onlyRoute){
var now=Date.now(),b=null;
for(var i=0;i<kids.length;i++){
var k=kids[i];
if(now-k.t>6000)continue;
if(onlyRoute&&k.win!==kidRoute)continue;
if(!b||(k.s===1&&b.s!==1)||(k.s===b.s&&k.t>=b.t))b=k;
}
return b;
}
function pickKid(pv,any){
var now=Date.now(),best=null,ba=-1;
for(var i=0;i<kids.length;i++){
var k=kids[i];
if(now-k.t>6000)continue;
if(any?k.s===0:k.s!==1)continue;
var el=frameElOf(k.win);if(!el)continue;
var a=area(el);if(a>ba){ba=a;best={k:k,el:el};}
}
if(best&&pv&&area(pv)>=ba/1.3)return null;
return best;
}
function fwd(f,a){
if(!(frameMode&&pipOn&&kidRoute))return false;
try{kidRoute.postMessage({lq:1,t:'cmd',f:f,a:a||[]},'*');}catch(e){}
return true;
}
function emit(s,w,h,a,d){
if(isTop){window.AurexMedia.vstate(s,w,h,!!a,d||0);}
else{try{window.parent.postMessage({lq:1,t:'st',s:s,w:w,h:h,a:!!a,d:d||0,pip:pipOn?1:0},'*');}catch(e){}}
}
window.addEventListener('message',function(e){
var d=e.data;if(!d||d.lq!==1)return;
try{
if(d.t==='st'){
var k=null;
for(var i=0;i<kids.length;i++){if(kids[i].win===e.source){k=kids[i];break;}}
if(!k){k={win:e.source};kids.push(k);}
k.s=d.s;k.w=d.w;k.h=d.h;k.a=!!d.a;k.d=d.d||0;k.pip=d.pip?1:0;k.t=Date.now();
if(pipOn&&frameMode&&e.source===kidRoute&&!k.pip){try{kidRoute.postMessage({lq:1,t:'enter',a:!userPaused},'*');}catch(xe){}}
report();
}else if(d.t==='info'){
kidInfo=d.v;kidInfoAt=Date.now();
if(!isTop)window.parent.postMessage(d,'*');
}else if(d.t==='quals'){
kidQ=d.v;kidQAt=Date.now();
if(!isTop)window.parent.postMessage(d,'*');
}else if(d.t==='caps'){
kidCaps=d.v;kidCapsAt=Date.now();
if(!isTop)window.parent.postMessage(d,'*');
}else if(d.t==='subdata'){
if(isTop){try{window.AurexMedia&&window.AurexMedia.subData&&window.AurexMedia.subData(String(d.id||''),String(d.v||''));}catch(x2){}}
else window.parent.postMessage(d,'*');
}else if(d.t==='ast'){
kidAst=d;kidAstAt=Date.now();
if(isTop)reportAudio();else window.parent.postMessage(d,'*');
}else if(d.t==='resumed'){
if(isTop){
 try{
  if(window.__axResumeGen===d.gen&&!window.__axResumeEntered){
   window.__axResumeEntered=true;
   var okR=enter(true);
   var doneR=function(){try{if(window.AurexMedia&&window.AurexMedia.resumeReady)window.AurexMedia.resumeReady(!!okR,d.gen);}catch(x5){}};
   try{requestAnimationFrame(function(){requestAnimationFrame(doneR);});}catch(x6){setTimeout(doneR,40);}
  }
 }catch(x3){}
}else{try{window.parent.postMessage(d,'*');}catch(x4){}}
}else if(!isTop&&e.source===window.parent){
if(d.t==='enter')enter(!!d.a);
else if(d.t==='exit')exit();
else if(d.t==='resume'){autoResumeFrame(Number(d.sec)||0,Number(d.spd)||1,d.gen||0);}
else if(d.t==='cmd'&&typeof d.f==='string'&&/^(enter|exit|toggle|pause|resume|seek|seekAbs|rate|mute|fit|setPlay|setQuality|setCaption|syncYtCaption|fetchCaption|setSource|revive|nextTrack|prevTrack|armTransition)$/.test(d.f)&&window.__lqPip&&typeof window.__lqPip[d.f]==='function')window.__lqPip[d.f].apply(null,Array.isArray(d.a)?d.a:[]);
}
}catch(x){}
},false);
function autoResumeFrame(targetSec,spd,gen){
try{
 function fwdKids(){
  var fs=document.getElementsByTagName('iframe');
  for(var fi=0;fi<fs.length;fi++){
   try{
    var fr=fs[fi];
    if(!fr.__axResLoadHook){
     fr.__axResLoadHook=gen;
     fr.addEventListener('load',function(){try{this.contentWindow.postMessage({lq:1,t:'resume',sec:targetSec,spd:spd,gen:gen},'*');}catch(el){}},{passive:true});
    }
    fr.contentWindow.postMessage({lq:1,t:'resume',sec:targetSec,spd:spd,gen:gen},'*');
   }catch(e){}
  }
 }
 fwdKids();
 if(window.__axKidResGen===gen)return;
 window.__axKidResGen=gen;
 var tries=0,seeked=false,notified=false,mo=null;
 function stopMo(){if(mo){try{mo.disconnect();}catch(e){}mo=null;}}
 function notifyUp(){
  if(notified)return;
  notified=true;stopMo();
  try{report();pushKidInfo();}catch(e){}
  try{if(!isTop)window.parent.postMessage({lq:1,t:'resumed',gen:gen},'*');}catch(e){}
 }
 function clickPlayBtn(){
  try{if(typeof window.jwplayer==='function'){var j=window.jwplayer();if(j&&j.play){j.play(true);return;}}}catch(e){}
  try{if(window.videojs&&window.videojs.getAllPlayers){var vp=window.videojs.getAllPlayers();if(vp&&vp[0]&&vp[0].play){vp[0].play();return;}}}catch(e){}
  var sels=['.vjs-big-play-button','.vjs-poster','.jw-icon-display','.jw-display-icon-container','.jw-preview','.plyr__control--overlaid','[data-plyr="play"]','.plyr__poster','.art-state','.dplayer-play-icon','.fp-play','.player-poster','.play-overlay','.play_btn','[class*="play-btn" i]','[class*="playBtn" i]','[class*="play-button" i]','button[aria-label*="Play" i]','[role="button"][aria-label*="Play" i]'];
  for(var i=0;i<sels.length;i++){
   var el=document.querySelector(sels[i]);
   if(el){var r=el.getBoundingClientRect();if(r.width>=18&&r.height>=18){try{el.click();}catch(e){}return;}}
  }
 }
 function applyOnVideo(v){
  if(!v)return false;
  try{if(v.preload==='none'||v.preload==='metadata')v.preload='auto';}catch(e){}
  try{if(v.muted&&v.volume>0)v.muted=false;}catch(e){}
  if(targetSec>1.5&&!seeked&&v.readyState>=1){
   seeked=true;
   if(Math.abs((v.currentTime||0)-targetSec)>=4.0){try{v.currentTime=targetSec;}catch(e){}}
  }
  if(spd&&spd!==1){try{v.playbackRate=spd;}catch(e){}}
  if(v.paused&&!v.ended){doPlay(v);}
  var activeNow=(!v.paused&&!v.ended&&v.readyState>=2)||(!v.paused&&!v.ended&&v.readyState>=1&&tries>=5);
  if(activeNow&&(targetSec<=1.5||seeked||tries>=4)){notifyUp();return true;}
  return false;
 }
 function step(){
  if(window.__axKidResGen!==gen||notified){stopMo();return;}
  tries++;
  var v=cur()||document.querySelector('video');
  if(v){
   if(!v.__axResHook){
    v.__axResHook=gen;
    var onEv=function(){if(window.__axKidResGen===gen&&!notified)applyOnVideo(v);};
    v.addEventListener('loadedmetadata',onEv,{passive:true});
    v.addEventListener('canplay',onEv,{passive:true});
    v.addEventListener('playing',onEv,{passive:true});
   }
   if(applyOnVideo(v))return;
  }
  if(tries===1||tries%4===0){
   clickPlayBtn();
   fwdKids();
  }
  if(tries<95)setTimeout(step,tries<12?100:240);else stopMo();
 }
 try{
  if(document.documentElement){
   mo=new MutationObserver(function(){
    if(window.__axKidResGen!==gen||notified){stopMo();return;}
    var vm=cur()||document.querySelector('video');
    if(vm)applyOnVideo(vm);
    fwdKids();
   });
   mo.observe(document.documentElement,{childList:true,subtree:true});
  }
 }catch(em){}
 step();
}catch(e){}
}
function area(v){
var r=v.getBoundingClientRect();
var w=Math.max(0,Math.min(r.right,innerWidth)-Math.max(r.left,0));
var h=Math.max(0,Math.min(r.bottom,innerHeight)-Math.max(r.top,0));
return w*h;
}
function isDecorativeVid(v){
try{
if(!v||v.tagName!=='VIDEO')return true;
if(pipOn&&v===vid)return false;
var mp=document.getElementById('movie_player')||document.getElementById('shorts-player');
if(mp&&mp.contains&&mp.contains(v)){
if(mp.classList&&(mp.classList.contains('ad-showing')||mp.classList.contains('ad-interrupting')))return true;
return false;
}
if(v.closest&&v.closest('ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player,.vjs-ad-playing,.jw-flag-ads,.ima-ad-container,[class*="ad-container" i],[class*="ad-slot" i]'))return true;
if((v.videoWidth>0&&v.videoWidth<200)||(v.videoHeight>0&&v.videoHeight<140))return true;
var dur=v.duration;
if(isFinite(dur)&&dur>0&&dur<5.0)return true;
var rl=(v.getAttribute('role')||'').toLowerCase();
if(v.getAttribute('aria-hidden')==='true'||rl==='presentation'||rl==='img')return true;
var src=(v.currentSrc||v.getAttribute('src')||'').toLowerCase();
if(src&&/(tenor\.com|giphy\.com|twimg\.com\/tweet_video|lottiefiles\.com|lordicon\.com|doubleclick\.net|googlesyndication\.com|imasdk\.googleapis\.com|\.(?:gif|gifv|apng)(?:[?#]|$))/.test(src))return true;
var inRealP=!!(v.controls||(v.closest&&v.closest('.html5-video-player,.jwplayer,.video-js,.plyr,.artplayer-app,.dplayer,.xgplayer,.shaka-video-container,.clappr-player,[data-plyr],.vjs-tech')));
var silent=!!(v.muted||v.volume<0.01);
var noAudio=(typeof v.webkitAudioDecodedByteCount==='number'&&v.currentTime>1.2&&v.webkitAudioDecodedByteCount===0);
var cid='';
try{var pe=v.parentElement,gp=pe&&pe.parentElement;cid=((typeof v.className==='string'?v.className:'')+' '+(v.id||'')+' '+(pe&&typeof pe.className==='string'?pe.className:'')+' '+(gp&&typeof gp.className==='string'?gp.className:'')).toLowerCase();}catch(ec){}
if(/(?:^|[\s_-])(ad-video|preroll|midroll|sponsor-video)(?:$|[\s_-])/.test(cid))return true;
if(!inRealP&&(silent||noAudio)){
var isBgCover=false;
try{var cs=getComputedStyle(v);isBgCover=(cs.objectFit==='cover'&&(cs.position==='fixed'||cs.position==='absolute'||parseInt(cs.zIndex,10)<0||cs.pointerEvents==='none'));}catch(ecs){}
if(v.loop&&isBgCover)return true;
if(v.loop&&(!isFinite(dur)||dur<=60))return true;
if(isBgCover&&(!isFinite(dur)||dur<=45))return true;
if(/(?:^|[\s_-])(hero|banner|background|bg-?vid|ambient|decorative|showcase|promo|feature-vid|gif|sticker|emoji|avatar|hover|preview|thumb|thumbnail|teaser|spinner|loader)(?:$|[\s_-])/.test(cid)&&(!isFinite(dur)||dur<=60))return true;
if(v.closest&&v.closest('a[href],button,header,nav')&&(!isFinite(dur)||dur<=45))return true;
}
if(isFinite(dur)&&dur>=30&&(!v.videoWidth||(v.videoWidth>=200&&v.videoHeight>=140)))return false;
if(src&&/(?:\/|[-_])(?:bg-?vid|ambient|decorative|spinner|loader|sticker|emoji|hover-?preview)(?:\/|[-_.]|$)/.test(src))return true;
if(v.autoplay&&(silent||noAudio)&&!inRealP&&(v.loop||(isFinite(dur)&&dur>0&&dur<=20)))return true;
if((silent||noAudio)&&(!isFinite(dur)||dur<20)&&v.videoWidth<360){
try{if(getComputedStyle(v).pointerEvents==='none')return true;}catch(e){}
}
return false;
}catch(e){return false;}
}
function isAudibleVid(v){
try{
if(!v||v.muted||v.volume<0.01)return false;
if(typeof v.webkitAudioDecodedByteCount==='number'&&v.currentTime>1.0&&v.webkitAudioDecodedByteCount===0&&(v.loop||!v.controls))return false;
return true;
}catch(e){return false;}
}
var PURE_AUDIO_HOST_RE=/(^|\.)(spotify\.com|soundcloud\.com|music\.apple\.com|music\.amazon\.|jiosaavn\.com|gaana\.com|wynk\.in|tidal\.com|deezer\.com|pandora\.com|audible\.|bandcamp\.com|mixcloud\.com|pocketcasts\.com|overcast\.fm|podcasts\.apple\.com)$/i;
function isPureAudioSite(){
try{return PURE_AUDIO_HOST_RE.test(location.hostname||'');}catch(e){return false;}
}
function isElemVisible(v){
try{
if(!v||!v.isConnected)return false;
var el=v,steps=0;
while(el&&el.nodeType===1&&steps<8){
steps++;
var cs=getComputedStyle(el);
if(cs&&(cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity)<0.08))return false;
el=el.parentElement;
}
return true;
}catch(e){return true;}
}
function isYtMusicVideoMode(v){
try{
if((location.hostname||'').toLowerCase()!=='music.youtube.com')return true;
if(!v||!v.videoWidth||!v.videoHeight)return false;
var pl=document.querySelector('ytmusic-player');
if(pl){
var ui=(pl.getAttribute('player-ui-state')||'').toUpperCase();
if(ui==='PLAYER_BAR_ONLY'||ui==='MINIPLAYER'||ui==='INACTIVE')return false;
var pm=(pl.getAttribute('playback-mode')||'').toUpperCase();
if(pm==='ATV_PREFERRED'||pm==='AUDIO_ONLY')return false;
if(pm==='OMV_PREFERRED')return isElemVisible(v)&&area(v)>=9600;
}
var av=document.querySelector('ytmusic-av-toggle');
if(av){
var vb=av.querySelector('.video-button');
if(vb&&vb.getAttribute('aria-pressed')==='false')return false;
var sb=av.querySelector('.song-button');
if(sb&&sb.getAttribute('aria-pressed')==='true')return false;
}
var si=document.getElementById('song-image');
if(si){
var ics=getComputedStyle(si),ir=si.getBoundingClientRect();
if(ics&&ics.display!=='none'&&ics.visibility!=='hidden'&&parseFloat(ics.opacity)>0.35&&ir.width>90&&ir.height>90)return false;
}
var sv=document.getElementById('song-video');
if(sv){
var scs=getComputedStyle(sv);
if(scs&&(scs.display==='none'||scs.visibility==='hidden'||parseFloat(scs.opacity)<0.1))return false;
}
return isElemVisible(v)&&area(v)>=9600;
}catch(e){return false;}
}
function isRealVideoEl(v){
try{
if(!v||v.tagName!=='VIDEO')return false;
if(isPureAudioSite())return false;
if(!v.videoWidth||!v.videoHeight)return false;
if(isDecorativeVid(v))return false;
if((location.hostname||'').toLowerCase()==='music.youtube.com')return isYtMusicVideoMode(v);
if(pipOn&&v===vid)return true;
if(!isElemVisible(v))return false;
return area(v)>=12000;
}catch(e){return false;}
}
function playingVideo(){
if(isPureAudioSite())return null;
var best=null,bestScore=0,vs=document.getElementsByTagName('video');
for(var i=0;i<vs.length;i++){
var v=vs[i];
if(v.paused||v.ended||v.readyState<2)continue;
if(!isRealVideoEl(v))continue;
var a=area(v);
var sc=a+(isAudibleVid(v)?5000000:0);
if(sc>bestScore){best=v;bestScore=sc;}
}
return best;
}
function cur(){
if(vid&&vid.isConnected&&isRealVideoEl(vid))return vid;
return playingVideo()||(last&&last.isConnected&&isRealVideoEl(last)?last:null);
}
function isVidBuffering(v){
try{
if(!v||v.ended)return false;
var mp=ytp();
if(mp&&mp.getPlayerState){
var ps=mp.getPlayerState();
if(ps===3)return true;
}
if(!v.paused&&v.readyState<3)return true;
return false;
}catch(e){return false;}
}
function ownState(){
var v=null,s=0;
if(isPureAudioSite())return {s:0,w:0,h:0,a:false,d:0};
if(!isTop&&(innerWidth<200||innerHeight<110))return {s:0,w:0,h:0,a:false,d:0};
var now=Date.now();
var skipping=skipLoadUntil&&now<skipLoadUntil&&!userPaused;
var skipReadyAge=(now-skipAt)>=850;
if(pipOn&&vid&&vid.isConnected&&!frameMode){
v=vid;last=vid;
if(skipping){
var readyNow=!vid.paused&&!vid.ended&&vid.readyState>=3&&!isVidBuffering(vid);
if(readyNow&&(skipSawLoad||skipReadyAge||!skipBefore||didAdvance(skipBefore))){skipLoadUntil=0;s=1;}
else{if(vid.paused||vid.readyState<3||isVidBuffering(vid))skipSawLoad=true;s=3;}
}else if(vid.paused||vid.ended){s=2;}
else if(isVidBuffering(vid)){s=3;}
else{s=1;}
}else{
v=playingVideo();
if(v){
last=v;
if(isVidBuffering(v)){skipSawLoad=true;s=3;}
else if(skipping&&skipBefore&&!skipSawLoad&&!skipReadyAge&&!didAdvance(skipBefore)){s=3;}
else{if(skipping)skipLoadUntil=0;s=1;}
}else if(skipping&&pipOn){
skipSawLoad=true;
v=last&&last.isConnected?last:null;
s=3;
}else if(last&&last.isConnected&&last.paused&&!last.ended&&isRealVideoEl(last)){v=last;s=2;}
}
var vd=(v&&isFinite(v.duration)&&v.duration>0)?Math.round(v.duration):0;
return {s:s,w:v?v.videoWidth:0,h:v?v.videoHeight:0,a:!!(v&&isAudibleVid(v)),d:vd};
}
function report(){
try{
var o=ownState(),s=o.s,w=o.w,h=o.h,a=!!o.a,d=o.d||0;
if(frameMode&&pipOn){
var kr=kidState(true);
if(kr){s=kr.s;w=kr.w;h=kr.h;a=!!kr.a;d=kr.d||0;}else{s=1;a=true;}
}else if(s!==1){
var kb=kidState(false);
if(kb&&(kb.s===1||s===0)){s=kb.s;w=kb.w;h=kb.h;a=!!kb.a;d=kb.d||0;}
}
var k=s+':'+(a?1:0)+':'+(h?Math.round(w/h*40):0)+':'+(d>0?(d<5?1:2):0);
if(k!==sig||!isTop){sig=k;emit(s,w,h,a,d);}
}catch(e){}
}
function block(e){if(pipOn||audioPipOn){e.stopImmediatePropagation();}}
document.addEventListener('visibilitychange',block,true);
window.addEventListener('pagehide',block,true);
window.addEventListener('blur',block,true);
var allow=false,allowUntil=0;
function open_(){return allow||Date.now()<allowUntil;}
function trackMediaEl(el){
try{
if(!el||el.__lqTracked)return;
el.__lqTracked=true;
if(mediaEls.length>=16){
var kept=[];
for(var i=0;i<mediaEls.length;i++){var m=mediaEls[i];if(m&&(!m.paused||m.isConnected))kept.push(m);}
mediaEls=kept.slice(-12);
}
mediaEls.push(el);
['play','playing','pause','ended','emptied','waiting','stalled','canplay','loadstart','loadeddata','timeupdate'].forEach(function(ev){
el.addEventListener(ev,function(){
if(ev==='timeupdate'){
if(skipLoadUntil&&el.readyState>=3&&!el.paused&&!el.ended&&(skipSawLoad||Date.now()-skipAt>=650||didAdvance(skipBefore))){
skipLoadUntil=0;
report();reportAudio(true);
}
return;
}
if(ev==='play'||ev==='playing'||ev==='canplay'||ev==='loadeddata'){
if(!isRealVideoEl(el)){lastAudio=el;audioUserPaused=false;}
if(ev==='playing'&&el.readyState>=3&&skipLoadUntil&&(skipSawLoad||Date.now()-skipAt>=500||!skipBefore||didAdvance(skipBefore))){skipLoadUntil=0;}
setTimeout(function(){report();reportAudio(true);},35);
}else if(ev==='waiting'||ev==='stalled'||ev==='loadstart'){
if(skipLoadUntil)skipSawLoad=true;
setTimeout(function(){report();reportAudio(true);},35);
}else{
if(ev==='emptied'&&skipLoadUntil)skipSawLoad=true;
setTimeout(function(){report();reportAudio();},120);
}
},false);
});
}catch(e){}
}
function onMetaPoke(){
try{
setTimeout(function(){reportAudio(true);},30);
setTimeout(function(){reportAudio(true);},320);
setTimeout(function(){reportAudio(true);},950);
}catch(e){}
}
try{
if(navigator.mediaSession&&!navigator.mediaSession.__lqHooked){
var msProto=Object.getPrototypeOf(navigator.mediaSession);
if(msProto&&typeof msProto.setActionHandler==='function'&&!msProto.setActionHandler.__lqHooked){
var pSah=msProto.setActionHandler;
var wSah=function(act,fn){
try{if(typeof fn==='function')msHandlers[act]=fn;else if(fn===null&&act!=='nexttrack'&&act!=='previoustrack')delete msHandlers[act];}catch(e){}
try{setTimeout(reportAudio,80);}catch(e){}
return pSah.apply(this,arguments);
};
wSah.__lqHooked=true;
try{msProto.setActionHandler=wSah;}catch(e){
var oSah=navigator.mediaSession.setActionHandler.bind(navigator.mediaSession);
navigator.mediaSession.setActionHandler=function(act,fn){
try{if(typeof fn==='function')msHandlers[act]=fn;else if(fn===null&&act!=='nexttrack'&&act!=='previoustrack')delete msHandlers[act];}catch(e){}
try{setTimeout(reportAudio,80);}catch(e){}
return oSah(act,fn);
};
}
}
try{
if(typeof window.MediaMetadata==='function'&&!window.MediaMetadata.__lqWrapped){
var OrigMM=window.MediaMetadata;
var WrappedMM=function(init){
if(init&&typeof init==='object'){
lastCreatedMeta={
title:(init.title||'').trim(),
artist:(init.artist||init.album||'').trim(),
artwork:Array.isArray(init.artwork)?init.artwork.slice():[]
};
lastCreatedMetaAt=Date.now();
onMetaPoke();
}
return new OrigMM(init);
};
WrappedMM.prototype=OrigMM.prototype;
WrappedMM.__lqWrapped=true;
window.MediaMetadata=WrappedMM;
}
}catch(e){}
try{
var mdDesc=msProto&&Object.getOwnPropertyDescriptor(msProto,'metadata');
if(mdDesc&&mdDesc.set&&mdDesc.configurable){
Object.defineProperty(msProto,'metadata',{
configurable:true,enumerable:mdDesc.enumerable,
get:function(){return mdDesc.get?mdDesc.get.call(this):undefined;},
set:function(v){
if(v&&typeof v==='object'){
lastCreatedMeta={
title:(v.title||'').trim(),
artist:(v.artist||v.album||'').trim(),
artwork:v.artwork?Array.prototype.slice.call(v.artwork):[]
};
lastCreatedMetaAt=Date.now();
}
var r=mdDesc.set.call(this,v);
onMetaPoke();
return r;
}
});
}
}catch(e){}
navigator.mediaSession.__lqHooked=true;
}
}catch(e){}
try{
var td=Object.getOwnPropertyDescriptor(Document.prototype,'title');
if(td&&td.set&&td.configurable&&!Document.prototype.__lqTitHooked){
Document.prototype.__lqTitHooked=true;
Object.defineProperty(Document.prototype,'title',{
configurable:true,enumerable:td.enumerable,
get:function(){return td.get?td.get.call(this):'';},
set:function(v){
var prev=td.get?td.get.call(this):'';
var r=td.set.call(this,v);
if(v!==prev&&(audioPipOn||pipOn||lastAudio||isPureAudioSite())){onMetaPoke();}
return r;
}
});
}
}catch(e){}
var spDomObs=null,spObsBound=false;
function bindMetaObservers(){
try{
if(typeof MutationObserver==='undefined')return;
if(!spObsBound){
var titEl=document.querySelector('title');
if(titEl){
new MutationObserver(function(){
if(audioPipOn||pipOn||lastAudio||isPureAudioSite())onMetaPoke();
}).observe(titEl,{childList:true,characterData:true,subtree:true});
spObsBound=true;
}
}
if(location.hostname.toLowerCase().indexOf('spotify.com')>=0&&!spDomObs){
var bar=document.querySelector('[data-testid="now-playing-widget"],[data-testid="now-playing-bar"],footer');
if(bar){
var mT=0;
spDomObs=new MutationObserver(function(){
if(mT)return;
mT=setTimeout(function(){mT=0;reportAudio(true);},120);
});
spDomObs.observe(bar,{childList:true,characterData:true,subtree:true,attributes:true,attributeFilter:['src','srcset','aria-label','href']});
}
}
}catch(e){}
}
if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',bindMetaObservers,{once:true});}
else{bindMetaObservers();}
setTimeout(bindMetaObservers,1500);
setTimeout(bindMetaObservers,4000);
try{
if(isTop&&(location.hostname||'').toLowerCase().indexOf('spotify.com')>=0&&!window.__lqSpNetHook){
window.__lqSpNetHook=1;
function spImgFromMeta(u){
if(!u)return '';
var s=String(u).trim();
if(s.indexOf('spotify:image:')===0)return 'https://i.scdn.co/image/'+s.slice(14);
if(s.indexOf('//')===0)return 'https:'+s;
if(s.indexOf('http')===0)return s;
return '';
}
function spExtractTrackObj(obj,depth){
if(!obj||typeof obj!=='object'||depth>6)return null;
try{
var tr=obj.track||obj.current_track||obj.item;
if(tr&&typeof tr==='object'){
var m=tr.metadata;
if(m&&typeof m==='object'){
if(m.is_advertisement==='true'||m.is_advertisement===true)return null;
var t=(m.title||m.track_title||tr.name||'').trim();
if(t){
var ars=[];
if(m.artist_name)ars.push(String(m.artist_name).trim());
for(var ai=1;ai<=3;ai++){if(m['artist_name:'+ai])ars.push(String(m['artist_name:'+ai]).trim());}
var ar=ars.filter(Boolean).join(', ')||(m.album_title||'').trim();
var art=spImgFromMeta(m.image_xlarge_url||m.image_large_url||m.image_url||m.image_small_url||'');
return {t:t,ar:ar,art:art};
}
}
if(tr.name&&typeof tr.name==='string'){
var ar2='';
if(Array.isArray(tr.artists)){
ar2=tr.artists.map(function(a){return a&&a.name?String(a.name).trim():'';}).filter(Boolean).join(', ');
}
var art2='';
if(tr.album&&Array.isArray(tr.album.images)&&tr.album.images.length){
art2=spImgFromMeta(tr.album.images[0].url||'');
}
return {t:tr.name.trim(),ar:ar2,art:art2};
}
}
var keys=['player_state','state','cluster','track_window','playback_state','update'];
for(var k=0;k<keys.length;k++){
if(obj[keys[k]]&&typeof obj[keys[k]]==='object'){
var hit=spExtractTrackObj(obj[keys[k]],depth+1);
if(hit)return hit;
}
}
if(Array.isArray(obj.payloads)){
for(var p=0;p<obj.payloads.length;p++){
var pl=obj.payloads[p];
if(typeof pl==='string'&&pl.charAt(0)==='{'){try{pl=JSON.parse(pl);}catch(e){pl=null;}}
if(pl&&typeof pl==='object'){
var ph=spExtractTrackObj(pl,depth+1);
if(ph)return ph;
}
}
}
}catch(e){}
return null;
}
function spConsumeText(txt){
if(!txt||typeof txt!=='string'||txt.length<24||txt.length>450000)return;
if(txt.indexOf('artist_name')<0&&txt.indexOf('image_url')<0&&txt.indexOf('player_state')<0&&txt.indexOf('current_track')<0)return;
try{
var j=JSON.parse(txt);
var res=spExtractTrackObj(j,0);
if(res&&res.t){
var changed=(res.t!==spNetT)||(res.ar&&res.ar!==spNetAr)||(res.art&&res.art!==spNetArt);
if(changed){
spNetT=res.t;
if(res.ar)spNetAr=res.ar;
if(res.art)spNetArt=res.art;
spNetAt=Date.now();
if(skipLoadUntil)skipLoadUntil=0;
reportAudio(true);
setTimeout(function(){reportAudio(true);},220);
}
}
}catch(e){}
}
var SP_NET_RE=/spotify\.com\/.*(connect-state|track-playback|me\/player|melody|state)/i;
if(typeof window.WebSocket==='function'&&!window.WebSocket.__lqSp){
var OrigWS=window.WebSocket;
var WrappedWS=function(url,protocols){
var ws=(arguments.length>1)?new OrigWS(url,protocols):new OrigWS(url);
try{
if(typeof url==='string'&&url.indexOf('spotify.com')>=0){
ws.addEventListener('message',function(ev){
try{if(typeof ev.data==='string')spConsumeText(ev.data);}catch(e){}
},false);
}
}catch(e){}
return ws;
};
WrappedWS.prototype=OrigWS.prototype;
WrappedWS.CONNECTING=OrigWS.CONNECTING;
WrappedWS.OPEN=OrigWS.OPEN;
WrappedWS.CLOSING=OrigWS.CLOSING;
WrappedWS.CLOSED=OrigWS.CLOSED;
WrappedWS.__lqSp=true;
window.WebSocket=WrappedWS;
}
if(typeof window.fetch==='function'&&!window.fetch.__lqSp){
var spOrigF=window.fetch;
var spWrapF=function(input,init){
try{
var u=(typeof input==='string')?input:(input&&typeof input.url==='string'?input.url:'');
if(u&&SP_NET_RE.test(u)){
if(init&&typeof init.body==='string')spConsumeText(init.body);
var pr=spOrigF.apply(this,arguments);
if(pr&&pr.then){
pr.then(function(resp){
try{if(resp&&resp.clone)resp.clone().text().then(spConsumeText).catch(function(){});}catch(e){}
}).catch(function(){});
}
return pr;
}
}catch(e){}
return spOrigF.apply(this,arguments);
};
spWrapF.__lqSp=true;
window.fetch=spWrapF;
}
if(window.XMLHttpRequest&&XMLHttpRequest.prototype&&!XMLHttpRequest.prototype.__lqSp){
var sxO=XMLHttpRequest.prototype.open,sxS=XMLHttpRequest.prototype.send;
XMLHttpRequest.prototype.open=function(m,u){this.__lqSpU=typeof u==='string'?u:'';return sxO.apply(this,arguments);};
XMLHttpRequest.prototype.send=function(body){
try{
if(this.__lqSpU&&SP_NET_RE.test(this.__lqSpU)){
if(typeof body==='string')spConsumeText(body);
this.addEventListener('load',function(){try{if(typeof this.responseText==='string')spConsumeText(this.responseText);}catch(e){}},false);
}
}catch(e){}
return sxS.apply(this,arguments);
};
XMLHttpRequest.prototype.__lqSp=true;
}
}
}catch(e){}
try{
var MP=HTMLMediaElement.prototype,oPause=MP.pause,oPlay=MP.play;
MP.pause=function(){
var userTapNow=(Date.now()-(window.__aurexLastTapAt||0))<1500;
if(!userTapNow){
if(pipOn&&this===vid&&!allow)return;
if(audioPipOn&&(this===lastAudio||this.tagName==='AUDIO')&&!allow&&!audioUserPaused)return;
if(retUntil&&this===retVid&&Date.now()<retUntil&&!allow)return;
}else{
retUntil=0;retPlay=false;pipTransUntil=0;window.__aurexBgTransitionUntil=0;
if(syncIv){clearInterval(syncIv);syncIv=0;}
}
return oPause.apply(this,arguments);
};
MP.play=function(){
trackMediaEl(this);
if(hold&&this===holdVid&&!open_())return Promise.resolve();
if(pipOn&&this===vid&&userPaused&&!open_())return Promise.resolve();
if(audioPipOn&&(this===lastAudio||this.tagName==='AUDIO')&&audioUserPaused&&!open_())return Promise.resolve();
return oPlay.apply(this,arguments);
};
}catch(e){}
try{
var blockFs=function(proto,names){
names.forEach(function(n){
var o=proto[n];if(typeof o!=='function')return;
proto[n]=function(){
if(pipOn){try{return Promise.resolve();}catch(e){return undefined;}}
try{
if(isTop&&!hold&&window.AurexMedia&&window.AurexMedia.fullscreen){
var pv=playingVideo();
if(pv&&(this===pv||(this.contains&&this.contains(pv))||(pv.contains&&pv.contains(this)))&&enter(true)){
window.AurexMedia.fullscreen();
return Promise.resolve();
}
}
}catch(e){}
return o.apply(this,arguments);
};
});
};
blockFs(Element.prototype,['requestFullscreen','webkitRequestFullscreen','webkitRequestFullScreen','mozRequestFullScreen','msRequestFullscreen']);
blockFs(HTMLVideoElement.prototype,['webkitEnterFullscreen','webkitEnterFullScreen']);
}catch(e){}
document.addEventListener('timeupdate',function(e){var t=e.target;if(t&&t.tagName==='VIDEO'&&!t.paused)lastPlayAt=Date.now();},true);
function endRetGuard(){window.__aurexLastTapAt=Date.now();retUntil=0;retPlay=false;pipTransUntil=0;window.__aurexBgTransitionUntil=0;if(syncIv){clearInterval(syncIv);syncIv=0;}}
['pointerdown','touchstart','click','keydown'].forEach(function(ev){document.addEventListener(ev,endRetGuard,true);});
document.addEventListener('touchstart',function(){hold=false;holdVid=null;},true);
function doPlay(v){allow=true;try{var p=oPlayCall(v);if(p&&p.catch)p.catch(function(){});}catch(e){}allow=false;}
function oPlayCall(v){return HTMLMediaElement.prototype.play.call(v);}
function doPause(v){allow=true;try{v.pause();}catch(e){}allow=false;}
function armTransition(ms){
if(fwd('armTransition',[ms]))return;
var d=ms||4800;
pipTransUntil=Math.max(pipTransUntil,Date.now()+d);
userPaused=false;
window.__aurexExplicitUserPause=false;
window.__aurexBgWasPlaying=true;
window.__aurexBgTransitionStart=Date.now();
window.__aurexBgTransitionUntil=Math.max(window.__aurexBgTransitionUntil||0,Date.now()+d);
}
function onNativePause(){
if(!pipOn||allow)return;
if(pipTransUntil&&Date.now()<pipTransUntil&&vid&&vid.paused&&!vid.ended&&!window.__aurexExplicitUserPause){
userPaused=false;
var mp=ytp();
allow=true;try{if(mp&&mp.playVideo)mp.playVideo();}catch(e){}allow=false;
doPlay(vid);
setTimeout(function(){
if(pipOn&&vid&&vid.paused&&!vid.ended&&!userPaused&&!window.__aurexExplicitUserPause){
var mp2=ytp();
allow=true;try{if(mp2&&mp2.playVideo)mp2.playVideo();}catch(e){}allow=false;
doPlay(vid);
}
},120);
return;
}
if(vid&&vid.paused&&!vid.ended)userPaused=true;
setTimeout(report,120);
}
function onNativePlay(){if(pipOn){userPaused=false;setTimeout(report,120);}}
var impEls=[],wdObs=null,wdRaf=0,wdIv=0,wdCount=0,wdT0=0;
function imp(el,prop,val){
try{
var sv=el.__lqSv;
if(!sv){sv=el.__lqSv={};impEls.push(el);}
if(!(prop in sv))sv[prop]=[el.style.getPropertyValue(prop),el.style.getPropertyPriority(prop)];
if(el.style.getPropertyValue(prop)!==val||el.style.getPropertyPriority(prop)!=='important')el.style.setProperty(prop,val,'important');
}catch(e){}
}
function restoreImp(){
for(var i=0;i<impEls.length;i++){
var el=impEls[i],sv=el.__lqSv;if(!sv)continue;
try{for(var p in sv){var o=sv[p];if(o[0])el.style.setProperty(p,o[0],o[1]);else el.style.removeProperty(p);}}catch(e){}
try{delete el.__lqSv;}catch(e){el.__lqSv=null;}
}
impEls=[];
}
var ANC_STY=[['transform','none'],['translate','none'],['scale','none'],['rotate','none'],['filter','none'],['perspective','none'],
['contain','none'],['container-type','normal'],['clip-path','none'],['mask','none'],['backdrop-filter','none'],['will-change','auto'],
['overflow','visible'],['opacity','1'],['transition','none'],['animation','none'],['content-visibility','visible']];
function applyLayout(){
var v=vid;if(!v||!v.isConnected)return;
var oz=(offX||offY)?true:false;
var vs=[['position','fixed'],['left',offX+'px'],['top',offY+'px'],['right',oz?'auto':'0'],['bottom',oz?'auto':'0'],['width','100vw'],['height','100vh'],
['min-width','0'],['min-height','0'],['max-width','none'],['max-height','none'],['margin','0'],['padding','0'],['border','0'],['outline','0'],['box-sizing','border-box'],
['transform',zoomV===1?'none':'scale('+zoomV+')'],['object-fit',fitMode],['background','#000'],['z-index','2147483647'],
['opacity','1'],['visibility','visible'],['display','block'],['pointer-events','none'],['transition','none'],['animation','none'],
['filter','none'],['translate','none'],['scale','none'],['rotate','none']];
var i,j;
for(i=0;i<vs.length;i++)imp(v,vs[i][0],vs[i][1]);
"""
private val PIP_JS_P2 = """for(i=0;i<marked.length;i++)for(j=0;j<ANC_STY.length;j++)imp(marked[i],ANC_STY[j][0],ANC_STY[j][1]);
hideSiblings();
compensate();
}
function hideSiblings(){
try{
var c=vid;
while(c&&c.parentNode&&c!==document.body&&c!==document.documentElement){
var p=c.parentNode;
if(p.children){
for(var si=0;si<p.children.length;si++){
var ch=p.children[si];
if(ch===c||ch.nodeType!==1)continue;
var tn=ch.tagName;
if(tn==='STYLE'||tn==='SCRIPT'||tn==='LINK')continue;
imp(ch,'display','none');imp(ch,'visibility','hidden');imp(ch,'opacity','0');imp(ch,'pointer-events','none');
}
}
c=p.host||p;
}
}catch(e){}
}
var offX=0,offY=0;
function compensate(){
try{
var v=vid;if(!v||!v.isConnected)return;
for(var k=0;k<3;k++){
var r=v.getBoundingClientRect();
if(!(r.width>0)||!(r.height>0))return;
var dx=(r.left+r.width/2)-innerWidth/2,dy=(r.top+r.height/2)-innerHeight/2;
if(Math.abs(dx)<=1&&Math.abs(dy)<=1)return;
offX-=dx;offY-=dy;
imp(v,'left',offX+'px');imp(v,'top',offY+'px');imp(v,'right','auto');imp(v,'bottom','auto');
}
}catch(e){}
}
function layoutOk(){
try{
var v=vid;if(!v||!v.isConnected)return true;
var cs=getComputedStyle(v);
if(cs.position!=='fixed'||cs.visibility!=='visible'||cs.display==='none'||cs.transitionDuration.replace(/[0s,\s]/g,'')!=='')return false;
var W=innerWidth,H=innerHeight;
if(Math.abs(parseFloat(cs.width)-W)>1.5||Math.abs(parseFloat(cs.height)-H)>1.5)return false;
if(zoomV===1){var r=v.getBoundingClientRect();if(Math.abs(r.left)>1.5||Math.abs(r.top)>1.5||Math.abs(r.width-W)>1.5||Math.abs(r.height-H)>1.5)return false;}
return true;
}catch(e){return true;}
}
function retarget(nv){
try{
if(vid){try{vid.removeEventListener('pause',onNativePause);vid.removeEventListener('play',onNativePlay);}catch(e){}}
var n=document.querySelectorAll('['+ATTR+'],['+ANC+']');
for(var i=0;i<n.length;i++){n[i].removeAttribute(ATTR);n[i].removeAttribute(ANC);}
for(var j=0;j<marked.length;j++){try{marked[j].removeAttribute(ANC);marked[j].removeAttribute(ATTR);}catch(e){}}
marked=[];restoreImp();stopWatchdog();
vid=nv;last=nv;offX=0;offY=0;userPaused=nv.paused&&!nv.ended;
vid.addEventListener('pause',onNativePause);vid.addEventListener('play',onNativePlay);
vid.setAttribute(ATTR,'1');
for(var el=vid.parentNode;el;el=el.parentNode||el.host){
if(el.nodeType===1){if(el===document.documentElement)break;el.setAttribute(ANC,'1');marked.push(el);}
}
applyLayout();startWatchdog();
setTimeout(report,60);
}catch(e){}
}
function enforce(){
if(!pipOn)return;
if(!frameMode&&(!vid||!vid.isConnected||(vid.paused&&!vid.ended&&!userPaused))){
var nv=playingVideo();
if(nv&&nv!==vid){retarget(nv);return;}
}
if(!vid||!vid.isConnected)return;
if(layoutOk())return;
var now=Date.now();
if(now-wdT0>1000){wdT0=now;wdCount=0;}
if(++wdCount>120)return;
applyLayout();
}
function schedEnforce(){
if(wdRaf||!pipOn)return;
try{wdRaf=requestAnimationFrame(function(){wdRaf=0;enforce();});}catch(e){wdRaf=0;enforce();}
}
var vfLastAt=0,vfLastT=-1,vfLastF=-1,vfRevAt=0,vfCbId=0,vfVid=null;
function hookVfc(v){
try{
if(!v||frameMode||typeof v.requestVideoFrameCallback!=='function')return;
if(vfVid===v&&vfCbId)return;
vfVid=v;vfLastAt=Date.now();
var onF=function(){
vfCbId=0;
if(!pipOn||vid!==v)return;
vfLastAt=Date.now();
try{vfCbId=v.requestVideoFrameCallback(onF);}catch(e){}
};
vfCbId=v.requestVideoFrameCallback(onF);
}catch(e){}
}
function checkFrozenFrame(){
try{
if(!pipOn||frameMode)return;
var v=cur();
if(!v||v.paused||v.ended||v.readyState<3||isAd(ytp())){vfLastT=-1;vfLastF=-1;return;}
hookVfc(v);
var now=Date.now(),ct=v.currentTime||0,fc=frames(v);
if(vfLastT<0){vfLastT=ct;vfLastF=fc;if(!vfLastAt)vfLastAt=now;return;}
var dt=ct-vfLastT;
if(dt>=0.75){
var hasVfc=typeof v.requestVideoFrameCallback==='function';
var stalled=hasVfc?(now-vfLastAt>=1150):(fc>=0&&fc===vfLastF);
vfLastT=ct;vfLastF=fc;
if(stalled&&(now-vfRevAt>2400)){
vfRevAt=now;
revive(true);
}
}else if(dt<-0.2){vfLastT=ct;vfLastF=fc;}
}catch(e){}
}
function onLayoutEvent(){
offX=0;offY=0;
schedEnforce();
setTimeout(function(){if(pipOn){offX=0;offY=0;applyLayout();}},120);
setTimeout(function(){if(pipOn){offX=0;offY=0;applyLayout();}},420);
}
function startWatchdog(){
stopWatchdog();
vfLastAt=Date.now();vfLastT=-1;vfLastF=-1;
try{
wdObs=new MutationObserver(function(ms){
var hasChild=false;
for(var mi=0;mi<ms.length;mi++){if(ms[mi].type==='childList'){hasChild=true;break;}}
if(hasChild)hideSiblings();
enforce();
});
var cfg={attributes:true,attributeFilter:['style','class','hidden','width','height']};
var ancCfg={attributes:true,attributeFilter:['style','class','hidden','width','height'],childList:true};
wdObs.observe(vid,cfg);
for(var i=0;i<marked.length;i++)wdObs.observe(marked[i],ancCfg);
}catch(e){wdObs=null;}
if(vid&&!frameMode)hookVfc(vid);
window.addEventListener('resize',onLayoutEvent,true);
window.addEventListener('orientationchange',onLayoutEvent,true);
wdIv=setInterval(function(){schedEnforce();checkFrozenFrame();},400);
}
function stopWatchdog(){
try{if(wdObs)wdObs.disconnect();}catch(e){}
wdObs=null;
try{if(vfVid&&vfCbId&&vfVid.cancelVideoFrameCallback)vfVid.cancelVideoFrameCallback(vfCbId);}catch(e){}
vfCbId=0;vfVid=null;vfLastT=-1;vfLastF=-1;
window.removeEventListener('resize',onLayoutEvent,true);
window.removeEventListener('orientationchange',onLayoutEvent,true);
if(wdIv){clearInterval(wdIv);wdIv=0;}
if(wdRaf){try{cancelAnimationFrame(wdRaf);}catch(e){}wdRaf=0;}
}
function enter(autoPlay){
if(pipOn&&vid&&vid.isConnected){if(autoPlay&&!frameMode){userPaused=false;if(vid.paused&&!vid.ended)doPlay(vid);}return true;}
var pv=playingVideo(),kf=pickKid(pv,false);
var v=kf?kf.el:(pv||null);
if(!v){
var vs=document.getElementsByTagName('video'),bestScore=-1;
for(var i=0;i<vs.length;i++){
var cand=vs[i],a=area(cand);
if(a<9600)continue;
var hasSrc=!!(cand.currentSrc||cand.src);
var sc=a+(hasSrc?500000:0)+(!cand.paused&&!cand.ended?1000000:0)+((isFinite(cand.duration)&&cand.duration>5)?400000:0)+(cand.videoWidth>0?200000:0);
if(sc>bestScore){bestScore=sc;v=cand;}
}
}
if(!v&&last&&last.isConnected)v=last;
if(!v){kf=pickKid(null,true);if(kf)v=kf.el;}
if(!v)return false;
frameMode=!!kf;kidRoute=kf?kf.k.win:null;
var loading=!frameMode&&v.readyState<3&&!v.ended;
var hiccup=!frameMode&&v.paused&&!v.ended&&(autoPlay||loading||(lastPlayAt>0&&Date.now()-lastPlayAt<1500));
vid=v;pipOn=true;window.__lqPipOn=true;try{if(window.__aurexDark&&window.__aurexDark.syncPip)window.__aurexDark.syncPip(true);}catch(ed){}userPaused=(frameMode||hiccup||autoPlay)?false:(v.paused&&!v.ended);offX=0;offY=0;
try{
Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});
Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});
}catch(e){}
if(!frameMode){
vid.addEventListener('pause',onNativePause);vid.addEventListener('play',onNativePlay);
try{
if(!('__lqOldPoster' in vid))vid.__lqOldPoster=vid.hasAttribute('poster')?vid.getAttribute('poster'):null;
vid.removeAttribute('poster');
}catch(e){}
}
st=document.createElement('style');st.id='__lqPipStyle';
st.textContent='html,body{overflow:hidden!important;background:#000!important;filter:none!important;-webkit-filter:none!important;backdrop-filter:none!important}'
+'html>*:not(body):not(head){display:none!important}'
+'body *:not(['+ATTR+']):not(['+ANC+']){visibility:hidden!important;opacity:0!important;pointer-events:none!important}body *::before,body *::after{visibility:hidden!important}'
+'['+ANC+']{transform:none!important;filter:none!important;perspective:none!important;contain:none!important;content-visibility:visible!important;clip-path:none!important;backdrop-filter:none!important;will-change:auto!important;overflow:visible!important;opacity:1!important;background:none!important;border:0!important;box-shadow:none!important}'
+'html body video['+ATTR+'],html body iframe['+ATTR+']{visibility:visible!important;display:block!important;position:fixed!important;left:0!important;top:0!important;right:0!important;bottom:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;margin:0!important;padding:0!important;transform:none!important;object-fit:contain!important;background:#000!important;z-index:2147483647!important;opacity:1!important;pointer-events:none!important;filter:none!important;-webkit-filter:none!important;will-change:auto!important}'
+'html,body{overscroll-behavior:none!important;touch-action:none!important;scroll-behavior:auto!important}'
+'body *,body *::before,body *::after{transition:none!important;animation:none!important}'
+'video['+ATTR+']::-webkit-media-controls,video['+ATTR+']::-webkit-media-controls-panel,video['+ATTR+']::-webkit-media-controls-enclosure,video['+ATTR+']::-webkit-media-controls-overlay-play-button,video['+ATTR+']::-webkit-media-controls-start-playback-button,video['+ATTR+']::cue{display:none!important;opacity:0!important;-webkit-appearance:none!important}';
(document.head||document.documentElement).appendChild(st);
vid.setAttribute(ATTR,'1');
for(var el=vid.parentNode;el;el=el.parentNode||el.host){
if(el.nodeType===1){if(el===document.documentElement)break;el.setAttribute(ANC,'1');marked.push(el);}
}
applyLayout();
startWatchdog();
try{window.dispatchEvent(new Event('resize'));}catch(e){}
if(frameMode&&kidRoute){try{kidRoute.postMessage({lq:1,t:'enter',a:!!autoPlay},'*');if(fitMode!=='contain'||zoomV!==1)kidRoute.postMessage({lq:1,t:'cmd',f:'fit',a:[fitMode,zoomV]},'*');}catch(e){}}
if(hiccup||autoPlay){allowUntil=Date.now()+2500;if(!frameMode&&v.paused&&!v.ended)doPlay(v);setTimeout(function(){if(pipOn&&vid===v&&v.paused&&!v.ended&&!userPaused)doPlay(v);},280);setTimeout(function(){if(pipOn&&vid===v&&v.paused&&!v.ended&&!userPaused)doPlay(v);},750);}
if(!isTop)setTimeout(pushKidInfo,30);
return true;
}
function exit(){
if(frameMode&&kidRoute){try{kidRoute.postMessage({lq:1,t:'exit'},'*');}catch(e){}}
frameMode=false;kidRoute=null;
var now=Date.now();
var activeV=(vid&&vid.isConnected)?vid:cur();
var recentlyMoved=lastPlayAt>0&&(now-lastPlayAt)<2500;
retVid=activeV;
retPlay=!!(activeV&&activeV.isConnected&&!userPaused&&(!activeV.paused||recentlyMoved)&&!activeV.ended);
retStart=now;
retUntil=retPlay?now+4500:0;
if(retPlay){
window.__aurexBgWasPlaying=true;
window.__aurexExplicitUserPause=false;
window.__aurexBgTransitionStart=now;
window.__aurexBgTransitionUntil=Math.max(window.__aurexBgTransitionUntil||0,now+4200);
}
pipOn=false;window.__lqPipOn=false;try{if(window.__aurexDark&&window.__aurexDark.syncPip)window.__aurexDark.syncPip(false);}catch(ed){}offX=0;offY=0;
try{if(vid){vid.removeEventListener('pause',onNativePause);vid.removeEventListener('play',onNativePlay);}}catch(e){}
stopWatchdog();
try{
var n=document.querySelectorAll('['+ATTR+'],['+ANC+']');
for(var i=0;i<n.length;i++){n[i].removeAttribute(ATTR);n[i].removeAttribute(ANC);}
for(var j=0;j<marked.length;j++){try{marked[j].removeAttribute(ANC);marked[j].removeAttribute(ATTR);}catch(e){}}
marked=[];
try{if(vid){vid.removeAttribute(ATTR);if('__lqOldPoster' in vid){if(vid.__lqOldPoster!==null)vid.setAttribute('poster',vid.__lqOldPoster);else vid.removeAttribute('poster');delete vid.__lqOldPoster;}}}catch(e){}
restoreImp();
fitMode='contain';zoomV=1;
if(st&&st.parentNode)st.parentNode.removeChild(st);try{ensureCueHideStyle(false);}catch(e){}
delete document.hidden;delete document.visibilityState;
}catch(e){}
st=null;vid=null;
if(retPlay&&retVid&&retVid.isConnected&&retVid.paused&&!retVid.ended){
doPlay(retVid);
}
try{requestAnimationFrame(function(){requestAnimationFrame(function(){
try{window.dispatchEvent(new Event('resize'));}catch(e){}
if(retPlay&&retVid&&retVid.isConnected&&retVid.paused&&!retVid.ended&&!userPaused)doPlay(retVid);
});});}catch(e){try{window.dispatchEvent(new Event('resize'));}catch(e2){}}
ytTry=0;ytStop=now+4500;
if(ytTimer)clearTimeout(ytTimer);
try{ytResync(0);}catch(e){}
ytTimer=setTimeout(ytPoll,80);
}
var ytTry=0,ytStop=0,ytTimer=0;
function ytPoll(){
ytTimer=0;
try{
if(pipOn||Date.now()>ytStop)return;
var guarding=retPlay&&retUntil&&Date.now()<retUntil&&!userPaused;
if(guarding&&retVid&&retVid.isConnected&&retVid.paused&&!retVid.ended){
var mp0=ytp();
allow=true;try{if(mp0&&mp0.playVideo)mp0.playVideo();}catch(e){}allow=false;
doPlay(retVid);
}
var done=ytResync(ytTry++);
if(done&&ytTry>3&&!guarding)return;
}catch(e){}
ytTimer=setTimeout(ytPoll,180);
}
function ytResync(stage){
try{
if(pipOn)return true;
var mp=document.getElementById('movie_player');
var v=(mp&&mp.querySelector&&mp.querySelector('video'))||document.querySelector('video');
if(!mp||!mp.getPlayerState||!v)return true;
var s=mp.getPlayerState();
var guarding=retPlay&&retUntil&&Date.now()<retUntil&&!userPaused;
if(guarding&&v.paused&&!v.ended){
allow=true;try{if(mp.playVideo)mp.playVideo();}catch(e){}allow=false;
doPlay(v);
setTimeout(sync_,80);
return false;
}
var playing=!v.paused&&!v.ended&&v.readyState>=2;
if(playing&&s!==1){
try{v.dispatchEvent(new Event('playing'));v.dispatchEvent(new Event('timeupdate'));}catch(e){}
try{mp.classList.remove('buffering-mode','ytp-buffering','unstarted-mode');}catch(e){}
if(mp.playVideo){allow=true;try{mp.playVideo();}catch(e){}allow=false;}
setTimeout(sync_,100);
return false;
}else if(userPaused&&v.paused&&!v.ended&&s===1&&mp.pauseVideo){
mp.pauseVideo();setTimeout(sync_,100);return false;
}
setTimeout(sync_,100);
return true;
}catch(e){return true;}
}
function ytBtn(){return document.querySelector('.ytp-play-button,button.player-control-play-pause-icon,.ytmCustomControlsPlayPauseButton');}
function sync_(){report();try{window.__aurexReport&&window.__aurexReport();}catch(e){}}
function toggle(){
if(fwd('toggle'))return;
var v=cur();if(!v)return;
swEnd(false);
var was=!v.paused&&!v.ended;
pipTransUntil=0;skipLoadUntil=0;
userPaused=was;
if(was)doPause(v);else doPlay(v);
report();
setTimeout(sync_,80);
setTimeout(function(){
var v2=cur();if(!v2)return;
if((!v2.paused&&!v2.ended)===was){
if(was)doPause(v2);else doPlay(v2);
}
sync_();
},500);
setTimeout(sync_,1200);
}
function pause(){if(fwd('pause'))return;swEnd(false);pipTransUntil=0;skipLoadUntil=0;userPaused=true;var v=cur();if(v)doPause(v);setTimeout(report,120);}
function resume(){if(fwd('resume'))return;var v=cur();if(pipTransUntil&&Date.now()<pipTransUntil&&!window.__aurexExplicitUserPause)userPaused=false;if(v&&v.paused&&!v.ended&&!userPaused&&!window.__aurexExplicitUserPause){var mp=ytp();allow=true;try{if(mp&&mp.playVideo)mp.playVideo();}catch(e){}allow=false;doPlay(v);}setTimeout(report,120);}
function frames(v){try{var q=v.getVideoPlaybackQuality&&v.getVideoPlaybackQuality();return q?q.totalVideoFrames:-1;}catch(e){return -1;}}
var reviveBusy=0;
function revive(force){
if(!pipOn)return;
if(fwd('revive',[!!force]))return;
offX=0;offY=0;applyLayout();
var v=cur();if(!v||v.ended)return;
if(v.paused&&!userPaused&&!window.__aurexExplicitUserPause)doPlay(v);
try{
var baseT=zoomV===1?'translateZ(0.01px)':'scale('+zoomV+') translateZ(0.01px)';
imp(v,'transform',baseT);
void v.offsetHeight;
requestAnimationFrame(function(){if(pipOn&&vid===v){offX=0;offY=0;applyLayout();}});
}catch(e){}
if(v.paused||isAd(ytp()))return;
var now=Date.now();
if(now<reviveBusy)return;
reviveBusy=now+1100;
var f0=frames(v),t0=v.currentTime;
if(f0<0)return;
setTimeout(function(){
if(!pipOn)return;
var v2=cur();if(!v2||v2.paused||v2.ended)return;
if(frames(v2)>f0)return;
if(v2.readyState<3||v2.currentTime-t0<0.25)return;
var f1=frames(v2),t1=v2.currentTime;
try{
allow=true;
var ct=v2.currentTime;
if(isFinite(ct)&&ct>0.1)v2.currentTime=ct;
allow=false;
}catch(e){allow=false;}
setTimeout(function(){
if(!pipOn)return;
var v3=cur();if(!v3||v3.paused||v3.ended)return;
if(frames(v3)>f1)return;
if(v3.readyState<3||v3.currentTime-t1<0.25)return;
try{
allow=true;v3.pause();
setTimeout(function(){
if(!pipOn||vid!==v3||userPaused||window.__aurexExplicitUserPause){allow=false;return;}
doPlay(v3);
},40);
}catch(e2){allow=false;}
},600);
},450);
}
function seek(d){
if(fwd('seek',[d]))return;
var v=cur();if(!v)return;
var t=v.currentTime+d;
if(isFinite(v.duration))t=Math.min(t,Math.max(0,v.duration-0.25));
v.currentTime=Math.max(0,t);
}
['play','playing','pause','ended','emptied','loadedmetadata','resize','volumechange','waiting','stalled','canplay','loadstart'].forEach(function(ev){
document.addEventListener(ev,function(e){
var t=e.target;
if(!t||t.tagName!=='VIDEO')return;
if(ev==='pause'||ev==='ended'||ev==='emptied')setTimeout(report,160);else report();
},true);
});
setInterval(function(){if(!pipOn&&!document.hidden&&(last||document.getElementsByTagName('video').length>0))report();},4000);
function pushKidInfo(allowNonPip){if(!isTop&&!frameMode&&(pipOn||allowNonPip)){try{var iv=info();if(iv)window.parent.postMessage({lq:1,t:'info',v:iv},'*');}catch(e){}}}
var kidTick=0;
setInterval(function(){if(!isTop&&!frameMode){if(pipOn){pushKidInfo(false);if((++kidTick%3)===0){try{var qv=qualities();if(qv)window.parent.postMessage({lq:1,t:'quals',v:qv},'*');}catch(e){}try{var cv=captions();if(cv)window.parent.postMessage({lq:1,t:'caps',v:cv},'*');}catch(e){}}}else if((++kidTick%8)===0&&!document.hidden){var kv=cur();if(kv&&kv.videoWidth>0&&(!kv.paused||kv.currentTime>1.5))pushKidInfo(true);}}},220);
function ytp(){return document.getElementById('movie_player')||document.getElementById('shorts-player')||document.querySelector('.html5-video-player');}
function isAd(p){try{return !!(p&&p.classList&&(p.classList.contains('ad-showing')||p.classList.contains('ad-interrupting')));}catch(e){return false;}}
function pickSync(){
var v=(vid&&vid.isConnected)?vid:null;
if(!v)v=playingVideo();
if(!v&&last&&last.isConnected)v=last;
if(!v){
var vs=document.getElementsByTagName('video'),big=-1;
for(var i=0;i<vs.length;i++){var a=area(vs[i]);if(vs[i].videoWidth>0&&a>big){v=vs[i];big=a;}}
}
return v;
}
function grabFrame(v){
try{
var w=v.videoWidth,h=v.videoHeight;
if(!(w>0&&h>0)||v.readyState<2)return '';
var k=Math.min(1,960/Math.max(w,h)),c=document.createElement('canvas');
c.width=Math.max(1,Math.round(w*k));c.height=Math.max(1,Math.round(h*k));
c.getContext('2d').drawImage(v,0,0,c.width,c.height);
return c.toDataURL('image/jpeg',0.7)||'';
}catch(e){return '';}
}
function syncOut(keep,fr){
try{
if(frameMode&&pipOn)return JSON.stringify({ok:false});
var v=pickSync();
if(!v)return JSON.stringify({ok:false});
var shot=fr?grabFrame(v):'';
var p=ytp(),t=v.currentTime,ad=isAd(p);
if(p&&p.getCurrentTime&&!ad){var c=p.getCurrentTime();if(isFinite(c)&&c>=0)t=c;}
var live=!isFinite(v.duration)||v.duration<=0;
var playing=!v.paused&&!v.ended;
if(syncIv){clearInterval(syncIv);syncIv=0;}
syncVid=v;
if(!keep){
holdVid=v;hold=true;
allow=true;
try{if(p&&p.pauseVideo)p.pauseVideo();}catch(e){}
try{v.pause();}catch(e){}
allow=false;
retUntil=0;
setTimeout(report,160);
}
return JSON.stringify({ok:true,t:(ad||live)?-1:t,playing:playing,live:live,ad:ad,f:shot,d:(ad||live)?-1:v.duration});
}catch(e){return JSON.stringify({ok:false});}
}
function syncIn(t,play){
try{
if(frameMode&&pipOn)return false;
hold=false;
var v=(syncVid&&syncVid.isConnected)?syncVid:pickSync();
syncVid=null;holdVid=null;
if(!v)return false;
if(syncIv){clearInterval(syncIv);syncIv=0;}
var p=ytp(),ad=isAd(p),ytOk=!!(p&&p.seekTo&&p.getCurrentTime&&!ad);
allow=true;
if(isFinite(t)&&t>=0&&!ad){
try{if(ytOk)p.seekTo(t,true);else v.currentTime=t;}catch(e){try{v.currentTime=t;}catch(e2){}}
}
allow=false;
if(play){
var nowS=Date.now();
userPaused=false;
retVid=v;retPlay=true;retStart=nowS;retUntil=nowS+4500;
window.__aurexBgWasPlaying=true;
window.__aurexExplicitUserPause=false;
window.__aurexBgTransitionStart=nowS;
window.__aurexBgTransitionUntil=Math.max(window.__aurexBgTransitionUntil||0,nowS+4500);
allow=true;try{if(ytOk&&p.playVideo)p.playVideo();}catch(e){}allow=false;
doPlay(v);
var n=0,iv=setInterval(function(){
n++;
try{
if(!v.isConnected||n>14||hold||userPaused){clearInterval(iv);if(syncIv===iv)syncIv=0;return;}
if(isFinite(t)&&t>=0&&!isAd(p)&&v.currentTime<t-1.5&&!v.seeking){allow=true;try{if(ytOk)p.seekTo(t,true);else v.currentTime=t;}catch(e){}allow=false;}
if(v.paused&&!v.ended){allow=true;try{if(ytOk&&p.playVideo)p.playVideo();}catch(e){}allow=false;doPlay(v);}
}catch(e){clearInterval(iv);}
},220);
syncIv=iv;
}
setTimeout(sync_,150);setTimeout(sync_,900);
return true;
}catch(e){return false;}
}
function stampTopUrl(raw){
if(!raw||!isTop)return raw;
try{var o=JSON.parse(raw);o.u=location.href||'';return JSON.stringify(o);}catch(e){return raw;}
}
function info(){
try{
if(frameMode&&pipOn)return (Date.now()-kidInfoAt<6000)?stampTopUrl(kidInfo):'';
var v=cur();
if(!v)return (isTop&&kidInfo&&(Date.now()-kidInfoAt<8000))?stampTopUrl(kidInfo):'';
var d=v.duration;if(!isFinite(d)||d<=0)d=0;
var swing=(swHold||window.__lqSrc==='pending')?1:0;
var pl=swHold?(swHold.was?1:0):(window.__lqSrc==='pending'?(userPaused?0:1):((v.paused&&!v.ended)?0:1));
var bf=swHold?(swHold.was?1:0):(window.__lqSrc==='pending'?1:((!v.paused&&v.readyState<3)?1:0));
var ccL=readLiveCaptions(v);
return JSON.stringify({t:v.currentTime,d:d,p:pl,e:v.ended?1:0,r:v.playbackRate||1,
b:bf,s:swing,ad:isAd(ytp())?1:0,dec:isDecorativeVid(v)?1:0,aud:isAudibleVid(v)?1:0,
rs:v.readyState|0,vf:frames(v),
w:v.videoWidth|0,h:v.videoHeight|0,u:isTop?(location.href||''):'',cc:ccL});
}catch(e){return '';}
}
function seekAbs(t){
if(fwd('seekAbs',[t]))return;
var v=cur();if(!v)return;var p=ytp();
try{if(v.preload==='none')v.preload='auto';}catch(e){}
try{if(p&&p.seekTo&&!isAd(p))p.seekTo(t,true);else v.currentTime=t;}catch(e){try{v.currentTime=t;}catch(e2){}}
if(!userPaused&&v.paused&&!v.ended)doPlay(v);
pushKidInfo();setTimeout(function(){report();pushKidInfo();},60);
}
function rate(r){
if(fwd('rate',[r]))return;
var v=cur();if(!v)return;var p=ytp();
try{if(r<=2&&p&&p.setPlaybackRate&&!isAd(p))p.setPlaybackRate(r);}catch(e){}
try{v.playbackRate=Math.min(Math.max(r,0.25),16);}catch(e){}
}
function setPlay(b){if(fwd('setPlay',[b]))return;var v=cur();if(!v)return;swEnd(false);var p=ytp();var jw=null;try{if(typeof window.jwplayer==='function'){var j0=window.jwplayer();if(j0&&j0.play&&j0.pause)jw=j0;}}catch(ej){}if(!b){pipTransUntil=0;skipLoadUntil=0;retUntil=0;retPlay=false;window.__aurexBgTransitionUntil=0;window.__aurexExplicitUserPause=true;if(syncIv){clearInterval(syncIv);syncIv=0;}userPaused=true;allow=true;try{if(p&&p.pauseVideo&&!isAd(p))p.pauseVideo();}catch(e1){}try{if(jw)jw.pause(true);}catch(e2){}allow=false;doPause(v);}else{window.__aurexExplicitUserPause=false;userPaused=false;try{if(v.muted&&v.volume>0)v.muted=false;}catch(e0){}allow=true;try{if(p&&p.playVideo&&!isAd(p))p.playVideo();}catch(e3){}try{if(jw)jw.play(true);}catch(e4){}allow=false;doPlay(v);}pushKidInfo();setTimeout(function(){report();pushKidInfo();},100);}
function mute(m){if(fwd('mute',[m]))return;try{window.__axYtUserMutedKey=m?((location.pathname||'')+(location.search||'')):'';}catch(em){}var v=cur();if(v)try{v.muted=!!m;}catch(e){}}
var fitMode='contain',zoomV=1;
function fit(m,z){
fitMode=m||'contain';zoomV=z||1;
if(fwd('fit',[fitMode,zoomV]))return;
var v=cur();if(!v)return;
try{imp(v,'object-fit',fitMode);imp(v,'transform',zoomV===1?'none':'scale('+zoomV+')');}catch(e){}
}
var YQH={hd2160:2160,hd1440:1440,hd1080:1080,hd720:720,large:480,medium:360,small:240,tiny:144};
var qForced='',domSources=[];
function ytQ(){var p=ytp();return(p&&p.getAvailableQualityLevels&&p.setPlaybackQuality)?p:null;}
function jwQ(){
try{
if(!window.jwplayer)return null;
var j=window.jwplayer();
if(!(j&&j.getQualityLevels&&j.setCurrentQuality&&j.getQualityLevels().length>1))j=window.jwplayer(0);
return(j&&j.getQualityLevels&&j.setCurrentQuality&&j.getQualityLevels().length>1)?j:null;
}catch(e){return null;}
}
function isHlsObj(h){
return !!(h&&typeof h==='object'&&Array.isArray(h.levels)&&h.levels.length>1&&('currentLevel' in h));
}
function hlsQ(){
try{
var v=cur();
var cands=[window.__axHlsInst,window.hls,window.hlsPlayer,window.HlsPlayer,window.art&&window.art.hls,window.dp&&window.dp.hls,window.plyr&&window.plyr.hls,window.xplayer&&window.xplayer.hls,window.xplayer&&window.xplayer._hls,window.player&&window.player.hls,window.player&&window.player._hls,v&&v.hls,v&&v._hls];
for(var i=0;i<cands.length;i++){
if(isHlsObj(cands[i]))return cands[i];
}
try{
var keys=Object.keys(window);
for(var ki=0;ki<keys.length&&ki<120;ki++){
var kv=window[keys[ki]];
if(!kv||typeof kv!=='object')continue;
if(isHlsObj(kv))return kv;
if(kv.hls&&isHlsObj(kv.hls))return kv.hls;
}
}catch(e1){}
try{
if(window.videojs&&window.videojs.getAllPlayers){
var ps=window.videojs.getAllPlayers()||[];
for(var p=0;p<ps.length;p++){
var t=ps[p]&&ps[p].tech_&&ps[p].tech_.vhs;
if(t&&t.representations&&t.representations().length>1)return {__vhs:t};
}
}
}catch(e2){}
}catch(e){}
return null;
}
function vjsQ(){
try{
if(!window.videojs||!window.videojs.getAllPlayers)return null;
var ps=window.videojs.getAllPlayers()||[];
for(var i=0;i<ps.length;i++){
var p=ps[i];if(!p)continue;
if(p.qualityLevels){
var ql=p.qualityLevels();
if(ql&&ql.length>1)return {p:p,ql:ql};
}
}
}catch(e){}
return null;
}
function parseH(label,url){
var s=String(label||'');
if(/4k|uhd/i.test(s))return 2160;
if(/2k|qhd/i.test(s))return 1440;
var m=s.match(/(\d{3,4})\s*p?/i);
if(m){var v=parseInt(m[1],10);if(v>=144&&v<=4320)return v;}
var u=String(url||'');
var um=u.match(/(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240)p?(?:[^0-9]|$)/i);
if(um)return parseInt(um[1],10);
return 0;
}
function collectDomSources(v){
var out=[],seen={};
function push(h,u){
if(!u||typeof u!=='string')return;
u=u.trim();
if(!u||u.indexOf('blob:')===0||u.indexOf('data:')===0)return;
try{u=new URL(u,document.baseURI).href;}catch(e){}
if(u.indexOf('http')!==0)return;
if(!(h>0))h=parseH('',u);
if(!(h>=144&&h<=2160))return;
if(seen[h])return;
seen[h]=1;
out.push({h:h,u:u});
}
try{
if(v&&v.getElementsByTagName){
var ss=v.getElementsByTagName('source');
for(var i=0;i<ss.length;i++){
var el=ss[i],u=el.getAttribute('src')||el.src||'';
var h=parseH(el.getAttribute('label')||el.getAttribute('title')||el.getAttribute('data-res')||el.getAttribute('res')||el.getAttribute('size')||'',u);
push(h,u);
}
}
var ks=Object.keys(window);
for(var k=0;k<ks.length;k++){
if(ks[k].indexOf('flashvars_')===0){
var fv=window[ks[k]],md=fv&&fv.mediaDefinitions;
if(Array.isArray(md)){
for(var j=0;j<md.length;j++){
var d=md[j];if(!d||!d.videoUrl)continue;
if(d.format==='mp4'){
var qh=Array.isArray(d.quality)?parseH(d.quality[0],d.videoUrl):parseH(d.quality,d.videoUrl);
push(qh,d.videoUrl);
}
}
}
break;
}
}
var xs=window.initials&&window.initials.xplayerSettings&&window.initials.xplayerSettings.sources;
if(xs){
var std=xs.standard&&xs.standard.h264;
if(Array.isArray(std))for(var a=0;a<std.length;a++){push(parseH(std[a].label||std[a].quality,std[a].url),std[a].url);}
var mp4=xs.mp4;
if(mp4&&typeof mp4==='object'){Object.keys(mp4).forEach(function(qk){push(parseH(qk,mp4[qk]),mp4[qk]);});}
}
var hp=window.html5player;
if(hp){
if(hp.url_high)push(720,hp.url_high);
if(hp.url_low)push(360,hp.url_low);
}
var sd=window.stream_data;
if(sd&&typeof sd==='object'){
['4k','2160p','1440p','1080p','720p','480p','320p','240p'].forEach(function(qk){
var val=sd[qk];
var u=Array.isArray(val)?val[0]:val;
if(u)push(parseH(qk,u),u);
});
}
}catch(e){}
out.sort(function(a,b){return b.h-a.h;});
return out;
}
function qualities(){
try{
if(frameMode&&pipOn)return (Date.now()-kidQAt<5000)?kidQ:'';
var v=cur(),out={k:'',l:[],c:'',a:1,w:v?v.videoWidth:0,h:v?v.videoHeight:0};
var y=ytQ();
if(y){
var lv=y.getAvailableQualityLevels()||[],seen={},i;
for(i=0;i<lv.length;i++){var id=lv[i],hh=YQH[id];if(!hh||seen[id])continue;seen[id]=1;out.l.push({i:id,h:hh});}
out.l.sort(function(a,b){return b.h-a.h;});
if(out.l.length>0){
out.k='yt';
try{
var pr=(y.getPlayerResponse&&y.getPlayerResponse())||window.ytInitialPlayerResponse,af=pr&&pr.streamingData&&pr.streamingData.adaptiveFormats,sx={},xs=[];
if(af)for(var q=0;q<af.length;q++){var fh=af[q]&&af[q].height|0,fw=af[q]&&af[q].width|0,sh=(fw>0&&fh>0)?Math.min(fw,fh):fh,lg=(fw>0&&fh>0)?Math.max(fw,fh):fh*16/9,t=(lg>=3800||sh>=2100)?2160:(lg>=2500||sh>=1400)?1440:0;if(t>=1440&&sh<=2160&&!sx[t]){sx[t]=1;xs.push(t);}}
xs.sort(function(a,b){return b-a;});out.x=xs;
}catch(e){}
var ok=false;for(i=0;i<out.l.length;i++)if(out.l[i].i===qForced)ok=true;
if(ok){out.a=0;out.c=qForced;}else qForced='';
return JSON.stringify(out);
}
}
var jw=jwQ();
if(jw){
var jl=jw.getQualityLevels(),jc=jw.getCurrentQuality();
out.k='jw';
for(var n=0;n<jl.length;n++){
var lb=String(jl[n]&&jl[n].label||'');
if(/auto/i.test(lb)){if(n===jc)out.a=1;continue;}
var jh=parseH(lb,jl[n]&&jl[n].file);if(!(jh>0))continue;
out.l.push({i:String(n),h:jh});
if(n===jc){out.a=0;out.c=String(n);}
}
out.l.sort(function(a,b){return b.h-a.h;});
if(out.l.length>1)return JSON.stringify(out);
out.l=[];
}
var vj=vjsQ();
if(vj){
var ql=vj.ql,seenV={},enCnt=0,selV='';
out.k='vjs';
for(var vi=0;vi<ql.length;vi++){
var vh=ql[vi]&&ql[vi].height|0;
if(!(vh>0)||seenV[vh])continue;seenV[vh]=1;
out.l.push({i:'v'+vh,h:vh});
if(ql[vi].enabled){enCnt++;selV='v'+vh;}
}
out.l.sort(function(a,b){return b.h-a.h;});
if(enCnt===1&&selV){out.a=0;out.c=selV;}
if(out.l.length>1)return JSON.stringify(out);
out.l=[];
}
var hl=hlsQ();
if(hl){
out.k='hls';
var seenH={};
if(hl.__vhs){
var reps=hl.__vhs.representations()||[];
for(var r=0;r<reps.length;r++){
var rh=reps[r]&&reps[r].height|0;
if(!(rh>0)||seenH[rh])continue;seenH[rh]=1;
out.l.push({i:'v'+rh,h:rh});
}
}else{
for(var m=0;m<hl.levels.length;m++){
var lh=hl.levels[m]&&hl.levels[m].height;
if(!(lh>0)||seenH[lh])continue;seenH[lh]=1;
out.l.push({i:String(m),h:lh});
}
var man=(typeof hl.manualLevel==='number')?hl.manualLevel:-1;
if(man>=0){out.a=0;out.c=String(man);}
}
out.l.sort(function(a,b){return b.h-a.h;});
"""
private val PIP_JS_P3 = """if(out.l.length>1)return JSON.stringify(out);
out.l=[];
}
domSources=collectDomSources(v);
if(domSources.length>1){
out.k='dom';
var curSrc=(v&&(v.currentSrc||v.src))||'';
var curH=(v&&v.videoWidth>0&&v.videoHeight>0)?Math.min(v.videoWidth,v.videoHeight):(v?v.videoHeight:0);
for(var di=0;di<domSources.length;di++){
out.l.push({i:'d'+di,h:domSources[di].h});
if(curSrc&&curSrc===domSources[di].u){out.a=0;out.c='d'+di;}
}
if(out.a===1&&qForced&&qForced.indexOf('d')===0){out.a=0;out.c=qForced;}
if(out.a===1&&curH>0){
for(var dj=0;dj<domSources.length;dj++){
if(Math.abs(domSources[dj].h-curH)<=24){out.a=0;out.c='d'+dj;break;}
}
}
return JSON.stringify(out);
}
return JSON.stringify({k:'',l:[],c:'',a:1,w:out.w,h:out.h});
}catch(e){return '';}
}
var swHold=null,swTok=0;
function swEnd(resume){
var h=swHold;if(!h)return;
swHold=null;swTok++;
if(!resume)return;
var v=h.v;if(!v||!v.isConnected)return;
userPaused=false;
var p=ytp();
allow=true;try{if(p&&p.playVideo&&!isAd(p))p.playVideo();}catch(e){}allow=false;
doPlay(v);
var again=function(){try{if(!swHold&&v.isConnected&&v.paused&&!v.ended&&!userPaused){allow=true;try{if(p&&p.playVideo&&!isAd(p))p.playVideo();}catch(e){}allow=false;doPlay(v);}}catch(e){}};
setTimeout(again,350);setTimeout(again,1100);setTimeout(again,2200);
setTimeout(sync_,250);setTimeout(sync_,1200);
}
function swBegin(v){
var was=swHold?swHold.was:(!v.paused&&!v.ended);
var tok=++swTok;
swHold={v:v,was:was,t0:Date.now(),h0:v.videoHeight|0,saw:false};
if(was){userPaused=true;doPause(v);}
var iv=setInterval(function(){
var want=false;
try{
if(!swHold||swTok!==tok){clearInterval(iv);return;}
want=swHold.was;
var el=Date.now()-swHold.t0;
if(!v.isConnected){clearInterval(iv);swEnd(false);return;}
if(v.seeking||v.readyState<3)swHold.saw=true;
if((v.videoHeight|0)>0&&(v.videoHeight|0)!==swHold.h0)swHold.saw=true;
var ready=!v.seeking&&v.readyState>=3;
if(el>=12000||(ready&&el>=350&&(swHold.saw||el>=1500))){clearInterval(iv);swEnd(want);}
}catch(e){clearInterval(iv);swEnd(want);}
},80);
}
function setQuality(id){
try{
id=String(id);
if(fwd('setQuality',[id]))return;
try{var m=location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/)([A-Za-z0-9_-]{11})/);window.__axAutoQManualKey=m?('yt:'+m[1]):(location.href||'').split('#')[0];}catch(e){}
if(id.indexOf('d')===0){
var di=parseInt(id.slice(1),10);
var ds=domSources[di];
if(ds&&ds.u){qForced=id;setSource(ds.u);}
return;
}
var hv=(id!=='auto')?cur():null;
if(hv)swBegin(hv);else allowUntil=Date.now()+3000;
var y=ytQ();
if(y&&(id==='auto'||YQH[id])){
if(id==='auto'){
qForced='';
try{y.setPlaybackQualityRange('tiny','hd2160');}catch(e){}
try{y.setPlaybackQuality('auto');}catch(e){}
}else{
qForced=id;
try{y.setPlaybackQualityRange(id,id);}catch(e){}
try{y.setPlaybackQuality(id);}catch(e){}
}
if(id!=='auto'){try{var ct=y.getCurrentTime();if(isFinite(ct)&&ct>=0&&!isAd(y))y.seekTo(ct,true);}catch(e){}}
setTimeout(sync_,400);setTimeout(sync_,1500);
return;
}
var vj=vjsQ();
if(vj&&(id==='auto'||id.indexOf('v')===0)){
var wantH=(id==='auto')?0:parseInt(id.slice(1),10);
var ql=vj.ql;
for(var vi=0;vi<ql.length;vi++){
ql[vi].enabled=(wantH<=0)||((ql[vi].height|0)===wantH);
}
return;
}
var n=parseInt(id,10);
var jw=jwQ();
if(jw){
if(id==='auto'){var jl=jw.getQualityLevels();for(var i=0;i<jl.length;i++)if(/auto/i.test(String(jl[i]&&jl[i].label||''))){jw.setCurrentQuality(i);break;}}
else if(isFinite(n))jw.setCurrentQuality(n);
return;
}
var hl=hlsQ();
if(hl){
if(hl.__vhs){
var wantVh=(id==='auto')?0:parseInt(id.slice(1),10);
var reps=hl.__vhs.representations()||[];
for(var r=0;r<reps.length;r++)reps[r].enabled((wantVh<=0)||((reps[r].height|0)===wantVh));
}else{
hl.currentLevel=(id==='auto')?-1:(isFinite(n)?n:-1);
}
}
}catch(e){}
}
var srcTok=0;
function setSource(url,targetH){
try{
var th=parseInt(targetH,10)||0;
if(fwd('setSource',[url,th])){window.__lqSrc='ok';return 'start';}
var v=cur();if(!v||!url)return 'nov';
url=String(url);
var hl=hlsQ();
if(hl&&!hl.__vhs){
 var lvs=hl.levels||[];
 for(var li=0;li<lvs.length;li++){
  var lv=lvs[li],lu=(lv&&(lv.url&&(Array.isArray(lv.url)?lv.url[0]:lv.url)))||'';
  if(lu&&lu===url){hl.currentLevel=li;window.__lqSrc='ok';return 'start';}
 }
 var wh=th;
 if(!(wh>0)){
  var hm=url.match(/(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240)p?(?:[^0-9]|$)/i);
  if(hm)wh=parseInt(hm[1],10);
 }
 if(wh>0){
  for(var lj=0;lj<lvs.length;lj++){
   var lh=lvs[lj]&&lvs[lj].height|0;
   if(lh>0&&Math.abs(lh-wh)<=24){hl.currentLevel=lj;window.__lqSrc='ok';return 'start';}
  }
 }
 if(typeof hl.loadSource==='function'){
  var curT=v.currentTime||0,wasP=(!v.paused&&!v.ended)||!userPaused;
  try{
   hl.loadSource(url);
   if(curT>0.5)setTimeout(function(){try{v.currentTime=curT;}catch(e){}},350);
   if(wasP)setTimeout(function(){if(v.paused&&!v.ended&&!userPaused)doPlay(v);},450);
   window.__lqSrc='ok';
   return 'start';
  }catch(e){}
 }
}
if(url.indexOf('.m3u8')>=0){
var ct='';
try{ct=v.canPlayType('application/vnd.apple.mpegurl')||v.canPlayType('application/x-mpegURL')||'';}catch(e){}
if(!ct)return 'unsupported';
}
var tok=++srcTok;window.__lqSrc='pending';
var oldAttr=v.getAttribute('src'),t=v.currentTime||0,was=(!v.paused&&!v.ended)||!userPaused,rate=v.playbackRate||1,muted=v.muted;
var finished=false,timer=0;
userPaused=!was;
allowUntil=Date.now()+14000;
function off(){
try{v.removeEventListener('loadedmetadata',ok);v.removeEventListener('canplay',ok);v.removeEventListener('error',bad);}catch(e){}
if(timer){clearTimeout(timer);timer=0;}
}
function restore(){
try{v.playbackRate=rate;}catch(e){}
try{v.muted=muted;}catch(e){}
if(t>0.5){try{v.currentTime=t;}catch(e){}}
if(was){
userPaused=false;
try{doPlay(v);}catch(e){}
setTimeout(function(){if(tok===srcTok&&v.isConnected&&v.paused&&!v.ended&&!userPaused)doPlay(v);},320);
}
}
function ok(){
if(finished||tok!==srcTok)return;
finished=true;off();restore();window.__lqSrc='ok';
setTimeout(sync_,300);setTimeout(sync_,1200);
}
function bad(){
if(finished||tok!==srcTok)return;
finished=true;off();
try{if(oldAttr!==null)v.setAttribute('src',oldAttr);else v.removeAttribute('src');}catch(e){}
try{
var back=function(){try{v.removeEventListener('loadedmetadata',back);}catch(e){}restore();};
v.addEventListener('loadedmetadata',back);
v.load();
}catch(e){}
window.__lqSrc='fail';
}
v.addEventListener('loadedmetadata',ok);
v.addEventListener('canplay',ok);
v.addEventListener('error',bad);
timer=setTimeout(bad,12000);
v.src=url;
try{v.load();}catch(e){}
return 'start';
}catch(e){return 'err';}
}
function allAudioCands(){
var out=[],i;
for(i=0;i<mediaEls.length;i++){if(mediaEls[i])out.push(mediaEls[i]);}
try{
var as=document.getElementsByTagName('audio');
for(i=0;i<as.length;i++){if(out.indexOf(as[i])<0)out.push(as[i]);}
var vs=document.getElementsByTagName('video');
for(i=0;i<vs.length;i++){
var vv=vs[i];
if((!vv.videoWidth||!vv.videoHeight||area(vv)<9600)&&out.indexOf(vv)<0)out.push(vv);
}
}catch(e){}
return out;
}
function playingAudioEl(){
var list=allAudioCands();
for(var i=list.length-1;i>=0;i--){
var el=list[i];
try{
if(!el||el.paused||el.ended||el.muted||el.volume===0)continue;
if(isRealVideoEl(el))continue;
if(el.readyState<2&&el.currentTime<=0)continue;
var dur=el.duration;
if(isFinite(dur)&&dur>0&&dur<3.5)continue;
return el;
}catch(e){}
}
return null;
}
function domAudioState(){
try{
var sp=document.querySelector('button[data-testid="control-button-playpause"],button[data-testid="play-button"]');
if(sp){
var lbl=(sp.getAttribute('aria-label')||'').toLowerCase();
if(lbl.indexOf('pause')>=0)return 1;
if(lbl.indexOf('play')>=0)return 2;
}
var sc=document.querySelector('.playControl');
if(sc&&sc.classList){
if(sc.classList.contains('playing'))return 1;
return 2;
}
}catch(e){}
return 0;
}
var BAD_NEXT_RE=/(next\s*(page|slide|photo|image|img|step|month|year|day|result|comment|card|section|tab|article|post|item\s*in\s*carousel)|carousel)/i;
var BAD_PREV_RE=/(prev(ious)?\s*(page|slide|photo|image|img|step|month|year|day|result|comment|card|section|tab|article|post)|carousel)/i;
var KNOWN_CTRL_RE=/(ytp-next|ytp-prev|control-button-skip|skipcontrol|next-button|previous-button|navigation-button-down|navigation-button-up|player_next|player_prev|vjs-next|jw-icon-next)/i;
function isBtnEnabled(el,badRe){
try{
if(!el||el.disabled||el.getAttribute('aria-disabled')==='true'||el.hasAttribute('disabled'))return false;
var lbl=(el.getAttribute('aria-label')||'')+' '+(el.getAttribute('title')||'')+' '+(el.textContent||'').slice(0,32);
if(badRe&&badRe.test(lbl))return false;
var tag=(el.className&&typeof el.className==='string'?el.className:'')+' '+(el.getAttribute('data-testid')||'')+' '+(el.id||'');
if(KNOWN_CTRL_RE.test(tag))return true;
if(el.closest&&el.closest('[hidden]'))return false;
var cs=getComputedStyle(el);
if(cs&&cs.display==='none')return false;
return true;
}catch(e){return false;}
}
function qDeepCtrl(sels,badRe,root,depth){
if(!root||depth>4)return null;
for(var i=0;i<sels.length;i++){
try{
var list=root.querySelectorAll?root.querySelectorAll(sels[i]):[];
for(var j=0;j<list.length;j++){if(isBtnEnabled(list[j],badRe))return list[j];}
}catch(e){}
}
try{
var all=root.querySelectorAll?root.querySelectorAll('*'):[];
var lim=Math.min(all.length,260);
for(var k=0;k<lim;k++){
if(all[k].shadowRoot){
var hit=qDeepCtrl(sels,badRe,all[k].shadowRoot,depth+1);
if(hit)return hit;
}
}
}catch(e){}
return null;
}
var NEXT_SELS=[
'button[data-testid="control-button-skip-forward"]',
'ytmusic-player-bar .next-button',
'tp-yt-paper-icon-button.next-button',
'.skipControl__next',
'.ytp-next-button',
'a.ytp-next-button',
'button.player-control-next-icon',
'#navigation-button-down button',
'#player_next',
'.c-player__next',
'[data-testid="next_track_button"]',
'[data-test="next"]',
'[data-uia="control-next"]',
'.nextbutton',
'.vjs-next-button',
'.jw-icon-next',
'.next-episode',
'.ep-next',
'button[aria-label*="Next video" i]',
'button[aria-label*="Next track" i]',
'button[aria-label*="Next episode" i]',
'button[aria-label*="Next song" i]',
'button[aria-label*="Skip forward" i]',
'button[aria-label*="Skip to next" i]',
'button[aria-label*="Next" i]',
'button[title*="Next" i]',
'a[aria-label*="Next" i]',
'[role="button"][aria-label*="Next" i]'
];
var PREV_SELS=[
'button[data-testid="control-button-skip-back"]',
'ytmusic-player-bar .previous-button',
'tp-yt-paper-icon-button.previous-button',
'.skipControl__previous',
'.ytp-prev-button',
'a.ytp-prev-button',
'button.player-control-previous-icon',
'#navigation-button-up button',
'#player_prev',
'.c-player__prev',
'[data-testid="previous_track_button"]',
'[data-test="previous"]',
'.prevbutton',
'button[aria-label*="Previous video" i]',
'button[aria-label*="Previous track" i]',
'button[aria-label*="Previous" i]',
'button[aria-label*="Skip back" i]',
'button[title*="Previous" i]'
];
function isSpotifyHost(){
try{return (location.hostname||'').toLowerCase().indexOf('spotify.com')>=0;}catch(e){return false;}
}
function spotifyPlayerBar(){
try{
var b=document.querySelector('[data-testid="now-playing-bar"],[data-testid="now-playing-widget"],footer[data-testid="now-playing-bar"],footer');
if(b)return b;
var pp=document.querySelector('button[data-testid="control-button-playpause"],button[data-testid="play-button"]');
var p=pp;
for(var i=0;i<5&&p&&p.parentElement;i++){
p=p.parentElement;
if(p.querySelectorAll&&p.querySelectorAll('button').length>=3)return p;
}
return pp?pp.parentElement:null;
}catch(e){return null;}
}
function spotifySkipBtn(forward){
try{
var sels=forward?[
'button[data-testid="control-button-skip-forward"]',
'button[data-testid="skip-forward-button"]',
'[data-testid="player-controls"] button[aria-label*="Next" i]',
'[data-testid="player-controls"] button[aria-label*="Forward" i]',
'[data-testid="player-controls"] button[aria-label*="Skip" i]',
'footer button[aria-label*="Next" i]',
'footer button[aria-label*="Forward" i]'
]:[
'button[data-testid="control-button-skip-back"]',
'button[data-testid="skip-back-button"]',
'[data-testid="player-controls"] button[aria-label*="Previous" i]',
'[data-testid="player-controls"] button[aria-label*="Back" i]',
'footer button[aria-label*="Previous" i]'
];
for(var i=0;i<sels.length;i++){
var el=document.querySelector(sels[i]);
if(el&&!el.disabled&&el.getAttribute('aria-disabled')!=='true')return el;
}
var pp=document.querySelector('button[data-testid="control-button-playpause"],[data-testid="player-controls"] button[aria-label*="Pause" i],[data-testid="player-controls"] button[aria-label*="Play" i]');
if(pp){
var ctrls=pp.closest?pp.closest('[data-testid="player-controls"],.player-controls__buttons,[data-testid="now-playing-bar"],footer'):pp.parentElement;
if(ctrls){
var btns=Array.prototype.slice.call(ctrls.querySelectorAll('button'));
var idx=btns.indexOf(pp);
if(idx>=0){
var cand=forward?btns[idx+1]:btns[idx-1];
if(cand&&!cand.disabled&&cand.getAttribute('aria-disabled')!=='true')return cand;
}
}
}
}catch(e){}
return null;
}
function spotifyPlayNextRow(){
try{
var rows=Array.prototype.slice.call(document.querySelectorAll('[data-testid="tracklist-row"]'));
if(rows.length<2)return false;
var curIdx=-1;
var curTitle=(readMediaMeta().t||'').toLowerCase();
for(var i=0;i<rows.length;i++){
var r=rows[i];
var btn=r.querySelector('button[aria-label*="Pause" i],img[src*="equaliser"]');
if(btn){curIdx=i;break;}
}
if(curIdx<0&&curTitle){
for(var j=0;j<rows.length;j++){
var tEl=rows[j].querySelector('a[href*="/track/"],[dir="auto"]');
var tx=tEl?(tEl.textContent||'').trim().toLowerCase():'';
if(tx&&tx===curTitle){curIdx=j;break;}
}
}
if(curIdx>=0&&curIdx+1<rows.length){
var nextRow=rows[curIdx+1];
var playBtn=nextRow.querySelector('button[data-testid="play-button"],button[aria-label*="Play" i],button');
if(playBtn){playBtn.click();return true;}
nextRow.dispatchEvent(new MouseEvent('dblclick',{bubbles:true,cancelable:true,view:window}));
return true;
}
}catch(e){}
return false;
}
function nextTrackBtn(){
if(isSpotifyHost()){var sb=spotifySkipBtn(true);if(sb)return sb;}
return qDeepCtrl(NEXT_SELS,BAD_NEXT_RE,document,0);
}
function prevTrackBtn(){
if(isSpotifyHost()){var sb=spotifySkipBtn(false);if(sb)return sb;}
return qDeepCtrl(PREV_SELS,BAD_PREV_RE,document,0);
}
function isShortsLike(){
var h=location.hostname.toLowerCase(),p=location.pathname.toLowerCase();
return (h.indexOf('youtube.com')>=0&&p.indexOf('/shorts')===0)||(h.indexOf('tiktok.com')>=0&&p.indexOf('/video/')>=0);
}
function findNextLink(){
try{
var curHref=location.href,curVid='';
try{curVid=new URL(curHref).searchParams.get('v')||'';}catch(e){}
if(location.hostname.indexOf('youtube.com')>=0){
var plCur=document.querySelector('ytd-playlist-panel-video-renderer[selected]');
if(plCur&&plCur.nextElementSibling){
var plA=plCur.nextElementSibling.querySelector('a[href*="/watch?v="]');
if(plA)return plA;
}
var ytSels=[
'ytm-autoplay-bar a[href*="/watch?v="]',
'ytm-video-with-context-renderer a[href*="/watch?v="]',
'ytm-compact-video-renderer a[href*="/watch?v="]',
'a.compact-media-item-image[href*="/watch?v="]',
'ytd-compact-video-renderer a#thumbnail[href*="/watch?v="]',
'yt-lockup-view-model a[href*="/watch?v="]',
'a[href*="/watch?v="]'
];
for(var i=0;i<ytSels.length;i++){
var list=document.querySelectorAll(ytSels[i]);
for(var j=0;j<list.length;j++){
var a=list[j],hr=a.getAttribute('href')||'';
if(hr&&hr.indexOf('/watch?v=')>=0&&(!curVid||hr.indexOf('v='+curVid)<0))return a;
}
}
}
var relN=document.querySelector('a[rel="next"][href]');
if(relN&&isBtnEnabled(relN,BAD_NEXT_RE))return relN;
var act=document.querySelector('li.active,li.playing,.ep-item.active,.episode.active,[aria-current="true"],[aria-current="page"]');
if(act&&act.nextElementSibling){
var sibA=act.nextElementSibling.tagName==='A'?act.nextElementSibling:act.nextElementSibling.querySelector('a[href],button');
if(sibA&&isBtnEnabled(sibA,BAD_NEXT_RE))return sibA;
}
var txtNodes=document.querySelectorAll('a[href],button');
var lim=Math.min(txtNodes.length,180);
for(var k=0;k<lim;k++){
var n=txtNodes[k],tx=(n.textContent||'').trim();
if(tx.length>=4&&tx.length<=24&&/^(next\s*(episode|ep\.?|video|track|song)|up\s*next)$/i.test(tx)&&isBtnEnabled(n,BAD_NEXT_RE))return n;
}
}catch(e){}
return null;
}
function hasNextTrack(){
try{
if(typeof msHandlers.nexttrack==='function')return true;
if(window.MusicKit&&MusicKit.getInstance&&MusicKit.getInstance().skipToNextItem)return true;
if(isPureAudioSite())return true;
if(isShortsLike())return true;
var mp=ytp();
if(mp&&typeof mp.nextVideo==='function')return true;
if(nextTrackBtn())return true;
if(findNextLink())return true;
}catch(e){}
return false;
}
function normArtUrl(u){
if(!u)return '';
var s=String(u).trim();
if(s.indexOf('//')===0)s='https:'+s;
return s.indexOf('http')===0?s:'';
}
function pickArtwork(list){
if(!list||!list.length)return '';
var best='',bestSz=-1;
for(var i=0;i<list.length;i++){
var a=list[i];if(!a||!a.src)continue;
var nu=normArtUrl(a.src);if(!nu)continue;
var sz=0;
if(a.sizes){var p=String(a.sizes).split('x');sz=parseInt(p[0],10)||0;}
if(sz>=bestSz){bestSz=sz;best=nu;}
}
return best;
}
function imgUrlOf(im){
if(!im)return '';
try{
if(im.tagName==='IMG'){
var u=normArtUrl(im.currentSrc||im.src||'');
if(u)return u;
var ss=im.getAttribute&&im.getAttribute('srcset');
if(ss){
var parts=ss.split(',');
for(var i=parts.length-1;i>=0;i--){
var tok=parts[i].trim().split(/\s+/)[0];
var nu=normArtUrl(tok);
if(nu)return nu;
}
}
}else if(im.style&&im.style.backgroundImage){
var mBg=im.style.backgroundImage.match(/url\(["']?([^"')]+)["']?\)/);
if(mBg)return normArtUrl(mBg[1]);
}
}catch(e){}
return '';
}
function parseSpotifyDocTitle(){
try{
var dt=(document.title||'').trim();
var seps=[' \u2022 ',' \u00B7 ',' \u2013 ',' \u2014 '];
for(var i=0;i<seps.length;i++){
var sepIdx=dt.indexOf(seps[i]);
if(sepIdx>0){
var p1=dt.slice(0,sepIdx).trim();
var p2=dt.slice(sepIdx+seps[i].length).replace(/\s*[-|]\s*Spotify.*$/i,'').trim();
if(p1&&!/^spotify/i.test(p1)){
return {t:p1,ar:(p2&&!/^spotify/i.test(p2))?p2:''};
}
}
}
}catch(e){}
return {t:'',ar:''};
}
function readSpotifyDomMeta(){
var dt='',da='',dart='';
try{
var npw=document.querySelector('[data-testid="now-playing-widget"],[aria-label^="Now playing:" i]');
if(npw){
var al=(npw.getAttribute('aria-label')||'').trim();
var mNp=al.match(/^now playing:\s*(.+?)\s+by\s+(.+)$/i);
if(mNp){dt=mNp[1].trim();da=mNp[2].trim();}
}
var bar=npw||spotifyPlayerBar();
if(bar){
if(!dt){
var tEl=bar.querySelector('[data-testid="context-item-link"],[data-testid="context-item-info-title"] a,[data-testid="context-item-info-title"],a[href*="/track/"],a[href*="/episode/"]');
if(tEl)dt=(tEl.textContent||'').trim();
}
if(!da){
var aEl=bar.querySelector('[data-testid="context-item-info-subtitles"],[data-testid="context-item-info-artist"],a[href*="/artist/"]');
if(aEl)da=(aEl.textContent||'').trim();
}
var im=bar.querySelector('img[data-testid="cover-art-image"],img[src*="i.scdn.co/image/"],img[src*="scdn.co"]');
if(im)dart=imgUrlOf(im);
}
if(!dart){
var im2=document.querySelector('[data-testid="now-playing-bar"] img[data-testid="cover-art-image"],[data-testid="now-playing-bar"] img[src*="scdn.co"],footer[data-testid="now-playing-bar"] img[src*="scdn.co"]');
if(im2)dart=imgUrlOf(im2);
}
if(!dt||!dart){
var rows=document.querySelectorAll('[data-testid="tracklist-row"]');
for(var i=0;i<rows.length;i++){
var r=rows[i];
var isPlayRow=!!r.querySelector('button[aria-label*="Pause" i],img[src*="equaliser"]');
if(isPlayRow){
if(!dt){
var rt=r.querySelector('a[href*="/track/"],[dir="auto"]');
if(rt)dt=(rt.textContent||'').trim();
}
if(!da){
var ra=r.querySelector('a[href*="/artist/"]');
if(ra)da=(ra.textContent||'').trim();
}
if(!dart){
var ri=r.querySelector('img[src*="scdn.co"]');
if(ri)dart=imgUrlOf(ri);
}
break;
}
}
}
}catch(e){}
return {t:dt,ar:da,art:dart};
}
function readMediaMeta(){
var t='',ar='',art='';
var now=Date.now();
var isSp=isSpotifyHost();
var msT='',msAr='',msArt='';
try{
var md=navigator.mediaSession&&navigator.mediaSession.metadata;
if(md){
msT=(md.title||'').trim();
msAr=(md.artist||md.album||'').trim();
msArt=pickArtwork(md.artwork);
}
}catch(e){}
if(msT&&msT!==spRawMsT){spRawMsT=msT;spRawMsAt=now;}
if(lastCreatedMeta&&(!msT||lastCreatedMetaAt>spRawMsAt)){
if(lastCreatedMeta.title)msT=lastCreatedMeta.title;
if(lastCreatedMeta.artist)msAr=lastCreatedMeta.artist;
var cArt=pickArtwork(lastCreatedMeta.artwork);
if(cArt)msArt=cArt;
}else if(lastCreatedMeta&&!msArt){
var cArt2=pickArtwork(lastCreatedMeta.artwork);
if(cArt2&&(!msT||!lastCreatedMeta.title||lastCreatedMeta.title===msT))msArt=cArt2;
}
if(msT&&msT!==spMsT){spMsT=msT;spMsAt=now;}
if(msArt&&msArt!==spMsArt){spMsArt=msArt;spMsArtAt=now;}
if(isSp){
var dm=readSpotifyDomMeta();
var docm=parseSpotifyDocTitle();
if(dm.t&&dm.t!==spDomT){spDomT=dm.t;spDomAt=now;}
if(dm.art&&dm.art!==spDomArt){spDomArt=dm.art;spDomArtAt=now;}
if(docm.t&&docm.t!==spDocT){spDocT=docm.t;spDocAt=now;}
var bestT='',bestAr='',bestArt='',bestAt=-1;
if(spNetT&&spNetAt>=bestAt){bestT=spNetT;bestAr=spNetAr;bestArt=spNetArt;bestAt=spNetAt;}
if(msT&&spMsAt>bestAt){bestT=msT;bestAr=msAr;bestArt=msArt;bestAt=spMsAt;}
if(dm.t&&spDomAt>bestAt){bestT=dm.t;bestAr=dm.ar;bestArt=dm.art;bestAt=spDomAt;}
if(docm.t&&spDocAt>bestAt){bestT=docm.t;bestAr=docm.ar;bestAt=spDocAt;}
t=bestT||spNetT||msT||dm.t||docm.t;
ar=bestAr||spNetAr||msAr||dm.ar||docm.ar;
var artBestAt=-1;
if(spNetArt&&spNetAt>=artBestAt){art=spNetArt;artBestAt=spNetAt;}
if(msArt&&spMsArtAt>artBestAt){art=msArt;artBestAt=spMsArtAt;}
if(dm.art&&spDomArtAt>artBestAt){art=dm.art;artBestAt=spDomArtAt;}
if(!art)art=bestArt||spNetArt||msArt||dm.art;
return {t:t.slice(0,120),ar:ar.slice(0,80),art:art.slice(0,512)};
}
t=msT;ar=msAr;art=msArt;
if(!t){
try{
var stEl=document.querySelector('ytmusic-player-bar .title,.playbackSoundBadge__titleLink span:last-child,[data-testid="context-item-link"]');
if(stEl)t=(stEl.textContent||'').trim();
}catch(e){}
}
if(!ar){
try{
var saEl=document.querySelector('ytmusic-player-bar .byline a,.playbackSoundBadge__lightLink,[data-testid="context-item-info-artist"]');
if(saEl)ar=(saEl.textContent||'').trim();
}catch(e){}
}
if(!art){
try{
var im=document.querySelector('ytmusic-player-bar img.image,.playbackSoundBadge__avatar span[style],img[data-testid="cover-art-image"]');
if(im)art=imgUrlOf(im);
}catch(e){}
}
return {t:t.slice(0,120),ar:ar.slice(0,80),art:art.slice(0,512)};
}
function ownAudioState(){
var el=playingAudioEl();
var s=0;
var now=Date.now();
var skipping=skipLoadUntil&&now<skipLoadUntil&&!audioUserPaused;
var skipReadyAge=(now-skipAt)>=850;
if(el){
lastAudio=el;
if(el.readyState<3){
if(skipping)skipSawLoad=true;
s=3;
}else if(skipping&&skipBefore&&!skipSawLoad&&!skipReadyAge&&!didAdvance(skipBefore)){
s=3;
}else{
if(skipping)skipLoadUntil=0;
s=1;
}
}else{
var ms='';
try{ms=navigator.mediaSession?navigator.mediaSession.playbackState:'';}catch(e){}
var ds=domAudioState();
if(ms==='playing'||ds===1){
if(skipping&&skipBefore&&!skipSawLoad&&!skipReadyAge&&!didAdvance(skipBefore)){s=3;}
else{if(skipping)skipLoadUntil=0;s=1;}
}else if(skipping){
skipSawLoad=true;
s=3;
}else if(ms==='paused'||ds===2||(lastAudio&&lastAudio.paused&&!lastAudio.ended)){
s=2;
}
}
var hasNext=hasNextTrack();
var m=readMediaMeta();
var ad=(el&&isFinite(el.duration)&&el.duration>0)?Math.round(el.duration):0;
return {s:s,n:hasNext,t:m.t,ar:m.ar,art:m.art,d:ad};
}
function reportAudio(force){
try{
var o=ownAudioState();
if(!isTop){
if(o.s>0||o.t){
try{window.parent.postMessage({lq:1,t:'ast',s:o.s,n:o.n,title:o.t,ar:o.ar,art:o.art,d:o.d||0},'*');}catch(e){}
}
return;
}
if(o.s===0&&kidAst&&Date.now()-kidAstAt<6000&&kidAst.s>0){
o={s:kidAst.s,n:!!kidAst.n,t:kidAst.title||o.t,ar:kidAst.ar||o.ar,art:kidAst.art||o.art,d:kidAst.d||0};
}
var k=o.s+'|'+(o.n?1:0)+'|'+o.t+'|'+o.ar+'|'+o.art+'|'+(o.d>0?(o.d<4?1:2):0);
if(force||k!==asig){
asig=k;
if(window.AurexMedia&&window.AurexMedia.astate){
window.AurexMedia.astate(o.s,!!o.n,o.t||'',o.ar||'',o.art||'',o.d||0);
}
}
}catch(e){}
}
function hasAudio(){return ownAudioState().s>0;}
function clickAudioPlayPause(want){
var sels=want?[
'button[data-testid="control-button-playpause"][aria-label*="Play" i]',
'button[data-testid="play-button"][aria-label*="Play" i]',
'button[data-testid="control-button-playpause"]',
'ytmusic-player-bar #play-pause-button',
'.playControl:not(.playing)',
'button[aria-label*="Play" i]:not([disabled])'
]:[
'button[data-testid="control-button-playpause"][aria-label*="Pause" i]',
'button[data-testid="play-button"][aria-label*="Pause" i]',
'button[data-testid="control-button-playpause"]',
'ytmusic-player-bar #play-pause-button',
'.playControl.playing',
'button[aria-label*="Pause" i]:not([disabled])'
];
for(var i=0;i<sels.length;i++){
try{var b=document.querySelector(sels[i]);if(b){b.click();return true;}}catch(e){}
}
return false;
}
function setAudioPlay(want){
audioUserPaused=!want;if(!want)skipLoadUntil=0;
var el=playingAudioEl()||(lastAudio&&!lastAudio.ended?lastAudio:null);
var acted=false;
if(el){
if(want)doPlay(el);else doPause(el);
acted=true;
}
var h=msHandlers[want?'play':'pause'];
if(typeof h==='function'){
try{h({action:want?'play':'pause'});acted=true;}catch(e){}
}
if(!acted){clickAudioPlayPause(want);}
setTimeout(function(){
var curS=ownAudioState().s;
if((want&&curS!==1)||(!want&&curS===1)){clickAudioPlayPause(want);}
reportAudio();
},220);
setTimeout(reportAudio,650);
}
function toggleAudio(){setAudioPlay(ownAudioState().s!==1);}
var nextSeq=0;
function mediaSnap(){
"""
private val PIP_JS_P4 = """var v=cur(),a=playingAudioEl()||lastAudio,m=v||a;
var mm=readMediaMeta();
return {
href:location.href,
src:(m&&(m.currentSrc||m.src))||'',
title:mm.t||document.title||'',
art:mm.art||'',
dur:(m&&isFinite(m.duration)&&m.duration>0)?Math.round(m.duration):0,
time:(m&&isFinite(m.currentTime))?m.currentTime:-1
};
}
function didAdvance(b){
if(!b)return true;
var n=mediaSnap();
if(n.href!==b.href)return true;
if(b.src&&n.src&&n.src!==b.src)return true;
if(b.title&&n.title&&n.title!==b.title)return true;
if(b.art&&n.art&&n.art!==b.art)return true;
if(b.dur>0&&n.dur>0&&Math.abs(n.dur-b.dur)>=2)return true;
if(b.time>2.0&&n.time>=0&&n.time<b.time-1.5)return true;
return false;
}
function fireClick(el){
if(!el)return false;
try{
el.click();
return true;
}catch(e){
try{el.dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true,view:window}));return true;}catch(e2){return false;}
}
}
function fireKey(key,code,keyCode,shift,ctrl){
try{
var target=document.activeElement||document.body||document;
var opts={key:key,code:code,keyCode:keyCode,which:keyCode,shiftKey:!!shift,ctrlKey:!!ctrl,bubbles:true,cancelable:true};
target.dispatchEvent(new KeyboardEvent('keydown',opts));
target.dispatchEvent(new KeyboardEvent('keyup',opts));
if(ctrl){
document.dispatchEvent(new KeyboardEvent('keydown',opts));
window.dispatchEvent(new KeyboardEvent('keydown',opts));
}
return true;
}catch(e){return false;}
}
function settleAfterSkip(seq){
[160,420,850,1450,2400].forEach(function(ms){
setTimeout(function(){
if(seq!==nextSeq)return;
try{
if(pipOn){
enforce();
var nv=playingVideo();
if(nv&&nv!==vid)retarget(nv);
}
if(!userPaused&&!window.__aurexExplicitUserPause){
var v=cur();
if(v&&v.paused&&!v.ended&&v.readyState>=2){
var mp=ytp();
allow=true;try{if(mp&&mp.playVideo)mp.playVideo();}catch(e){}allow=false;
doPlay(v);
}
var a=playingAudioEl()||lastAudio;
if(a&&a.paused&&!a.ended&&a.readyState>=2&&!audioUserPaused){doPlay(a);}
}
if(pipOn&&ms===850)revive();
report();
reportAudio(true);
window.__aurexReport&&window.__aurexReport();
}catch(e){}
},ms);
});
}
function nextTrack(){
if(fwd('nextTrack'))return true;
var seq=++nextSeq;
armTransition(6000);
userPaused=false;
audioUserPaused=false;
var before=mediaSnap();
skipBefore=before;
skipAt=Date.now();
skipSawLoad=false;
skipLoadUntil=skipAt+4500;
report();
reportAudio(true);
var usedMs=false,usedMp=false,usedBtn=false,usedLink=false;
if(isSpotifyHost()){
var spB=spotifySkipBtn(true);
if(spB&&fireClick(spB)){usedBtn=true;}
else if(typeof msHandlers.nexttrack==='function'){try{msHandlers.nexttrack({action:'nexttrack'});usedMs=true;}catch(e){}}
else{fireKey('ArrowRight','ArrowRight',39,false,true);}
}else if(isShortsLike()){
var sb=qDeepCtrl(['#navigation-button-down button','button[aria-label*="Next video" i]'],BAD_NEXT_RE,document,0);
if(sb&&fireClick(sb)){usedBtn=true;}
else{fireKey('ArrowDown','ArrowDown',40,false);}
}else if(window.MusicKit&&MusicKit.getInstance&&MusicKit.getInstance().skipToNextItem){
try{MusicKit.getInstance().skipToNextItem();usedMs=true;}catch(e){}
}else if(typeof msHandlers.nexttrack==='function'){
try{msHandlers.nexttrack({action:'nexttrack'});usedMs=true;}catch(e){}
}else{
var mp=ytp();
var plLen=0;
try{if(mp&&mp.getPlaylist){var pl=mp.getPlaylist();if(pl&&pl.length)plLen=pl.length;}}catch(e){}
var ytNextA=document.querySelector('a.ytp-next-button[href*="/watch?v="],.ytp-next-button[href*="/watch?v="]');
if(mp&&typeof mp.nextVideo==='function'&&plLen>1){
try{mp.nextVideo();usedMp=true;}catch(e){}
}else if(ytNextA&&fireClick(ytNextA)){
usedBtn=true;
}else{
var b0=nextTrackBtn();
var isYtMobileNoHref=b0&&location.hostname.indexOf('youtube.com')>=0&&!b0.getAttribute('href')&&plLen<=1;
if(b0&&!isYtMobileNoHref&&fireClick(b0)){usedBtn=true;}
else{
var l0=findNextLink();
if(l0&&fireClick(l0)){usedLink=true;}
else if(mp&&typeof mp.nextVideo==='function'){try{mp.nextVideo();usedMp=true;}catch(e){}}
else if(b0&&fireClick(b0)){usedBtn=true;}
}
}
}
setTimeout(function(){
if(seq!==nextSeq)return;
if(!didAdvance(before)){
var moved=false;
if(!usedBtn){
var b1=nextTrackBtn();
if(b1&&fireClick(b1)){usedBtn=true;moved=true;}
}
if(!moved&&!usedMp){
var mp1=ytp();
if(mp1&&typeof mp1.nextVideo==='function'){try{mp1.nextVideo();usedMp=true;moved=true;}catch(e){}}
}
if(!moved&&!usedLink){
var l1=findNextLink();
if(l1&&fireClick(l1)){usedLink=true;moved=true;}
}
if(!moved&&isSpotifyHost()){
if(!usedMs&&typeof msHandlers.nexttrack==='function'){try{msHandlers.nexttrack({action:'nexttrack'});usedMs=true;moved=true;}catch(e){}}
if(!moved){fireKey('ArrowRight','ArrowRight',39,false,true);moved=true;}
}
if(!moved&&location.hostname.indexOf('youtube.com')>=0){
fireKey('N','KeyN',78,true);
}
}
setTimeout(function(){
if(seq!==nextSeq)return;
if(!didAdvance(before)){
if(isSpotifyHost()){spotifyPlayNextRow();}
else if(!usedLink){var l2=findNextLink();if(l2){fireClick(l2);}}
}
report();reportAudio(true);
try{window.__aurexReport&&window.__aurexReport();}catch(e){}
},220);
},160);
settleAfterSkip(seq);
return true;
}
function prevTrack(){
if(fwd('prevTrack'))return true;
armTransition(4500);
userPaused=false;
audioUserPaused=false;
var v=cur(),a=playingAudioEl()||lastAudio,m=v||a;
var mp=ytp();
var t=(mp&&mp.getCurrentTime)?mp.getCurrentTime():(m&&isFinite(m.currentTime)?m.currentTime:0);
if(t>3.5){
try{if(mp&&mp.seekTo)mp.seekTo(0,true);else if(m)m.currentTime=0;}catch(e){}
setTimeout(function(){report();reportAudio();},200);
return true;
}
if(isShortsLike()){
var upb=qDeepCtrl(['#navigation-button-up button','button[aria-label*="Previous" i]'],BAD_PREV_RE,document,0);
if(upb&&fireClick(upb)){settleAfterSkip(++nextSeq);return true;}
fireKey('ArrowUp','ArrowUp',38,false);settleAfterSkip(++nextSeq);return true;
}
if(window.MusicKit&&MusicKit.getInstance&&MusicKit.getInstance().skipToPreviousItem){
try{MusicKit.getInstance().skipToPreviousItem();settleAfterSkip(++nextSeq);return true;}catch(e){}
}
if(typeof msHandlers.previoustrack==='function'){
try{msHandlers.previoustrack({action:'previoustrack'});settleAfterSkip(++nextSeq);return true;}catch(e){}
}
if(mp&&typeof mp.previousVideo==='function'){
try{mp.previousVideo();settleAfterSkip(++nextSeq);return true;}catch(e){}
}
var pb=prevTrackBtn();
if(pb&&fireClick(pb)){settleAfterSkip(++nextSeq);return true;}
try{if(mp&&mp.seekTo)mp.seekTo(0,true);else if(m)m.currentTime=0;}catch(e){}
setTimeout(function(){report();reportAudio();},200);
return true;
}
function enterAudio(){
audioPipOn=true;
audioUserPaused=false;
try{
Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});
Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});
}catch(e){}
var el=playingAudioEl()||lastAudio;
if(el&&el.paused&&!el.ended)doPlay(el);
reportAudio();
return true;
}
function exitAudio(shouldPause){
audioPipOn=false;
try{delete document.hidden;delete document.visibilityState;}catch(e){}
if(shouldPause)setAudioPlay(false);
setTimeout(reportAudio,140);
}
setInterval(function(){
if(audioPipOn||pipOn||!document.hidden){reportAudio();}
},1000);
var ytAudioObjs=[],ytAudioMeta=[],ytAudSwTok=0;
function ytTrackInfo(t){
 try{
  if(!t||typeof t!=='object')return null;
  var name='',id='',isDef=false;
  if(typeof t.name==='string'&&t.name)name=t.name;
  if(typeof t.displayName==='string'&&t.displayName)name=t.displayName;
  if(typeof t.id==='string'&&t.id)id=t.id;
  if(t.isDefault===true)isDef=true;
  if(!name){
   for(var k in t){
    try{
     var v=t[k];
     if(v&&typeof v==='object'){
      if(typeof v.name==='string'&&v.name){name=v.name;if(typeof v.id==='string'&&v.id)id=id||v.id;if(v.isDefault===true)isDef=true;break;}
      if(typeof v.displayName==='string'&&v.displayName){name=v.displayName;if(typeof v.id==='string'&&v.id)id=id||v.id;break;}
     }
    }catch(e){}
   }
  }
  if(!name&&typeof t.getLanguageName==='function'){try{name=String(t.getLanguageName()||'');}catch(e){}}
  if(!name&&typeof t.toString==='function'){try{var ts=String(t.toString());if(ts&&ts!=='[object Object]')name=ts;}catch(e){}}
  return name?{n:name,id:id||name,d:isDef}:null;
 }catch(e){return null;}
}
function audioTracks(){
 try{
  var y=ytp();
  if(!y||typeof y.getAvailableAudioTracks!=='function')return '';
  var raw=y.getAvailableAudioTracks();
  if(!raw||raw.length<2){ytAudioObjs=[];ytAudioMeta=[];return '';}
  var curObj=(typeof y.getAudioTrack==='function')?y.getAudioTrack():null;
  var curInfo=ytTrackInfo(curObj);
  var list=[],objs=[],meta=[],curIdx=0;
  for(var i=0;i<raw.length;i++){
   var info=ytTrackInfo(raw[i]);
   if(!info)continue;
   var idx=list.length;
   objs.push(raw[i]);
   meta.push(info);
   list.push({i:idx,n:info.n});
   if(curInfo&&(info.id===curInfo.id||info.n===curInfo.n)){curIdx=idx;}
  }
  ytAudioObjs=objs;
  ytAudioMeta=meta;
  if(list.length<2)return '';
  return JSON.stringify({l:list,c:curIdx});
 }catch(e){return '';}
}
function setAudioTrack(idx){
 try{
  var i=parseInt(idx,10);
  var y=ytp();
  if(!y||typeof y.setAudioTrack!=='function')return;
  var wantMeta=ytAudioMeta[i]||null;
  var t=null;
  // Always grab a fresh track instance from YouTube's live player so stale objects never trigger a reload
  if(typeof y.getAvailableAudioTracks==='function'){
   var fresh=y.getAvailableAudioTracks()||[];
   if(wantMeta){
    for(var j=0;j<fresh.length;j++){
     var fi=ytTrackInfo(fresh[j]);
     if(fi&&(fi.id===wantMeta.id||fi.n===wantMeta.n)){t=fresh[j];break;}
    }
   }
   if(!t&&fresh[i])t=fresh[i];
  }
  if(!t)t=ytAudioObjs[i];
  if(!t)return;
  // Skip if already on the requested audio track
  try{
   var curObj=y.getAudioTrack&&y.getAudioTrack();
   var curI=ytTrackInfo(curObj),tI=ytTrackInfo(t);
   if(curI&&tI&&(curI.id===tI.id||curI.n===tI.n))return;
  }catch(e){}
  var v=cur();
  var savedT=0;
  try{if(y.getCurrentTime&&!isAd(y)){var ct=y.getCurrentTime();if(isFinite(ct)&&ct>0)savedT=ct;}}catch(e){}
  if(!(savedT>0)&&v&&isFinite(v.currentTime)&&v.currentTime>0)savedT=v.currentTime;
  var wasPlaying=v?(!v.paused&&!v.ended):true;
  var tok=++ytAudSwTok;
  // Guard PIP_JS so YouTube's brief MSE audio buffer swap never latches userPaused=true or stalls!
  allowUntil=Math.max(allowUntil,Date.now()+3500);
  if(wasPlaying){
   pipTransUntil=Math.max(pipTransUntil,Date.now()+3500);
   userPaused=false;
   window.__aurexExplicitUserPause=false;
  }
  y.setAudioTrack(t);
  // Seamless position + playback continuity guard: if YouTube's MSE swap resets to 0:00 or pauses, snap back immediately!
  var checks=0,restoredSeek=false;
  var iv=setInterval(function(){
   try{
    checks++;
    if(tok!==ytAudSwTok||checks>28){clearInterval(iv);sync_();return;}
    var v2=cur(),y2=ytp();
    if(!v2||!v2.isConnected)return;
    var nowT=v2.currentTime||0;
    try{if(y2&&y2.getCurrentTime&&!isAd(y2)){var yc=y2.getCurrentTime();if(isFinite(yc)&&yc>=0)nowT=yc;}}catch(e){}
    if(savedT>2.0&&nowT<savedT-1.8&&!restoredSeek&&v2.readyState>=1){
     restoredSeek=true;
     try{
      if(y2&&y2.seekTo&&!isAd(y2))y2.seekTo(savedT,true);
      else v2.currentTime=savedT;
     }catch(e){try{v2.currentTime=savedT;}catch(e2){}}
    }
    if(wasPlaying&&v2.paused&&!v2.ended&&!window.__aurexExplicitUserPause){
     allow=true;try{if(y2&&y2.playVideo&&!isAd(y2))y2.playVideo();}catch(e){}allow=false;
     doPlay(v2);
    }
    if(checks>=6&&!v2.seeking&&v2.readyState>=3&&(!wasPlaying||!v2.paused)&&(savedT<=2.0||nowT>=savedT-1.5)){
     clearInterval(iv);
     sync_();
    }
   }catch(e){clearInterval(iv);}
  },90);
 }catch(e){}
}
var activeCapId='',capTrackRefs={},capMetaMap={},ytSyncOn=false,ytSyncLang='',ytSyncAuto=0;
function absCapUrl(u){
 try{
  var s=String(u||'').trim();
  if(!s||/^javascript:/i.test(s)||/^data:/i.test(s))return '';
  return new URL(s,location.href).href;
 }catch(e){return '';}
}
function jwAny(){
 try{
  if(!window.jwplayer)return null;
  var j=window.jwplayer();
  if(j&&typeof j.getCaptionsList==='function')return j;
  j=window.jwplayer(0);
  if(j&&typeof j.getCaptionsList==='function')return j;
 }catch(e){}
 return null;
}
function hlsAny(){
 try{
  var v=cur();
  var cands=[window.hls,window.hlsPlayer,window.HlsPlayer,window.xplayer&&window.xplayer.hls,window.xplayer&&window.xplayer._hls,window.player&&window.player.hls,v&&v.hls,v&&v._hls];
  for(var i=0;i<cands.length;i++){
   var h=cands[i];
   if(h&&Array.isArray(h.subtitleTracks)&&h.subtitleTracks.length>0)return h;
  }
 }catch(e){}
 return null;
}
function vjsPlayers(){
 try{
  if(window.videojs&&typeof window.videojs.getAllPlayers==='function')return window.videojs.getAllPlayers()||[];
 }catch(e){}
 return [];
}
function ytCurVidId(){
 try{
  var m=location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/|\/embed\/)([A-Za-z0-9_-]{11})/);
  return m?m[1]:'';
 }catch(e){return '';}
}
function ytCcBtn(){
 try{
  return document.querySelector('button.ytp-subtitles-button,button.ytm-closed-captioning-button,.ytmClosedCaptioningButtonButton,button[aria-label*="Subtitles" i],button[aria-label*="Captions" i]');
 }catch(e){return null;}
}
function ytActiveState(){
 try{
  var y=ytp();
  if(!y)return {on:0,l:'',a:0};
  var tr=(typeof y.getOption==='function')?(y.getOption('captions','track')||y.getOption('cc','track')):null;
  var lang=(tr&&typeof tr==='object'&&tr.languageCode)?String(tr.languageCode):'';
  var vss=(tr&&typeof tr==='object'&&tr.vssId)?String(tr.vssId):'';
  var isA=(tr&&tr.kind==='asr')||vss.indexOf('a.')===0?1:0;
  var btn=ytCcBtn();
  var pressed=btn?btn.getAttribute('aria-pressed'):null;
  var hasDomCue=!!document.querySelector('.caption-visual-line,.ytp-caption-segment');
  var on=0;
  if(lang){
   on=(pressed==='false'&&!hasDomCue)?0:1;
  }else if(pressed==='true'||hasDomCue){
   on=1;
  }
  if(on&&!lang){
   var tl=(typeof y.getOption==='function'&&y.getOption('captions','tracklist'))||[];
   if(tl&&tl.length){
    lang=String(tl[0].languageCode||'');
    isA=(tl[0].kind==='asr'||String(tl[0].vssId||'').indexOf('a.')===0)?1:0;
   }
  }
  return {on:on,l:lang,a:isA};
 }catch(e){return {on:0,l:'',a:0};}
}
function cleanCueTxt(s){
 try{return String(s||'').replace(/<[^>]+>/g,'').replace(/\{\\[^}]+\}/g,'').replace(/\s+/g,' ').trim();}catch(e){return '';}
}
function readLiveCaptions(v){
 try{
  var out=[],seen={};
  function pushLines(raw){
   var ls=String(raw||'').split('\n');
   for(var k=0;k<ls.length;k++){
    var c=cleanCueTxt(ls[k]);
    if(c&&!seen[c]){seen[c]=1;out.push(c);}
   }
  }
  var y=ytp();
  if(y&&(ytSyncOn||activeCapId.indexOf('yt:')===0||ytActiveState().on===1)){
   var lines=document.querySelectorAll('.caption-visual-line');
   if(lines&&lines.length){
    for(var li=0;li<lines.length;li++){
     var ltx=lines[li]&&lines[li].textContent;
     if(ltx)pushLines(ltx);
    }
   }else{
    var segs=document.querySelectorAll('.ytp-caption-segment,.captions-text span');
    for(var yi=0;yi<segs.length;yi++){
     var tx=segs[yi]&&segs[yi].textContent;
     if(tx)pushLines(tx);
    }
   }
   if(out.length)return out.slice(-2);
  }
  if(!activeCapId||!v)return [];
  var tr=capTrackRefs[activeCapId];
  if(tr&&tr.activeCues&&tr.activeCues.length){
   for(var i=0;i<tr.activeCues.length;i++){
    var ac=tr.activeCues[i];
    if(ac&&ac.text)pushLines(ac.text);
   }
  }
  if(!out.length&&v.textTracks){
   for(var j=0;j<v.textTracks.length;j++){
    var tt=v.textTracks[j];
    if(!tt||tt.mode==='disabled')continue;
    if(tt.kind==='metadata'||tt.kind==='chapters'||tt.kind==='descriptions')continue;
    if(tt.activeCues&&tt.activeCues.length){
     for(var m=0;m<tt.activeCues.length;m++){
      var c2=tt.activeCues[m];
      if(c2&&c2.text)pushLines(c2.text);
     }
    }
   }
  }
  return out.slice(-2);
 }catch(e){return [];}
}
function captions(){
 try{
  if(frameMode&&pipOn)return (Date.now()-kidCapsAt<6000)?kidCaps:'';
  var v=cur(),list=[],seen={},refs={},meta={},hasYtTracks=false;
  var JUNK=/(thumb|thumbs|sprite|sprites|storyboard|storyboards|preview|previews|bif|mosaic|trickplay|scrub|seek_preview|hover|chapters)/i;
  function addCap(id,lbl,lang,url,isAuto,src,refObj,vssId){
   var u=absCapUrl(url);
   if(u&&JUNK.test(u))return;
   var lb=String(lbl||'').trim()||String(lang||'').trim()||'Captions';
   if(JUNK.test(lb))return;
   var baseL=String(lang||'').replace('_','-').split('-')[0].toLowerCase();
   var key=baseL?(baseL+'|'+(isAuto?1:0)):(u||(lb.toLowerCase()+'|'+(isAuto?1:0)));
   if(seen[key])return;
   seen[key]=1;
   if(refObj)refs[id]=refObj;
   meta[id]={l:String(lang||''),a:isAuto?1:0,u:u,v:String(vssId||'')};
   list.push({i:id,n:lb,l:String(lang||''),u:u,a:isAuto?1:0,s:src});
  }
  /* 1. YouTube SPA-safe captionTracks (live getPlayerResponse + captions tracklist module) */
  try{
   var y=ytp();
   var curVid=ytCurVidId();
   var pr=(y&&y.getPlayerResponse&&y.getPlayerResponse())||null;
   if((!pr||!pr.captions)&&window.ytInitialPlayerResponse){
    var initId=window.ytInitialPlayerResponse.videoDetails&&window.ytInitialPlayerResponse.videoDetails.videoId;
    if(!curVid||!initId||initId===curVid)pr=window.ytInitialPlayerResponse;
   }
   var ct=pr&&pr.captions&&pr.captions.playerCaptionsTracklistRenderer&&pr.captions.playerCaptionsTracklistRenderer.captionTracks;
   if(ct&&ct.length){
    for(var i=0;i<ct.length;i++){
     var t=ct[i];if(!t||!t.baseUrl)continue;
     var isA=(t.kind==='asr')||(String(t.vssId||'').indexOf('a.')===0);
     var nm=(t.name&&(t.name.simpleText||(t.name.runs&&t.name.runs[0]&&t.name.runs[0].text)))||t.languageCode||'Captions';
     if(isA&&!/auto/i.test(nm))nm=nm+' (Auto)';
     var bu=String(t.baseUrl);
     if(bu.indexOf('fmt=')<0)bu+=(bu.indexOf('?')>=0?'&':'?')+'fmt=json3';
     hasYtTracks=true;
     addCap('yt:'+i,nm,t.languageCode||'',bu,isA,'yt',null,t.vssId||'');
    }
   }else if(y&&typeof y.getOption==='function'){
    try{if(typeof y.loadModule==='function')y.loadModule('captions');}catch(e2){}
    var tl=y.getOption('captions','tracklist')||[];
    for(var ti0=0;ti0<tl.length;ti0++){
     var tr0=tl[ti0];if(!tr0)continue;
     var isA0=(tr0.kind==='asr')||(String(tr0.vssId||'').indexOf('a.')===0);
     var nm0=tr0.displayName||tr0.languageName||tr0.languageCode||'Captions';
     if(isA0&&!/auto/i.test(nm0))nm0=nm0+' (Auto)';
     hasYtTracks=true;
     addCap('yt:'+ti0,nm0,tr0.languageCode||'','',isA0,'yt',null,tr0.vssId||'');
    }
   }
  }catch(e){}
  /* 2. HTML5 <video> <track> elements & textTracks (all generic, adult, anime, embed sites) */
  if(v&&!hasYtTracks){
   try{
    var trEls=v.querySelectorAll('track');
    for(var ti=0;ti<trEls.length;ti++){
     var te=trEls[ti];
     var kd=(te.kind||'subtitles').toLowerCase();
     if(kd!=='subtitles'&&kd!=='captions'&&kd!=='')continue;
     var tu=te.getAttribute('src')||te.src||'';
     addCap('tr:'+ti,te.label||te.srclang||('Captions '+(ti+1)),te.srclang||'',tu,false,'dom',te.track||null,'');
    }
   }catch(e){}
   try{
    var tts=v.textTracks;
    for(var dj=0;tts&&dj<tts.length;dj++){
     var dt=tts[dj];if(!dt)continue;
     var dk=(dt.kind||'').toLowerCase();
     if(dk!=='subtitles'&&dk!=='captions')continue;
     var dl=dt.label||dt.language||('Captions '+(dj+1));
     addCap('dom:'+dj,dl,dt.language||'','',false,'dom',dt,'');
    }
   }catch(e){}
  }
  /* 3. Video.js remoteTextTracks & textTracks */
  if(!hasYtTracks){
   try{
    var vps=vjsPlayers();
    for(var vi=0;vi<vps.length;vi++){
     var vp=vps[vi];if(!vp)continue;
     var rts=(vp.remoteTextTracks&&vp.remoteTextTracks())||(vp.textTracks&&vp.textTracks());
     if(!rts)continue;
     for(var vj=0;vj<rts.length;vj++){
      var vt=rts[vj];if(!vt)continue;
      var vk=(vt.kind||'subtitles').toLowerCase();
      if(vk!=='subtitles'&&vk!=='captions'&&vk!=='')continue;
      addCap('vjs:'+vi+'_'+vj,vt.label||vt.language||('Captions '+(vj+1)),vt.language||'',vt.src||'',false,'dom',vt,'');
     }
    }
   }catch(e){}
  }
  /* 4. JW Player captions */
  try{
   var jw=jwAny();
   if(jw){
    var jcl=jw.getCaptionsList()||[];
    for(var ji=0;ji<jcl.length;ji++){
     var jc=jcl[ji];if(!jc)continue;
     var jn=String(jc.label||jc.id||'');
     if(!jn||/^off$/i.test(jn))continue;
     addCap('jw:'+ji,jn,jc.language||'',jc.file||'',false,'jw',null,'');
    }
   }
  }catch(e){}
  /* 5. hls.js subtitleTracks */
  try{
   var hl=hlsAny();
   if(hl){
    for(var hi=0;hi<hl.subtitleTracks.length;hi++){
     var ht=hl.subtitleTracks[hi];if(!ht)continue;
     addCap('hls:'+hi,ht.name||ht.lang||('Subtitles '+(hi+1)),ht.lang||'',ht.url||'',false,'hls',null,'');
    }
   }
  }catch(e){}
  /* 6. Adult & streaming player configs (Pornhub, xHamster, XVideos) */
  try{
   for(var gk in window){
    if(gk.indexOf('flashvars_')===0){
     var fv=window[gk];
     var cc=fv&&(fv.closedCaptionsFile||fv.subtitles||fv.captions);
     if(typeof cc==='string')addCap('ph:0','English','en',cc,false,'site',null,'');
     else if(Array.isArray(cc)){
      for(var pi=0;pi<cc.length;pi++){
       var p0=cc[pi];
       if(p0&&(p0.url||p0.file||p0.src))addCap('ph:'+pi,p0.label||p0.lang||'Captions',p0.lang||'',p0.url||p0.file||p0.src,false,'site',null,'');
      }
     }
    }
   }
  }catch(e){}
  try{
   var xh=(window.initials&&window.initials.xplayerSettings&&window.initials.xplayerSettings.subtitles)
    ||(window.initials&&window.initials.videoModel&&window.initials.videoModel.subtitles)
    ||(window.xplayer&&window.xplayer.subtitles);
   if(xh&&typeof xh==='object'){
    if(Array.isArray(xh)){
     for(var xai=0;xai<xh.length;xai++){
      var xa=xh[xai];
      if(xa&&(xa.url||xa.src||xa.file))addCap('xh:'+xai,xa.label||xa.lang||'Captions',xa.lang||'',xa.url||xa.src||xa.file,false,'site',null,'');
     }
    }else{
     var xk=Object.keys(xh);
     for(var xi=0;xi<xk.length;xi++){
      var xv=xh[xk[xi]];
      var xu=(typeof xv==='string')?xv:(xv&&(xv.url||xv.src||xv.file));
      if(xu)addCap('xh:'+xi,(xv&&xv.label)||xk[xi],xk[xi],xu,false,'site',null,'');
     }
    }
   }
  }catch(e){}
  try{
   var xp=window.html5player;
   if(xp&&xp.subtitles&&Array.isArray(xp.subtitles)){
    for(var xvi=0;xvi<xp.subtitles.length;xvi++){
     var xvs=xp.subtitles[xvi];
     if(xvs&&(xvs.url||xvs.src))addCap('xv:'+xvi,xvs.label||xvs.lang||'Captions',xvs.lang||'',xvs.url||xvs.src,false,'site',null,'');
    }
   }
  }catch(e){}
  /* 7. Performance Resource Timing sweep (skip raw YouTube timedtext when YouTube tracks exist!) */
  if(!hasYtTracks){
   try{
    if(window.performance&&performance.getEntriesByType){
     var ents=performance.getEntriesByType('resource')||[];
     var rIdx=0;
     for(var ri=ents.length-1;ri>=0&&rIdx<8;ri--){
      var rn=ents[ri]&&ents[ri].name;
      if(!rn||rn.length>1500||JUNK.test(rn)||rn.indexOf('/api/timedtext')>=0)continue;
      if(/\.(vtt|webvtt|srt|ttml|ass)(\?|#|$)/i.test(rn)){
       addCap('perf:'+(rIdx++),'','',rn,false,'perf',null,'');
      }
     }
    }
   }catch(e){}
  }
  capTrackRefs=refs;
  capMetaMap=meta;
  var ys=ytActiveState();
  return JSON.stringify({l:list,c:activeCapId,ytOn:ys.on,ytLang:ys.l,ytAuto:ys.a});
 }catch(e){return '';}
}
function ensureCueHideStyle(hide){
 try{
  var hid='__aurexCueHide';
  var el=document.getElementById(hid);
  if(hide&&!el){
   el=document.createElement('style');el.id=hid;
   el.textContent='video::cue{opacity:0!important;color:transparent!important;background:transparent!important;}.ytp-caption-window-container,.caption-window{opacity:0!important;pointer-events:none!important;}';
   (document.head||document.documentElement).appendChild(el);
  }else if(!hide&&el){
   el.remove();
  }
 }catch(e){}
}
function applyYtTrackNow(y,lang,isAuto){
 try{
  if(!y||typeof y.setOption!=='function')return;
  var base=String(lang||'').replace('_','-').split('-')[0].toLowerCase();
  var wantAuto=!!isAuto;
  var tl=(typeof y.getOption==='function'&&y.getOption('captions','tracklist'))||[];
  var pick=null;
  for(var i=0;i<tl.length;i++){
   var t=tl[i];if(!t)continue;
   var tb=String(t.languageCode||'').replace('_','-').split('-')[0].toLowerCase();
   var ta=(t.kind==='asr')||(String(t.vssId||'').indexOf('a.')===0);
   if(tb===base&&ta===wantAuto){pick=t;break;}
  }
  if(!pick){
   for(var j=0;j<tl.length;j++){
    var t2=tl[j];if(!t2)continue;
    var tb2=String(t2.languageCode||'').replace('_','-').split('-')[0].toLowerCase();
    if(tb2===base){pick=t2;break;}
   }
  }
  if(!pick){
   pick={languageCode:lang,vssId:(wantAuto?'a.':'')+lang};
   if(wantAuto)pick.kind='asr';
  }
  y.setOption('captions','track',pick);
 }catch(e){}
}
function syncYtCaption(lang,isAuto){
 try{
  if(fwd('syncYtCaption',[lang,isAuto]))return;
  var l=String(lang||'').trim();
  var a=!!isAuto;
  var y=ytp();
  if(!l){
   ytSyncOn=false;ytSyncLang='';ytSyncAuto=0;
   activeCapId='';
   ensureCueHideStyle(false);
   if(y){
    try{if(typeof y.setOption==='function')y.setOption('captions','track',{});}catch(e){}
   }
   var bOff=ytCcBtn();
   if(bOff&&bOff.getAttribute('aria-pressed')==='true'){try{bOff.click();}catch(e){}}
   return;
  }
  var curSt=ytActiveState();
  var curBase=String(curSt.l||'').replace('_','-').split('-')[0].toLowerCase();
  var wantBase=l.replace('_','-').split('-')[0].toLowerCase();
  var alreadySame=(curSt.on===1&&curBase===wantBase&&(!!curSt.a)===a);
  ytSyncOn=true;ytSyncLang=l;ytSyncAuto=a?1:0;
  activeCapId='yt:'+l+':'+(a?1:0);
  ensureCueHideStyle(true);
  if(alreadySame||!y)return;
  try{if(typeof y.loadModule==='function')y.loadModule('captions');}catch(e){}
  try{if(typeof y.toggleSubtitlesOn==='function')y.toggleSubtitlesOn();}catch(e){}
  var bOn=ytCcBtn();
  if(bOn&&bOn.getAttribute('aria-pressed')==='false'){try{bOn.click();}catch(e){}}
  applyYtTrackNow(y,l,a);
  setTimeout(function(){if(ytSyncOn&&ytSyncLang===l)applyYtTrackNow(ytp(),l,a);},300);
 }catch(e){}
}
function setCaption(id){
 try{
  if(fwd('setCaption',[id]))return;
  activeCapId=String(id||'');
  var v=cur();
  if(v&&v.textTracks){
   for(var i=0;i<v.textTracks.length;i++){
    try{v.textTracks[i].mode='disabled';}catch(e){}
   }
  }
  try{var jw=jwAny();if(jw&&jw.setCurrentCaptions)jw.setCurrentCaptions(0);}catch(e){}
  try{var hl=hlsAny();if(hl&&typeof hl.subtitleTrack==='number')hl.subtitleTrack=-1;}catch(e){}
  if(!activeCapId){
   syncYtCaption('',false);
   return;
  }
  ensureCueHideStyle(true);
  if(activeCapId.indexOf('yt:')===0){
   var ym=capMetaMap[activeCapId];
   if(ym&&ym.l)syncYtCaption(ym.l,!!ym.a);
  }else if(activeCapId.indexOf('dom:')===0||activeCapId.indexOf('tr:')===0||activeCapId.indexOf('vjs:')===0){
   var tr=capTrackRefs[activeCapId];
   if(!tr&&v&&v.textTracks&&activeCapId.indexOf('dom:')===0){
    tr=v.textTracks[parseInt(activeCapId.slice(4),10)];
   }
   if(tr){tr.mode='hidden';capTrackRefs[activeCapId]=tr;}
  }else if(activeCapId.indexOf('jw:')===0){
   var ji=parseInt(activeCapId.slice(3),10);
   var jw2=jwAny();if(jw2&&jw2.setCurrentCaptions)jw2.setCurrentCaptions(ji);
  }else if(activeCapId.indexOf('hls:')===0){
   var hi=parseInt(activeCapId.slice(4),10);
   var hl2=hlsAny();if(hl2&&typeof hl2.subtitleTrack==='number')hl2.subtitleTrack=hi;
   if(v&&v.textTracks){
    for(var k=0;k<v.textTracks.length;k++){
     var tk2=v.textTracks[k];
     if(tk2&&(tk2.kind==='subtitles'||tk2.kind==='captions'))tk2.mode='hidden';
    }
   }
  }
 }catch(e){}
}
function fetchCaption(reqId,url){
 try{
  if(fwd('fetchCaption',[reqId,url]))return;
  var id=String(reqId||''),u=String(url||'');
  function reply(txt){
   if(isTop){try{window.AurexMedia&&window.AurexMedia.subData&&window.AurexMedia.subData(id,String(txt||''));}catch(e){}}
   else{try{window.parent.postMessage({lq:1,t:'subdata',id:id,v:String(txt||'')},'*');}catch(e){}}
  }
  if(!u){reply('');return;}
  if(u.indexOf('/api/timedtext')>=0){
   var lm=u.match(/[?&]tlang=([^&]+)/)||u.match(/[?&]lang=([^&]+)/);
   var lang=lm?decodeURIComponent(lm[1]).toLowerCase():'';
   var isA=/[?&]kind=asr\b/i.test(u)?1:0;
   var ck=(lang.replace('_','-').split('-')[0]||'und')+'|'+isA;
   if(window.__axYtSubCache&&window.__axYtSubCache[ck]){reply(window.__axYtSubCache[ck]);return;}
   if(window.__axYtPot&&u.indexOf('pot=')<0){u+=(u.indexOf('?')>=0?'&':'?')+'pot='+window.__axYtPot;}
  }
  fetch(u,{credentials:'include'}).then(function(r){return r.ok?r.text():'';}).then(function(t){reply(t||'');}).catch(function(){
   fetch(u,{credentials:'omit'}).then(function(r2){return r2.ok?r2.text():'';}).then(function(t2){reply(t2||'');}).catch(function(){reply('');});
  });
 }catch(e){}
}
window.__lqPip={armTransition:armTransition,qualities:qualities,setQuality:setQuality,audioTracks:audioTracks,setAudioTrack:setAudioTrack,captions:captions,setCaption:setCaption,syncYtCaption:syncYtCaption,fetchCaption:fetchCaption,setSource:setSource,setPlay:setPlay,mute:mute,fit:fit,info:info,seekAbs:seekAbs,rate:rate,syncOut:syncOut,syncIn:syncIn,enter:enter,exit:exit,toggle:toggle,pause:pause,resume:resume,seek:seek,report:report,revive:revive,enterAudio:enterAudio,exitAudio:exitAudio,setAudioPlay:setAudioPlay,toggleAudio:toggleAudio,nextTrack:nextTrack,prevTrack:prevTrack,hasNextTrack:hasNextTrack,hasAudio:hasAudio,reportAudio:reportAudio};
report();
reportAudio();
})()"""
private val PIP_JS: String by lazy { buildString(85600) { append(PIP_JS_P1); append(PIP_JS_P2); append(PIP_JS_P3); append(PIP_JS_P4) } }

/** Keeps YouTube media playing when the page becomes hidden / browser enters PiP. */
private const val YT_BACKGROUND_JS = """(function(){
if(window.__lqBg)return;window.__lqBg=1;
function keep(){
  try{
    if(window.__aurexBgOff||window.__lqNoBg||window.__aurexExplicitUserPause)return;
    var v=document.querySelector('video.html5-main-video,video');
    if(!v)return;
    if(document.hidden&&v.paused){v.play().catch(function(){});}
    if(v.dataset.lqbg==='1'&&document.hidden){v.play().catch(function(){});}
  }catch(e){}
}
document.addEventListener('visibilitychange',function(){if(document.hidden){keep();setTimeout(keep,400);setTimeout(keep,1200);}},{passive:true});
var bgT=0;try{new MutationObserver(function(){if(!document.hidden||bgT)return;bgT=setTimeout(function(){bgT=0;keep();},600);}).observe(document.documentElement,{childList:true,subtree:true});}catch(e){}
})()"""

/**
 * Fix 3: Full YouTube visibility-spoofing + AurexMediaBridge video-state reporter.
 *
 * What this does:
 *  1. Overrides document.hidden / visibilityState so YouTube always sees the page as
 *     visible, preventing its "tab hidden → pause" logic from firing.
 *  2. Wraps Document.prototype.addEventListener and Window.prototype.addEventListener
 *     to silently swallow any handler registered for the blocked visibility / focus
 *     events AFTER this script runs.
 *  3. Adds capture-phase listeners to stopImmediatePropagation on those same events
 *     for handlers that were registered BEFORE this script (e.g. by the page itself).
 *  4. Runs setInterval every 4 s to keep window._lact fresh, preventing YouTube's
 *     idle-detection from showing the "Still watching?" popup.
 *  5. Uses a MutationObserver to attach play/pause/ended/loadedmetadata listeners to
 *     every <video> element in the page and reports the playing state back to Kotlin
 *     via AurexMediaBridge.onVideoStateChange(isPlaying, videoWidth, videoHeight).
 *
 * Injected on YouTube pages in onPageStarted (early, before page scripts run) AND
 * onPageFinished (re-applied in case the SPA re-mounts its player).
 */
private const val AUREX_YT_VISIBILITY_JS = """(function(){
if(window.__aurexVis)return;window.__aurexVis=1;
var origH=Object.getOwnPropertyDescriptor(Document.prototype,'hidden');
var origWH=Object.getOwnPropertyDescriptor(Document.prototype,'webkitHidden');
var origVS=Object.getOwnPropertyDescriptor(Document.prototype,'visibilityState');
var origWVS=Object.getOwnPropertyDescriptor(Document.prototype,'webkitVisibilityState');
try{
Object.defineProperty(Document.prototype,'hidden',
{get:function(){return window.__aurexBgOff?(origH&&origH.get?origH.get.call(this):false):false;},configurable:true,enumerable:true});
Object.defineProperty(Document.prototype,'webkitHidden',
{get:function(){return window.__aurexBgOff?(origWH&&origWH.get?origWH.get.call(this):false):false;},configurable:true,enumerable:true});
Object.defineProperty(Document.prototype,'visibilityState',
{get:function(){return window.__aurexBgOff?(origVS&&origVS.get?origVS.get.call(this):'visible'):'visible';},configurable:true,enumerable:true});
Object.defineProperty(Document.prototype,'webkitVisibilityState',
{get:function(){return window.__aurexBgOff?(origWVS&&origWVS.get?origWVS.get.call(this):'visible'):'visible';},configurable:true,enumerable:true});
}catch(e){}
var BLOCKED=['visibilitychange','webkitvisibilitychange','mozvisibilitychange','blur','pagehide'];
function wrapAddListener(proto){
var orig=proto.addEventListener;
if(!orig||orig.__aurexWrapped)return;
var wrapped=function(type,fn,opts){
if(!window.__aurexBgOff&&BLOCKED.indexOf(type)>=0)return;
return orig.call(this,type,fn,opts);
};
wrapped.__aurexWrapped=true;
proto.addEventListener=wrapped;
}
try{wrapAddListener(Document.prototype);}catch(e){}
try{wrapAddListener(Window.prototype);}catch(e){}
function captureBlock(e){
if(window.__aurexBgOff)return;
try{e.stopImmediatePropagation();e.preventDefault();}catch(ex){}
}
var origDA=EventTarget.prototype.addEventListener;
function addCapture(target,type){
try{origDA.call(target,type,captureBlock,{capture:true,passive:false});}catch(e){}
}
addCapture(document,'visibilitychange');
addCapture(document,'webkitvisibilitychange');
addCapture(document,'mozvisibilitychange');
addCapture(window,'blur');
addCapture(window,'pagehide');
setInterval(function(){try{window._lact=Date.now();}catch(e){}},15000);
function isDecoVideo(v){
try{
if(!v||v.tagName!=='VIDEO')return true;
var mp=document.getElementById('movie_player')||document.getElementById('shorts-player');
if(mp&&mp.contains&&mp.contains(v))return false;
var dur=v.duration;
if(isFinite(dur)&&dur>0&&dur<3.0)return true;
if(v.getAttribute('aria-hidden')==='true'||v.getAttribute('role')==='presentation')return true;
var src=(v.currentSrc||v.getAttribute('src')||'').toLowerCase();
if(src&&(src.indexOf('tenor.com')>=0||src.indexOf('giphy.com')>=0||src.indexOf('twimg.com/tweet_video')>=0||src.indexOf('.gif')>=0))return true;
var silent=!!(v.muted||v.volume<0.01);
if(v.loop&&!v.controls&&silent&&(isFinite(dur)&&dur>0&&dur<=15))return true;
if(v.autoplay&&silent&&!v.controls&&(v.loop||(isFinite(dur)&&dur>0&&dur<=12)))return true;
return false;
}catch(e){return false;}
}
function reportVideoState(video){
try{
if(!window.AurexMediaBridge)return;
if((location.hostname||'').toLowerCase()==='music.youtube.com')return;
if(video&&isDecoVideo(video))return;
var w=video?video.videoWidth:0;
var h=video?video.videoHeight:0;
if(w<=0||h<=0)return;
var playing=video&&!video.paused&&!video.ended&&video.readyState>2;
var aud=!!(video&&!video.muted&&video.volume>=0.01);
window.AurexMediaBridge.onVideoStateChange(!!playing,w,h,aud);
}catch(e){}
}
function attachVideoListeners(video){
if(!video||video.__aurexAttached)return;
video.__aurexAttached=true;
var onPlay=function(){setTimeout(function(){reportVideoState(video);},100);};
var onStop=function(){reportVideoState(video);};
['play','playing','loadedmetadata','volumechange'].forEach(function(ev){video.addEventListener(ev,onPlay,{passive:true});});
['pause','ended'].forEach(function(ev){video.addEventListener(ev,onStop,{passive:true});});
}
function scanVideos(){
try{var vs=document.getElementsByTagName('video');for(var i=0;i<vs.length;i++)attachVideoListeners(vs[i]);}catch(e){}
}
var vidScanT=0;
function schedScanVideos(){
if(vidScanT)return;
vidScanT=setTimeout(function(){vidScanT=0;scanVideos();},450);
}
scanVideos();
try{
new MutationObserver(function(ms){
for(var i=0;i<ms.length;i++){
var a=ms[i].addedNodes;
for(var j=0;a&&j<a.length;j++){
var n=a[j];
if(n&&n.nodeType===1&&(n.tagName==='VIDEO'||(n.getElementsByTagName&&n.getElementsByTagName('video').length))){
schedScanVideos();return;
}
}
}
}).observe(document.documentElement,{childList:true,subtree:true});
}catch(e){}
})()"""

// ── Browser state ────────────────────────────────────────────────────────────

class BrowserState(private val act: Activity) {
    private val prefs = act.getSharedPreferences("liquid", Context.MODE_PRIVATE)
    private val comp = act as? ComponentActivity

    val tabs = mutableStateListOf<Tab>()
    var current by mutableIntStateOf(0)
    private var nextTabId = 0

    // Advanced tab management & multitasking
    val tabGroups = mutableStateListOf<TabGroup>()
    private var nextGroupId = 1
    val recentlyClosed = mutableStateListOf<ClosedTab>()
    val savedSessions = mutableStateListOf<SavedSession>()
    /** 0 = Grid, 1 = Vertical List */
    var tabViewMode by mutableIntStateOf(prefs.getInt("tabViewMode", 0).coerceIn(0, 1))
    /** Place Tabs switcher header & newest tabs at the bottom for easy one-hand reach. */
    var tabsBottom by mutableStateOf(prefs.getBoolean("tabsBottom", false))
    /** Quick Tab Tray layout: false = Soul-style compact vertical list, true = horizontal cards. */
    var quickTabCards by mutableStateOf(prefs.getBoolean("quickTabCards", false))
    /** Prefer cached page when pressing Back so already-loaded pages don't reload unnecessarily. */
    var keepBackPageLoaded by mutableStateOf(true)
    /** Auto-close inactive normal tabs after N days (0 = Off, 1, 7, 30). */
    var autoCloseTabsDays by mutableIntStateOf(prefs.getInt("autoCloseTabsDays", 0))
    /** In-app split-screen secondary tab id (-1 = off). */
    var splitTabId by mutableIntStateOf(-1)
    var splitRatio by mutableFloatStateOf(prefs.getFloat("splitRatio", 0.5f).coerceIn(0.25f, 0.75f))
    var splitFocusSecondary by mutableStateOf(false)
    /** In-app floating Mini-PiP tab id (-1 = off): keeps ANY streaming video playing while browsing other websites/tabs. */
    var miniPipTabId by mutableIntStateOf(-1)
    /** True when user tapped Audio-Only inside in-app Mini-PiP (floating video hidden, audio keeps playing). */
    var miniPipAudioOnly by mutableStateOf(false)
    /** True when the active Mini-PiP tab has a real video (shows PiP restore button in Audio Pill); false for audio-only sites (Spotify, SoundCloud, etc.). */
    var miniPipHasVideo by mutableStateOf(true)
    /** Authoritative live play state for in-app Mini-PiP controls (0ms optimistic flip + locked reconcile). */
    var miniPipPlaying by mutableStateOf(true)
    /** True while Mini-PiP / Audio Pill is actively buffering or loading the next track/video (never shown as Paused). */
    var miniPipBuffering by mutableStateOf(false)
    /** Uptime-ms until which stale async WebView reports cannot overwrite an explicit Mini-PiP tap. */
    @Volatile var miniPipLockUntil: Long = 0L
    @Volatile private var miniPipSkipUntil: Long = 0L
    private var miniPipNextGen: Int = 0
    /** Whether the Mini-PiP streaming page offers a Next video button. */
    var miniPipHasNext by mutableStateOf(false)
    /** Remembered in-app PiP width as fraction of available width (0f = auto default compact size). */
    var miniPipWidthFrac by mutableFloatStateOf(prefs.getFloat("miniPipWidthFrac", 0f).coerceIn(0f, 1f))
    private var lastPruneMs = 0L
    private var sessionRestored = false

    val miniPipTab: Tab?
        get() {
            val id = miniPipTabId
            if (id < 0) return null
            return tabs.firstOrNull { it.id == id }
        }

    val splitSecondaryTab: Tab?
        get() {
            val id = splitTabId
            if (id < 0) return null
            val primary = tabs.getOrNull(current)
            return tabs.firstOrNull { it.id == id && it.id != primary?.id }
        }

    val splitActive: Boolean get() = splitSecondaryTab != null

    val focusedTab: Tab?
        get() = if (splitFocusSecondary) splitSecondaryTab ?: tabs.getOrNull(current) else tabs.getOrNull(current)

    internal val tts = PageTts(act.applicationContext)
    val downloads: DownloadManager =
        (act.application as? AurexApp)?.downloads ?: DownloadManager(act)

    /** Quality sheet shown while a download is being prepared (null = hidden). */
    var qualityPrompt by mutableStateOf<QualityPrompt?>(null)
    private var lastPrefetch = ""
    private val cacheFallbackTried = HashMap<Int, String>()
    private val lastProtectedUrl = HashMap<Int, String>()
    private var spareWebView: AurexWebView? = null
    private var webEngineWarmed = false
    private val sessionSaveRun = Runnable { saveSessionNow() }
    val blocker = AdBlocker.shared(act)

    /** Smart popup / redirect guard (PopupGuard.kt). Declared before the first tab is created. */
    val guard = PopupGuard()
    var smartGuard by mutableStateOf(true)   // always on: no user switch
    var redirectGuard by mutableStateOf(true) // always on: no user switch
    var guardStrict by mutableStateOf(false)  // removed: smart scoring replaces strict mode
    var popupsBlocked by mutableIntStateOf(prefs.getInt("pgPopups", 0))
    var redirectsBlocked by mutableIntStateOf(prefs.getInt("pgRedirects", 0))
    /** Sites (registrable domains) whose popups and redirects the user allows. */
    val trustedSites = mutableStateListOf<String>().apply {
        addAll(prefs.getStringSet("pgTrusted", emptySet()) ?: emptySet())
    }.also { guard.setUserTrusted(it) }

    /** Page host used for $third-party / $domain filter options (set at the main-frame request, so no stale value). */
    private val topHosts = java.util.concurrent.ConcurrentHashMap<Int, String>()

    private fun pageHostOf(tab: Tab): String {
        topHosts[tab.id]?.let { if (it.isNotEmpty()) return it }
        val u = runCatching { tab.url }.getOrNull().orEmpty()
        return runCatching { android.net.Uri.parse(u).host }.getOrNull().orEmpty().lowercase()
    }

    init {
        // The filter lists load / update in the background; tabs pick up the new cosmetic rules on their next page.
        blocker.onEngineReady = { tabs.forEach { t -> runCatching { installEarlyScript(t) } } }
        downloads.onNotice = { msg -> act.runOnUiThread { notify(msg) } }
    }

    /** What websites are told changed (website language, or the app language it follows): tabs get the new page script. */
    private val webLangHook: () -> Unit = {
        act.runOnUiThread { tabs.forEach { t -> runCatching { installEarlyScript(t) } } }
    }

    // Declared after webLangHook on purpose (a property read before its initializer would be null).
    init { AppLang.setWebListener(webLangHook) }

    /** Called when the activity goes away, so a later one is not talked to through this (dead) state. */
    fun release() {
        if (OnlineVideoPip.ownerState === this) {
            OnlineVideoPip.close(pauseVideo = true, dismissCard = false)
        }
        privacyStats.persist()
        if (act.isFinishing) clearDataOnExitIfEnabled()
        AppLang.clearWebListener(webLangHook)
        blocker.onEngineReady = null
        downloads.onNotice = null
        tts.release()
        shotSession?.cancel()
        screenshot = null
        linkMenu = null
        siteSecurityTab = null
        homeShortcutPrompt = null
        pendingPasswordSave = null
        autofillBanner = null
        quickVaultTabId = null
        securityWarning = null
        sitePermissionPrompt = null
        act.window?.decorView?.removeCallbacks(sessionSaveRun)
        saveSessionNow()
        spareWebView?.let { sw -> runCatching { sw.destroy() } }
        spareWebView = null
        lastProtectedUrl.clear()
        earlyHandles.values.forEach { runCatching { it.remove() } }
        earlyHandles.clear()
        earlyScriptSigs.clear()
        tabs.forEach { t ->
            (t.web as? AurexWebView)?.onBackdropDirty = null
        }
        if (live === this) live = null
    }

    // Privacy & Security
    val sitePrivacy = SitePrivacyStore(prefs)
    val privacyStats = PrivacyStats(prefs)
    var adblock by mutableStateOf(prefs.getBoolean("adblock", true))
    var popupBlock by mutableStateOf(prefs.getBoolean("popup", true))
    var httpsOnly by mutableStateOf(prefs.getBoolean("httpsOnly", false))
    var fingerprintShield by mutableStateOf(prefs.getBoolean("fpShield", true))
    var gpcEnabled by mutableStateOf(prefs.getBoolean("gpc", true))
    var dohMode by mutableIntStateOf(prefs.getInt("dohMode", 0).coerceIn(0, DOH_PROVIDERS.lastIndex))
    var dohCustomUrl by mutableStateOf(prefs.getString("dohCustom", "").orEmpty())
    var clearOnExitHistory by mutableStateOf(prefs.getBoolean("clrExitHist", false))
    var clearOnExitCookies by mutableStateOf(prefs.getBoolean("clrExitCook", false))
    var clearOnExitCache by mutableStateOf(prefs.getBoolean("clrExitCache", false))
    var permAutoResetDays by mutableIntStateOf(prefs.getInt("permResetDays", 30))
    var dnt by mutableStateOf(prefs.getBoolean("dnt", true))
    var blockAdult by mutableStateOf(prefs.getBoolean("blockAdult", false))
    var thirdPartyCookies by mutableStateOf(prefs.getBoolean("thirdParty", false))
    var blocked by mutableIntStateOf(prefs.getInt("blocked", 0))
    var adultBlocked by mutableIntStateOf(prefs.getInt("adultBlocked", 0))

    // One-session security warning bypasses (never persisted across restarts)
    private val httpsBypassHosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val badwareBypassHosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val sslBypassHosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val httpsTriedUpgrade = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Permanently on (the switch was removed): the adult filter always asks for the phone lock before it is turned off. */
    var adultLocked by mutableStateOf(true)
    /** Switching to a private tab asks for the phone lock (biometric, or PIN / pattern / password). Opt-in by default. */
    var incognitoLock by mutableStateOf(prefs.getBoolean("incognitoLock", false))
    /** True after the phone lock was passed for this private visit; cleared once the person is back on normal tabs. */
    var privateUnlocked by mutableStateOf(false)
    var wallpaperEditorOpen by mutableStateOf(false)
    private var privateAuthBusy = false
    /** Sites the person allowed after the filter blocked them by mistake (never sites on the adult list). */
    val adultAllowed = mutableStateListOf<String>().apply { addAll(prefs.getStringSet("adultAllowed", emptySet()).orEmpty()) }

    init {
        // Declared after blockAdult on purpose (a property read before its initializer would be null).
        AdultFilter.init(act)
        AdultFilter.setUserAllowed(adultAllowed.toSet())
        if (prefs.contains("adultPin")) prefs.edit().remove("adultPin").putBoolean("adultLock", adultLocked).apply()
        if (blockAdult) AdultFilter.loadBigList()
    }

    // Appearance / feel
    var accent by mutableIntStateOf(0xFF0A84FF.toInt()) // fixed Apple system blue
    var glass by mutableFloatStateOf(prefs.getFloat("glass", 0.86f))
    /** Daybreak dynamic background glow intensity (0f = Off / pure base, 1f = 100% maximum glow). */
    var bgGlow by mutableFloatStateOf(run {
        if (!prefs.getBoolean("mig_bgglow_100", false)) {
            val cur = prefs.getFloat("bgGlow", 1.0f)
            val next = if (kotlin.math.abs(cur - 0.75f) < 0.01f) 1.0f else cur.coerceIn(0f, 1f)
            prefs.edit().putBoolean("mig_bgglow_100", true).putFloat("bgGlow", next).apply()
            next
        } else prefs.getFloat("bgGlow", 1.0f).coerceIn(0f, 1f)
    })
    var haptics by mutableStateOf(prefs.getBoolean("haptics", true))
    /** 0 = Off, 1 = Light, 2 = Medium, 3 = Strong. */
    var hapticLevel by mutableIntStateOf(
        prefs.getInt("hapticLevel", if (prefs.getBoolean("haptics", true)) 3 else 0).coerceIn(0, 3)
            .also { Haptics.applyIntensity(it) }
    )
    /** Lighter blur and reduced animations for accessibility and battery life. */
    var reducedMotion by mutableStateOf(
        prefs.getBoolean("reducedMotion", false).also { PerfTier.applyReducedMotion(it) }
    )
    /** Incremented by hardware keyboard Ctrl+F shortcut to open the in-page Find bar. */
    var findTriggerTick by mutableIntStateOf(0)
    var dynamicIsland by mutableStateOf(prefs.getBoolean("dynamicIsland", true).also { NotifIsland.enabled = it })
    var glow by mutableStateOf(prefs.getBoolean("glow", true))
    /** Toolbar position: false = Bottom (default), true = Top. */
    var barTop by mutableStateOf(prefs.getBoolean("barTop", false))
    /** Default ON: Liquid Glass toolbar floats over website content and auto-hides smoothly on scroll. */
    var overlayToolbar by mutableStateOf(prefs.getBoolean("overlayToolbar", true))
    /** Allow opening supported app links (UPI, WhatsApp, Telegram, Play Store, Maps, Zoom, etc.) in external apps. */
    var openInApps by mutableStateOf(prefs.getBoolean("openInApps", true))
    /** Skip background prefetches on metered/slow mobile data and fall back to cached pages when offline. */
    var networkAware by mutableStateOf(true)
    var autoHide by mutableStateOf(prefs.getBoolean("autoHide", true))
    var barVisible by mutableStateOf(true)
    var toolbarLocked by mutableStateOf(false)
    var themeMode by mutableIntStateOf(prefs.getInt("themeMode", ThemeModes.AUTO).coerceIn(ThemeModes.AUTO, ThemeModes.DARK))
    var darkWeb by mutableIntStateOf(run {
        val raw = prefs.getInt("darkWeb", DarkWebModes.ON)
        if (raw == DarkWebModes.OFF) DarkWebModes.OFF else DarkWebModes.ON
    })
    /** Sites where the user switched dark mode off while global Dark websites is ON. Host without "www.". */
    var darkOffHosts by mutableStateOf(prefs.getStringSet("darkOffHosts", emptySet()).orEmpty().toSet())
    /** Sites where the user switched dark mode on while global Dark websites is OFF. Host without "www.". */
    var darkOnHosts by mutableStateOf(prefs.getStringSet("darkOnHosts", emptySet()).orEmpty().toSet())
    var textZoom by mutableIntStateOf(prefs.getInt("textZoom", 100))
    var backgroundPlay by mutableStateOf(prefs.getBoolean("backgroundPlay", true))
    var autoPip by mutableStateOf(prefs.getBoolean("autoPip", true))
    /** Auto PiP (both System PiP & In-App Mini-PiP) is only meaningful while Background playback is enabled. */
    val effectiveAutoPip: Boolean get() = backgroundPlay && autoPip
    /** Auto-skip YouTube sponsors, intros, outros & self-promos via SponsorBlock (SHA-256 prefix API). */
    var sponsorBlock by mutableStateOf(SponsorBlock.isEnabled(act))
        private set
    /** Automatically enter landscape orientation for wide fullscreen videos. */
    var autoLandscape by mutableStateOf(prefs.getBoolean("autoLandscape", true))
    /** Global preferred video resolution height (0 = Auto, 2160/1440/1080/720/480/360). */
    var defaultVideoQuality by mutableIntStateOf(SiteQualityPrefs.defaultQuality(act))
    /** Increments whenever per-website video resolution preferences change. */
    var siteQualityVersion by mutableIntStateOf(0)
    var mediaFab by mutableStateOf(prefs.getBoolean("mediaFab", true))
    /** Saves non-private online streamed videos to Aurex Player Continue Watching for 7 days. */
    var saveOnlineVideoHistory by mutableStateOf(MediaHubStore.saveOnlineVideoHistoryEnabled(act))
    /** Master switch of the video downloader. Off = engine not loaded, no video scanning, no download buttons. */
    var videoDownload by mutableStateOf(prefs.getBoolean("videoDl", true))
        private set
    /** The download button inside the floating media button (independent of the play / PiP buttons). */
    /** The floating download button is always available (its switch was removed); it still needs "Video download". */
    var downloadFab by mutableStateOf(true)
    /** Detection of videos on pages: needs the built-in player AND the video downloader. */
    private val mediaDetect: Boolean get() = mediaPlayerEnabled && videoDownload
    /** Document-start scripts per tab; declared before init so restored tabs can use it. */
    private val earlyHandles = HashMap<Int, ScriptHandler>()
    private val earlyScriptSigs = HashMap<Int, String>()
    var pipMode by mutableStateOf(false)

    /** True from the first moment the system starts the app -> PiP animation; hides the player controls early. */
    var pipEntering by mutableStateOf(false)
    /** Solid black veil held in MainActivity while handing off System PiP directly into PlayerActivity (zero browser flash). */
    var playerHandoffBlackout by mutableStateOf(false)
    /** In-app player mode: the page's own video is full-window with native controls on top (see InlinePlayer.kt). */
    var inlinePlayer by mutableStateOf(false)
    /** True once the page video is mounted & visible inside InlinePlayer (false briefly while a closed Continue Watching tab loads). */
    var inlineVideoReady by mutableStateOf(true)
    var inlinePipExpandSettling by mutableStateOf(false)
    /** True when InlinePlayer was launched from Aurex Player Continue Watching -> Back/X returns straight to Aurex Player! */
    var inlineReturnToHub by mutableStateOf(false)
    /** Tab ID the user was viewing in Aurex Browser before Aurex Player or System PiP borrowed the foreground tab. */
    var browserReturnTabId: Int = -1
    /** True when an Internal Mini-PiP tab was promoted to `current` solely to host Android System PiP. */
    var promotedFromMiniPip: Boolean = false
    /** Opened from the page's fullscreen button on a landscape video: rotate to landscape once. */
    var inlineWantLandscape = false
    var inlineWantPortrait = false
    /** Live SponsorBlock skip event routed to InlinePlayer HUD toast & Undo pill. */
    var inlineSkipEvent by mutableStateOf<InlineSkipEvent?>(null)
    private var resumeWatchGen: Long = 0L
    /** Browser chrome (bars, FAB) is hidden in the PiP window and in the in-app player. */
    val bare: Boolean get() = pipMode || inlinePlayer

    /**
     * "Open in player": the SAME <video> the page is playing becomes the player (no second decoder, no reload,
     * no resolve, no buffer: nothing can pause). Falls back to the separate engine only when the page has no video.
     */
    /**
     * Opens [videoPageUrl] in a normal tab (reusing an existing tab if already open) and automatically seeks + plays
     * the page's `<video>` right at [startMs] so Continue Watching NEVER hits a dead end even on Cloudflare/embed sites!
     */
    /**
     * Replays [videoPageUrl] inside its exact real WebView browser environment (cookies, site player,
     * Desktop/Mobile UA, YouTube PO token, HLS.js / cross-origin iframe embed player, speed, saved timestamp)
     * with ZERO blocking splash screen:
     *  - Already open in a tab -> 0ms reuse, instant seek + play + silky spring morph into InlinePlayer!
     *  - Closed tab -> loads live at maximum speed (DNS pre-warm + cached assets + `preload=auto`) and morphs
     *    seamlessly into InlinePlayer the exact millisecond the video frame starts playing (top frame or iframe)!
     */
    fun openAndResumeVideoInBrowser(
        videoPageUrl: String,
        startMs: Long,
        desktopMode: Boolean? = null,
        playbackRate: Float = 1f,
        autoFullscreen: Boolean = true,
        returnToHub: Boolean = false,
        preferLandscape: Boolean? = null
    ) {
        openPanelRequest = null
        closePanelsTick++
        val gen = ++resumeWatchGen
        val expiresAt = android.os.SystemClock.uptimeMillis() + 30_000L
        val targetNorm = videoPageUrl.substringBefore('#').trimEnd('/')
        val targetYtId = YtThumb.idOf(videoPageUrl)
        val prevBrowserTab = tabs.getOrNull(current)
        if (returnToHub) {
            // Preserve the user's real Aurex Browser tab so tapping Aurex Browser later restores it with Internal Mini-PiP!
            if (prevBrowserTab != null && !(inlinePlayer && inlineReturnToHub) && !promotedFromMiniPip) {
                browserReturnTabId = prevBrowserTab.id
            } else if (browserReturnTabId < 0 && prevBrowserTab != null) {
                browserReturnTabId = prevBrowserTab.id
            }
            promotedFromMiniPip = false
        } else {
            browserReturnTabId = -1
            promotedFromMiniPip = false
        }
        // Fast YouTube timestamp pre-seek: appending `&t=<sec>s` on cold loads makes YouTube stream
        // directly from the saved second on chunk 0 instead of buffering 0:00 and re-buffering a seek!
        val coldLoadUrl = if (targetYtId != null && startMs >= 2_000L) {
            runCatching {
                val u = android.net.Uri.parse(videoPageUrl)
                val b = u.buildUpon().clearQuery()
                for (q in u.queryParameterNames) {
                    if (!q.equals("t", ignoreCase = true) && !q.equals("start", ignoreCase = true)) {
                        u.getQueryParameters(q).forEach { v -> b.appendQueryParameter(q, v) }
                    }
                }
                b.appendQueryParameter("t", "${startMs / 1000L}s")
                b.build().toString()
            }.getOrDefault(videoPageUrl)
        } else videoPageUrl

        val existing = tabs.firstOrNull { t ->
            !t.incognito && (
                t.url.substringBefore('#').trimEnd('/') == targetNorm ||
                    (targetYtId != null && YtThumb.idOf(t.url) == targetYtId)
                )
        }
        val liveWebUrl = existing?.web?.let { w -> runCatching { w.url }.getOrNull() }.orEmpty()
        val existingLive = existing != null &&
            existing.web != null &&
            existing.pendingUrl == null &&
            existing.error == null &&
            sameVideoOrPage(liveWebUrl, videoPageUrl)
        // Arm the dark player veil BEFORE switching tabs so selectTab() NEVER calls __lqPip.exit()
        // and MainScreen NEVER renders a single frame of Browser chrome/webpage!
        if (autoFullscreen) {
            val knownW = if (existingLive) existing.videoWidth else 0
            val knownH = if (existingLive) existing.videoHeight else 0
            inlineWantLandscape = when {
                knownW > 0 && knownH > 0 -> autoLandscape && knownW >= knownH
                preferLandscape != null -> autoLandscape && preferLandscape
                else -> false
            }
            inlineWantPortrait = when {
                knownW > 0 && knownH > 0 -> knownH > knownW
                preferLandscape == false -> true
                else -> false
            }
            inlineReturnToHub = returnToHub
            inlineVideoReady = false
            inlinePlayer = true
        } else if (inlinePlayer) {
            exitInlinePlayer(allowReturnToHub = false)
        }

        val targetTab = if (existing != null) {
            if (prevBrowserTab != null && prevBrowserTab.id != existing.id) {
                if (prevBrowserTab.hasVideo && !prevBrowserTab.incognito) snapshotInlineBrowserWatch(prevBrowserTab)
                pauseTabMedia(prevBrowserTab)
            }
            selectTab(existing)
            if (!existingLive) {
                existing.pendingResumeDesktop = desktopMode
                existing.pendingResumeVideoMs = startMs.coerceAtLeast(0L)
                existing.pendingResumeSpeed = playbackRate.coerceIn(0.5f, 3.0f)
                existing.pendingResumeFullscreen = autoFullscreen
                existing.pendingResumeGen = gen
                existing.pendingResumeUntilMs = expiresAt
                load(existing, coldLoadUrl)
            }
            existing
        } else {
            val onlyHome = !returnToHub && tabs.size == 1 && tabs[0].isHome && !tabs[0].incognito
            if (onlyHome) {
                tabs[0].pendingResumeDesktop = desktopMode
                tabs[0].pendingResumeVideoMs = startMs.coerceAtLeast(0L)
                tabs[0].pendingResumeSpeed = playbackRate.coerceIn(0.5f, 3.0f)
                tabs[0].pendingResumeFullscreen = autoFullscreen
                tabs[0].pendingResumeGen = gen
                tabs[0].pendingResumeUntilMs = expiresAt
                load(tabs[0], coldLoadUrl)
                tabs[0]
            } else {
                val nt = newTab("", incognito = false, defer = false, select = true)
                nt.pendingResumeDesktop = desktopMode
                nt.pendingResumeVideoMs = startMs.coerceAtLeast(0L)
                nt.pendingResumeSpeed = playbackRate.coerceIn(0.5f, 3.0f)
                nt.pendingResumeFullscreen = autoFullscreen
                nt.pendingResumeGen = gen
                nt.pendingResumeUntilMs = expiresAt
                load(nt, coldLoadUrl)
                nt
            }
        }

        targetTab.pendingResumeVideoMs = startMs.coerceAtLeast(0L)
        targetTab.pendingResumeSpeed = playbackRate.coerceIn(0.5f, 3.0f)
        targetTab.pendingResumeFullscreen = autoFullscreen
        targetTab.pendingResumeGen = gen
        targetTab.pendingResumeUntilMs = expiresAt
        claimMediaFocus(targetTab)
        allowMediaResume()

        val w = wakeWeb(targetTab)
        runCatching {
            w.settings.mediaPlaybackRequiresUserGesture = false
            (w as? AurexWebView)?.armBackgroundTransition(4_500L, forcePlaying = true)
            w.onResume()
            w.resumeTimers()
        }

        if (autoFullscreen) {
            if (existingLive) {
                runCatching {
                    w.evaluateJavascript(
                        "(function(){try{var p=window.__lqPip;var ok=!!(p&&p.enter&&p.enter(true));if(ok&&p.revive)p.revive(false);return ok;}catch(e){return false;}})()"
                    ) { res ->
                        if (res == "true" && targetTab.pendingResumeGen == gen) {
                            val revealDelay = if (pipMode || pipEntering) 160L else 0L
                            act.window.decorView.postDelayed({
                                if (targetTab.pendingResumeGen == gen && inlinePlayer) {
                                    inlineVideoReady = true
                                    (w as? AurexWebView)?.reattachVideoSurface(forceVisibilityBounce = true)
                                }
                            }, revealDelay)
                        }
                    }
                }
                act.window.decorView.postDelayed({
                    if (targetTab.pendingResumeGen == gen && !inlineVideoReady && (targetTab.videoPlaying || targetTab.videoPaused)) {
                        inlineVideoReady = true
                    }
                }, 1_400L)
            } else {
                // NEVER dump the user into the browser on slow loads: keep trying to isolate & play inside InlinePlayer.
                // (Only genuine Cloudflare/CAPTCHA challenges trigger `resumeChallenge` to open the page, and the player
                // loading screen offers a manual "Open website" button after 10s if a site requires a custom server click.)
                act.window.decorView.postDelayed({
                    if (targetTab.pendingResumeGen == gen && !inlineVideoReady && inlinePlayer) {
                        if (targetTab.videoPlaying || targetTab.videoPaused || targetTab.videoActive) {
                            runCatching {
                                w.evaluateJavascript(
                                    "(function(){try{var p=window.__lqPip;return !!(p&&p.enter&&p.enter(true));}catch(e){return false;}})()"
                                ) { r ->
                                    if (r == "true" && targetTab.pendingResumeGen == gen) inlineVideoReady = true
                                }
                            }
                        } else if (targetTab.pendingResumeVideoMs >= 0L) {
                            injectPendingResumeVideo(targetTab)
                        }
                    }
                }, 4_500L)
            }
        } else {
            inlineReturnToHub = false
        }

        if (existingLive) {
            injectPendingResumeVideo(targetTab)
        }
    }

    private fun injectPendingResumeVideo(tab: Tab) {
        val ms = tab.pendingResumeVideoMs
        if (ms < 0L) return
        val upNow = android.os.SystemClock.uptimeMillis()
        if (tab.pendingResumeUntilMs > 0L && upNow > tab.pendingResumeUntilMs) {
            tab.pendingResumeVideoMs = -1L
            return
        }
        val w = tab.web ?: return
        val wantFull = tab.pendingResumeFullscreen
        val spd = tab.pendingResumeSpeed.coerceIn(0.5f, 3.0f)
        val gen = tab.pendingResumeGen
        runCatching { w.settings.mediaPlaybackRequiresUserGesture = false }
        val secStr = String.format(Locale.US, "%.2f", ms / 1000.0)
        val spdStr = String.format(Locale.US, "%.2f", spd)
        val js = """(function(){
            try{
                if(window.__axResumeGen===$gen)return;
                window.__axResumeGen=$gen;
                window.__axResumeEntered=false;
                var target=$secStr,spd=$spdStr,wantFull=${if (wantFull) "true" else "false"};
                var tries=0,seeked=false,seekTries=0,isolated=false,challengeSent=false,mo=null;
                function isYtAdNow(){
                    try{
                        var mp=document.getElementById('movie_player')||document.getElementById('shorts-player')||document.querySelector('.html5-video-player');
                        if(!mp)return false;
                        if(mp.classList&&(mp.classList.contains('ad-showing')||mp.classList.contains('ad-interrupting')))return true;
                        if(mp.querySelector&&mp.querySelector('.ytp-ad-player-overlay,.ytp-ad-player-overlay-layout,.ytp-ad-preview-container'))return true;
                    }catch(e){}
                    return false;
                }
                function frameCountOf(v){
                    try{var q=v&&v.getVideoPlaybackQuality&&v.getVideoPlaybackQuality();return q?(q.totalVideoFrames|0):-1;}catch(e){return -1;}
                }
                function stopMo(){if(mo){try{mo.disconnect();}catch(e){}mo=null;}}
                function hasHumanChallenge(){
                    try{
                        if(document.querySelector('#challenge-running,#cf-challenge-running,.cf-browser-verification,iframe[src*="challenges.cloudflare.com"],iframe[src*="hcaptcha.com/captcha"],iframe[src*="google.com/recaptcha"]')){
                            var hasVid=!!document.querySelector('video');
                            if(!hasVid)return true;
                        }
                    }catch(e){}
                    return false;
                }
                function broadcastIframes(){
                    var ifs=document.getElementsByTagName('iframe');
                    for(var k=0;k<ifs.length;k++){
                        try{
                            var fr=ifs[k];
                            if(!fr.__axTopIfHook){
                                fr.__axTopIfHook=$gen;
                                fr.addEventListener('load',function(){
                                    try{this.contentWindow.postMessage({lq:1,t:'resume',sec:target,spd:spd,gen:$gen},'*');}catch(el){}
                                },{passive:true});
                            }
                            fr.contentWindow.postMessage({lq:1,t:'resume',sec:target,spd:spd,gen:$gen},'*');
                        }catch(e){}
                    }
                }
                function clickLazyPlay(){
                    try{if(typeof window.jwplayer==='function'){var j=window.jwplayer();if(j&&j.play){j.play(true);return;}}}catch(e){}
                    try{if(window.videojs&&window.videojs.getAllPlayers){var vp=window.videojs.getAllPlayers();if(vp&&vp[0]&&vp[0].play){vp[0].play();return;}}}catch(e){}
                    var sels=[
                        '.vjs-big-play-button','.vjs-poster','.jw-icon-display','.jw-display-icon-container','.jw-preview',
                        '.plyr__control--overlaid','[data-plyr="play"]','.plyr__poster','.art-state','.dplayer-play-icon','.fp-play','.player-poster',
                        'button.ytp-large-play-button','.ytm-play-button','.player-controls-middle-core-buttons button','.play-overlay','.play_btn',
                        '[class*="play-btn" i]','[class*="playBtn" i]','[class*="play-button" i]',
                        'button[aria-label*="Play" i]','[role="button"][aria-label*="Play" i]'
                    ];
                    for(var i=0;i<sels.length;i++){
                        var el=document.querySelector(sels[i]);
                        if(el){
                            var r=el.getBoundingClientRect();
                            if(r.width>=18&&r.height>=18&&r.top>=-20&&r.bottom<=window.innerHeight+40){
                                try{el.click();}catch(e){}
                                return;
                            }
                        }
                    }
                }
                function tryUnmute(v){
                    try{if(v&&v.muted){v.muted=false;if(v.volume===0)v.volume=1;}}catch(e){}
                    try{
                        var ub=document.querySelector('.ytp-unmute,.ytm-unmute-button,button[aria-label*="Unmute" i]');
                        if(ub&&ub.offsetWidth>0)ub.click();
                    }catch(e){}
                }
                function finishEnter(){
                    if(window.__axResumeEntered)return;
                    window.__axResumeEntered=true;
                    stopMo();
                    if(wantFull){
                        var p=window.__lqPip;
                        var ok=false;
                        try{if(p&&p.enter)ok=!!p.enter(true);}catch(e){}
                        var notifyReady=function(){
                            try{if(window.AurexMedia&&window.AurexMedia.resumeReady)window.AurexMedia.resumeReady(ok,$gen);}catch(e){}
                        };
                        try{requestAnimationFrame(function(){requestAnimationFrame(notifyReady);});}catch(e){setTimeout(notifyReady,32);}
                    }
                }
                function pickTopVideo(){
                    var mp=document.getElementById('movie_player');
                    if(mp&&mp.querySelector){var mv=mp.querySelector('video');if(mv)return mv;}
                    var v=document.querySelector('video.html5-main-video,video[src],video source');
                    if(v&&v.tagName==='SOURCE')v=v.parentElement;
                    if(v&&v.tagName==='VIDEO')return v;
                    var vs=document.getElementsByTagName('video');
                    var best=null,bestA=-1;
                    for(var i=0;i<vs.length;i++){
                        var c=vs[i],r=c.getBoundingClientRect(),a=r.width*r.height+(c.currentSrc||c.src?50000:0);
                        if(a>bestA){bestA=a;best=c;}
                    }
                    return best;
                }
                function driveVideo(v){
                    if(!v)return false;
                    try{if(v.preload==='none'||v.preload==='metadata')v.preload='auto';}catch(e){}
                    if(v.readyState<1&&!(v.currentSrc||v.src))return false;
                    var p=window.__lqPip;
                    if(isYtAdNow()){
                        try{if(window.__lqYtAd&&window.__lqYtAd.cheap)window.__lqYtAd.cheap();}catch(ea){}
                        return false;
                    }
                    tryUnmute(v);
                    if(v.readyState>=1&&v.videoWidth>0&&!seeked&&target>1.5){
                        var ct=v.currentTime||0;
                        if(Math.abs(ct-target)<6.0){
                            seeked=true;
                        }else if(seekTries<8){
                            seekTries++;
                            try{if(p&&p.seekAbs)p.seekAbs(target);else v.currentTime=target;}catch(e){}
                        }else{
                            seeked=true;
                        }
                    }
                    if(spd!==1){
                        try{if(p&&p.rate)p.rate(spd);else v.playbackRate=spd;}catch(e){}
                    }
                    try{if(p&&p.setPlay)p.setPlay(true);else if(v.paused){var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});}}catch(e){}
                    if(wantFull&&!isolated&&p&&p.enter&&v.readyState>=1&&v.videoWidth>0){
                        try{if(p.enter(true))isolated=true;}catch(e){}
                    }
                    var hasDims=v.videoWidth>0&&v.videoHeight>0;
                    var fc=frameCountOf(v);
                    var hasFrame=hasDims&&(fc>0||v.readyState>=3);
                    var playingNow=!v.paused&&!v.ended&&v.readyState>=2&&hasFrame;
                    var nearTarget=(target<=2.0)||(Math.abs((v.currentTime||0)-target)<10.0)||tries>=30;
                    if(playingNow&&nearTarget){
                        finishEnter();
                        return true;
                    }
                    return false;
                }
                function run(){
                    if(window.__axResumeGen!==$gen||window.__axResumeEntered){stopMo();return;}
                    tries++;
                    if(tries>=5&&!challengeSent&&hasHumanChallenge()){
                        challengeSent=true;stopMo();
                        try{if(window.AurexMedia&&window.AurexMedia.resumeChallenge)window.AurexMedia.resumeChallenge($gen);}catch(ec){}
                        return;
                    }
                    var p=window.__lqPip;
                    var mp=document.getElementById('movie_player');
                    var v=pickTopVideo();
                    if(isYtAdNow()){
                        try{if(window.__lqYtAd&&window.__lqYtAd.cheap)window.__lqYtAd.cheap();}catch(ea){}
                        if(tries<150)setTimeout(run,90);else stopMo();
                        return;
                    }
                    if(mp&&typeof mp.playVideo==='function'){
                        try{if(typeof mp.unMute==='function')mp.unMute();}catch(e){}
                        if(!seeked&&target>1.5&&v&&v.readyState>=1&&v.videoWidth>0&&typeof mp.seekTo==='function'){
                            var curMpT=0;try{curMpT=(mp.getCurrentTime&&mp.getCurrentTime())||(v&&v.currentTime)||0;}catch(e){}
                            if(Math.abs(curMpT-target)<6.0){
                                seeked=true;
                            }else if(seekTries<8){
                                seekTries++;
                                try{mp.seekTo(target,true);}catch(e){}
                            }else{
                                seeked=true;
                            }
                        }
                        if(spd!==1&&typeof mp.setPlaybackRate==='function'){
                            try{mp.setPlaybackRate(spd);}catch(e){}
                        }
                        try{mp.playVideo();}catch(e){}
                    }
                    if(v){
                        if(!v.__axTopResHook){
                            v.__axTopResHook=$gen;
                            var onEv=function(){if(window.__axResumeGen===$gen&&!window.__axResumeEntered)driveVideo(v);};
                            v.addEventListener('loadedmetadata',onEv,{passive:true});
                            v.addEventListener('canplay',onEv,{passive:true});
                            v.addEventListener('playing',onEv,{passive:true});
                        }
                        if(driveVideo(v))return;
                    }
                    if(tries===1||tries%4===0){
                        broadcastIframes();
                    }
                    if(tries===2||tries%5===0){
                        clickLazyPlay();
                    }
                    if(p&&p.info){
                        try{
                            var rawI=p.info();
                            if(rawI){
                                var info=JSON.parse(rawI);
                                if(info&&info.ad!==1&&info.w>0&&info.h>0&&(info.vf>0||info.rs>=3)&&(info.p===1||(info.d>0&&info.t>0))){
                                    var nearI=(target<=2.0)||(Math.abs((info.t||0)-target)<10.0)||tries>=30;
                                    if(!seeked&&target>1.5&&!nearI&&seekTries<8&&p.seekAbs){seekTries++;p.seekAbs(target);}
                                    if(spd!==1&&p.rate)p.rate(spd);
                                    if(p.setPlay)p.setPlay(true);
                                    if(info.p===1&&nearI){finishEnter();return;}
                                }
                            }
                        }catch(e){}
                    }
                    if(tries<130)setTimeout(run,tries<14?65:165);else stopMo();
                }
                try{
                    if(document.documentElement){
                        mo=new MutationObserver(function(){
                            if(window.__axResumeGen!==$gen||window.__axResumeEntered){stopMo();return;}
                            var vm=pickTopVideo();
                            if(vm)driveVideo(vm);
                            broadcastIframes();
                        });
                        mo.observe(document.documentElement,{childList:true,subtree:true});
                    }
                }catch(em){}
                run();
            }catch(e){}
        })()""".trimIndent()
        runCatching { w.evaluateJavascript(js, null) }
    }

    /**
     * Unified Online Watch History saver (normal tabs only):
     * Simple rule — if the player detected a real video on [tab], save it reliably!
     * Uses exact JS playback time/duration when available, and falls back to the tab's detected metadata
     * for cross-origin iframe players where `__lqPip.info()` is unavailable.
     */
    /** Clears transient video/media state immediately before starting a new top-level navigation in [tab]. */
    private fun resetTabMediaForNavigation(tab: Tab) {
        tab.navGen++
        tab.videoActive = false
        tab.videoPlaying = false
        tab.videoPaused = false
        tab.videoAudible = false
        tab.videoDurationSec = 0
        tab.videoWidth = 0
        tab.videoHeight = 0
        tab.videoPlayingStableSince = 0L
        tab.videoStoppedAt = 0L
        tab.audioPlaying = false
        tab.audioPaused = false
        tab.audioDurationSec = 0
        tab.audioPlayingStableSince = 0L
        tab.audioStoppedAt = 0L
        tab.activeMedia = null
        (tab.web as? AurexWebView)?.resetMediaState()
    }

    fun snapshotInlineBrowserWatch(tab: Tab?, fromPlayerOpen: Boolean = false) {
        if (tab == null || tab.incognito || !saveOnlineVideoHistory) return
        if (!fromPlayerOpen && !tab.hasVideo) return
        val w = tab.web ?: return
        val snapGen = tab.navGen
        val curUrl = tab.url
        val snapTitle = tab.title
        // Never snapshot mid-navigation while tab.url has already switched away from WebView's live document!
        val liveWebUrl = runCatching { w.url }.getOrNull().orEmpty()
        if (!liveWebUrl.startsWith("http://", true) && !liveWebUrl.startsWith("https://", true)) return
        if (!sameVideoOrPage(liveWebUrl, curUrl) && !hostOf(liveWebUrl).equals(hostOf(curUrl), ignoreCase = true)) return
        if (!MediaHubStore.isAllowedVideoPage(curUrl, null, snapTitle)) return
        if (!MediaHubStore.isAllowedVideoPage(liveWebUrl, null, snapTitle)) return
        val bestStream = tab.hlsMasterUrls.lastOrNull() ?: playableMedia(tab)
        val streamRef = bestStream?.let { tab.mediaRef[it] } ?: curUrl
        val isHls = bestStream != null && (bestStream in tab.hlsUrls || bestStream in tab.hlsMasterUrls || mediaKind(bestStream) == "HLS")
        val appCtx = act.applicationContext

        fun commitHistory(effectivePage: String, posMs: Long, durMs: Long, vw: Int, vh: Int, rate: Float) {
            if (tab.incognito || tab.navGen != snapGen) return
            VideoPage.resolve(tab) { resolvedUrl, resolvedTitle ->
                if (tab.incognito || tab.navGen != snapGen) return@resolve
                val nowLiveW = runCatching { w.url }.getOrNull().orEmpty()
                if (nowLiveW.isNotEmpty() && !sameVideoOrPage(nowLiveW, curUrl) && !hostOf(nowLiveW).equals(hostOf(curUrl), ignoreCase = true)) return@resolve
                if (tab.url != curUrl && !sameVideoOrPage(tab.url, curUrl) && !hostOf(tab.url).equals(hostOf(curUrl), ignoreCase = true)) return@resolve
                val u = resolvedUrl.ifBlank { effectivePage }
                if (!sameVideoOrPage(u, effectivePage) && !hostOf(u).equals(hostOf(effectivePage), ignoreCase = true) && !YtDlpEngine.isYoutubeUrl(u)) return@resolve
                val finalTitle = resolvedTitle.ifBlank { snapTitle }
                if (!MediaHubStore.isAllowedVideoPage(u, bestStream, finalTitle)) return@resolve
                MediaHubStore.recordOnlineWatch(
                    ctx = appCtx,
                    pageUrl = u,
                    streamUrl = bestStream,
                    title = finalTitle,
                    positionMs = posMs,
                    durationMs = durMs,
                    referer = streamRef,
                    isPrivate = tab.incognito,
                    isHls = isHls,
                    desktopMode = tab.loadedDesktop ?: desktopOnFor(u, tab),
                    playbackRate = rate.coerceIn(0.5f, 3.0f),
                    videoWidth = vw,
                    videoHeight = vh,
                    trustedByPlayer = true
                )
            }
        }

        runCatching {
            w.evaluateJavascript("(function(){try{return window.__lqPip?window.__lqPip.info():'';}catch(e){return '';}})()") { raw ->
                if (tab.navGen != snapGen) return@evaluateJavascript
                val nowLiveW = runCatching { w.url }.getOrNull().orEmpty()
                if (nowLiveW.isNotEmpty() && !sameVideoOrPage(nowLiveW, curUrl) && !hostOf(nowLiveW).equals(hostOf(curUrl), ignoreCase = true)) return@evaluateJavascript
                val txt = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
                val o = runCatching { JSONObject(txt) }.getOrNull()
                if (o == null) {
                    // Cross-origin iframe fallback ONLY when tab is still on the exact same page with verified video dims!
                    if (fromPlayerOpen || (tab.videoPlaying && tab.videoWidth >= 200 && tab.videoHeight >= 140)) {
                        val fbDur = (tab.videoDurationSec.coerceAtLeast(0) * 1000L)
                        commitHistory(curUrl, 0L, fbDur, tab.videoWidth, tab.videoHeight, 1f)
                    }
                    return@evaluateJavascript
                }
                if (o.optInt("ad", 0) == 1) return@evaluateJavascript
                val infoUrl = o.optString("u").trim()
                // Strict top-frame URL verification: info() ALWAYS stamps location.href -> zero cross-page contamination!
                if (infoUrl.isEmpty()) return@evaluateJavascript
                val sameHostOrPage = sameVideoOrPage(infoUrl, curUrl) ||
                    hostOf(infoUrl).equals(hostOf(curUrl), ignoreCase = true)
                if (!sameHostOrPage) return@evaluateJavascript
                val vw = o.optInt("w", 0).takeIf { it > 0 } ?: tab.videoWidth
                val vh = o.optInt("h", 0).takeIf { it > 0 } ?: tab.videoHeight
                val posMs = (o.optDouble("t", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                val durMs = (o.optDouble("d", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                    .takeIf { it > 0L } ?: (tab.videoDurationSec.coerceAtLeast(0) * 1000L)
                if (!fromPlayerOpen && o.optInt("dec", 0) == 1 && durMs < 45_000L) return@evaluateJavascript
                val effectivePage = infoUrl.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) } ?: curUrl
                val rate = o.optDouble("r", 1.0).toFloat()
                commitHistory(effectivePage, posMs, durMs, vw, vh, rate)
            }
        }
    }

    fun openPlayer(ctx: android.content.Context, tab: Tab, url: String, accent: Int?, audio: String?) {
        claimMediaFocus(tab)
        val w = tab.web
        if (w == null || inlinePlayer) { launchPlayer(ctx, tab, url, accent, audio); return }
        val wasPlaying = tab.videoPlaying || (w as? AurexWebView)?.isMediaPlaying == true
        allowMediaResume()
        (w as? AurexWebView)?.armBackgroundTransition(2_500L, forcePlaying = wasPlaying)
        w.evaluateJavascript(
            "(function(){try{var p=window.__lqPip;if(!p||!p.enter||!p.enter(true))return '';var raw=p.info?p.info():'';if(raw){var o=JSON.parse(raw);if(o&&o.w>0&&o.h>0)return o.w+'x'+o.h;}return 'ok';}catch(e){return '';}})()"
        ) { raw ->
            val r = raw.orEmpty().trim().trim('"')
            if (r.isNotEmpty() && r != "null") {
                val parts = r.split('x')
                if (parts.size == 2) {
                    val vw = parts[0].toIntOrNull() ?: 0
                    val vh = parts[1].toIntOrNull() ?: 0
                    if (vw > 0 && vh > 0) {
                        tab.videoWidth = vw
                        tab.videoHeight = vh
                    }
                }
                val kw = tab.videoWidth
                val kh = tab.videoHeight
                inlineWantLandscape = autoLandscape && kw > 0 && kh > 0 && kw >= kh
                inlineWantPortrait = kw > 0 && kh > 0 && kh > kw
                allowMediaResume()
                if (fullscreen != null) exitFullscreen()
                inlineReturnToHub = false
                inlineVideoReady = true
                inlinePlayer = true
                snapshotInlineBrowserWatch(tab, fromPlayerOpen = true)
            } else launchPlayer(ctx, tab, url, accent, audio)
        }
    }

    /** Immediately pauses & veils the currently floating PiP video before switching to a different online video. */
    fun pauseCurrentForPipSwitch() {
        val curTab = tabs.getOrNull(current)
        if (curTab != null) {
            if (curTab.hasVideo && !curTab.incognito) snapshotInlineBrowserWatch(curTab)
            pauseTabMedia(curTab)
        }
        inlineVideoReady = false
        inlinePipExpandSettling = true
    }

    /** Leaves the in-app player: returns straight to Aurex Player when opened from Continue Watching, else back to page. */
    fun exitInlinePlayer(allowReturnToHub: Boolean = true) {
        if (!inlinePlayer) return
        val curTab = tabs.getOrNull(current)
        val shouldReturnHub = allowReturnToHub && inlineReturnToHub && !pipMode
        curTab?.let { t ->
            t.pendingResumeVideoMs = -1L
            t.pendingResumeUntilMs = 0L
            t.pendingResumeGen = ++resumeWatchGen
        }
        if (shouldReturnHub) {
            val exitGen = resumeWatchGen
            snapshotInlineBrowserWatch(curTab)
            val awNow = curTab?.web as? AurexWebView
            val explicitlyPaused = curTab != null && curTab.videoPaused && !curTab.videoPlaying && awNow?.isMediaPlaying != true
            val isPlayingNow = curTab != null && !explicitlyPaused &&
                (curTab.videoPlaying || awNow?.isMediaPlaying == true || curTab.videoActive || OnlineVideoPip.lastReclaimedWantPlay)
            if (isPlayingNow && effectiveAutoPip) {
                awNow?.armSeamlessReparent(4_500L)
            }
            val handoffToInternalPip = isPlayingNow && effectiveAutoPip && curTab != null &&
                OnlineVideoPip.attach(act.applicationContext, this, curTab, silent = false)
            (act as? MainActivity)?.suppressAutoPipImmediately()
            if (handoffToInternalPip) {
                // Unified In-App PiP (100% identical to Local videos!): keep live video playing inside MediaHubActivity!
                Haptics.fire(null, Hx.WINDOW_CLOSE)
                allowMediaResume()
                pipTrustUntil = System.currentTimeMillis() + 4_800L
                awNow?.backgroundMediaActive = true
                awNow?.armSeamlessReparent(4_500L)
                awNow?.armBackgroundTransition(5_200L, forcePlaying = true)
            } else {
                // Paused (or Auto-PiP off): smooth native emphasized close back to Aurex Player (zero website flash).
                Haptics.fire(null, Hx.WINDOW_CLOSE)
                inlineVideoReady = false
                pipCommand("setPlay(false)")
                curTab?.let { t ->
                    t.videoPlaying = false
                    t.videoPaused = true
                    pauseMediaService(t)
                }
            }
            val backToHub = android.content.Intent(act, MediaHubActivity::class.java).apply {
                addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            val isLandNow = act.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val closeEnter = if (isLandNow) R.anim.aurex_player_land_close_enter else R.anim.aurex_player_port_close_enter
            val closeExit = if (isLandNow) R.anim.aurex_player_land_close_exit else R.anim.aurex_player_port_close_exit
            // Release MainActivity's landscape lock right BEFORE returning to MediaHubActivity so it never slides sideways!
            if (isLandNow) {
                act.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            val opts = if (PerfTier.low) {
                android.app.ActivityOptions.makeCustomAnimation(act, 0, 0).toBundle()
            } else {
                android.app.ActivityOptions.makeCustomAnimation(act, closeEnter, closeExit).toBundle()
            }
            runCatching { act.startActivity(backToHub, opts) }.onFailure { runCatching { act.startActivity(backToHub) } }
            if (!PerfTier.low && android.os.Build.VERSION.SDK_INT < 34) {
                @Suppress("DEPRECATION")
                runCatching { act.overridePendingTransition(closeEnter, closeExit) }
            }
            act.window.decorView.postDelayed({
                if (resumeWatchGen == exitGen) {
                    act.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    if (handoffToInternalPip && OnlineVideoPip.active) {
                        // Keep OnlineVideoPip's WebView playing & isolated inside MediaHubActivity; only clear MainActivity's inline overlay!
                        inlinePlayer = false
                        inlineReturnToHub = false
                        inlineVideoReady = true
                        val retId = browserReturnTabId
                        if (retId >= 0) {
                            val idx = tabs.indexOfFirst { it.id == retId }
                            if (idx >= 0 && idx != current) {
                                current = idx
                                splitFocusSecondary = false
                                barVisible = true
                            }
                        }
                    } else {
                        if (!pipMode) pipCommand("exit()")
                        restoreBrowserTabAfterPipClose()
                    }
                }
            }, 240L)
            return
        }
        snapshotInlineBrowserWatch(curTab)
        val aw = curTab?.web as? AurexWebView
        val wasPlaying = curTab?.videoPlaying == true || aw?.isMediaPlaying == true
        allowMediaResume()
        if (wasPlaying) {
            pipTrustUntil = System.currentTimeMillis() + 4_500L
            aw?.armBackgroundTransition(4_200L, forcePlaying = true)
            aw?.prepareForPip()
        }
        inlinePlayer = false
        inlineReturnToHub = false
        inlineVideoReady = true
        if (!pipMode) {
            pipCommand("exit()")
            if (wasPlaying) {
                // Safety net after landscape->portrait orientation settle (PIP_JS.resume() honors explicit user pause)
                act.window.decorView.postDelayed({
                    if (!pipMode && !inlinePlayer) pipCommand("resume()")
                }, 320L)
                act.window.decorView.postDelayed({
                    if (!pipMode && !inlinePlayer) pipCommand("resume()")
                }, 780L)
            }
        }
    }

    /** True when two URLs point to the same video/page (normalized URL or identical YouTube video ID). */
    fun sameVideoOrPage(urlA: String?, urlB: String?): Boolean {
        val a = urlA.orEmpty().trim()
        val b = urlB.orEmpty().trim()
        if (a.isEmpty() || b.isEmpty()) return false
        val ytA = YtThumb.idOf(a)
        val ytB = YtThumb.idOf(b)
        if (ytA != null && ytB != null) return ytA == ytB
        return a.substringBefore('#').trimEnd('/').equals(b.substringBefore('#').trimEnd('/'), ignoreCase = true)
    }

    /**
     * Unified Browser-Entry PiP Handoff (mirrors LocalVideoPip behavior 1:1 for online streams):
     * Called when the user explicitly opens Aurex Browser (launcher icon or external link) while an online
     * video from Aurex Player or System PiP is active:
     *  - If the user's open Browser tab IS that video's website -> ends PiP cleanly and continues playback
     *    inside the website's own player with zero reload or pause.
     *  - If the user's open Browser tab is ANYTHING ELSE (Start Page, another site, or a newly opened link) ->
     *    converts the video seamlessly into Internal Floating Mini-PiP over their Browser tab!
     */
    fun absorbOnlinePipIntoBrowser(openedExternalUrl: String? = null) {
        val videoTab = tabs.getOrNull(current) ?: miniPipTab
        val savedReturn = tabs.firstOrNull { it.id == browserReturnTabId }
        val videoUrl = videoTab?.url.orEmpty()
        val aw = videoTab?.web as? AurexWebView
        val isVideoLive = videoTab != null && !videoTab.isHome && (
            videoTab.videoPlaying ||
                aw?.isMediaPlaying == true ||
                (videoTab.videoActive && !videoTab.videoPaused) ||
                (videoTab.id == miniPipTabId && miniPipPlaying)
            )

        // Cancel any pending Continue Watching auto-fullscreen resume so it never hijacks the browser!
        videoTab?.let { t ->
            t.pendingResumeVideoMs = -1L
            t.pendingResumeUntilMs = 0L
            t.pendingResumeGen = ++resumeWatchGen
        }
        inlinePlayer = false
        inlineReturnToHub = false
        inlineVideoReady = true
        pipMode = false
        pipEntering = false
        browserReturnTabId = -1
        promotedFromMiniPip = false
        openPanelRequest = null
        closePanelsTick++

        // Determine which tab Aurex Browser should display
        val extUrl = openedExternalUrl?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        val destTab: Tab? = when {
            extUrl != null && videoTab != null && sameVideoOrPage(videoUrl, extUrl) -> videoTab
            extUrl != null -> {
                val homeReuse = savedReturn?.takeIf { it.isHome && !it.incognito && it.id != videoTab?.id }
                    ?: tabs.firstOrNull { it.isHome && !it.incognito && it.id != videoTab?.id }
                if (homeReuse != null) {
                    load(homeReuse, extUrl)
                    homeReuse
                } else {
                    newTab(extUrl, incognito = false, defer = false, select = false)
                }
            }
            savedReturn != null -> savedReturn
            else -> videoTab
        }

        val sameDestination = destTab == null || videoTab == null ||
            destTab.id == videoTab.id ||
            (!destTab.isHome && !videoTab.isHome && sameVideoOrPage(destTab.url, videoTab.url))

        if (sameDestination) {
            // Current open website IS the playing video's website -> end PiP & play naturally inside the page!
            val showTab = videoTab ?: destTab
            if (showTab != null) {
                if (miniPipTabId == showTab.id) {
                    exitMiniPip(returnToTab = false, pauseVideo = false)
                }
                val idx = tabs.indexOf(showTab)
                if (idx >= 0) {
                    current = idx
                    splitFocusSecondary = false
                    barVisible = true
                }
                if (isVideoLive) {
                    allowMediaResume()
                    pipTrustUntil = System.currentTimeMillis() + 4_500L
                    (showTab.web as? AurexWebView)?.let { w ->
                        w.pipLowPower = false
                        w.armBackgroundTransition(4_200L, forcePlaying = true)
                        w.prepareForPip()
                        w.onReturnFromPip(keepTransition = true)
                    }
                }
                showTab.web?.evaluateJavascript(
                    "(function(){try{var p=window.__lqPip;if(p&&p.exit)p.exit();}catch(e){}})()",
                    null
                )
                if (isVideoLive) {
                    act.window.decorView.postDelayed({
                        if (!pipMode && !inlinePlayer && tabs.getOrNull(current)?.id == showTab.id) {
                            showTab.web?.evaluateJavascript(
                                "(function(){try{var p=window.__lqPip;if(p&&p.resume)p.resume();}catch(e){}})()",
                                null
                            )
                        }
                    }, 300L)
                }
                onActiveTabChanged()
            }
        } else {
            // Browser has a DIFFERENT page open -> convert video seamlessly into Internal Floating Mini-PiP!
            val destIdx = tabs.indexOf(destTab)
            if (isVideoLive && backgroundPlay) {
                enterMiniPip(videoTab, forceVideo = true)
                if (destIdx >= 0) {
                    linkMenu = null
                    splitFocusSecondary = false
                    current = destIdx
                    barVisible = true
                    onActiveTabChanged()
                }
            } else {
                // Video was paused (or background playback off): cleanly exit video PiP and show Browser's tab
                videoTab.web?.evaluateJavascript(
                    "(function(){try{var p=window.__lqPip;if(p){p.pause&&p.pause();p.exit&&p.exit();}}catch(e){}})()",
                    null
                )
                if (destIdx >= 0) {
                    linkMenu = null
                    splitFocusSecondary = false
                    current = destIdx
                    barVisible = true
                    onActiveTabChanged()
                }
            }
        }
    }

    /** Reclaims a live [OnlineVideoPip] tab straight back into fullscreen [InlinePlayer] with ZERO reload or pause! */
    fun reclaimOnlinePipToInlinePlayer(preferLandscape: Boolean? = null): Boolean {
        val wantPlay = OnlineVideoPip.wantPlaying || OnlineVideoPip.isPlaying
        val t = OnlineVideoPip.reclaim() ?: return false
        val idx = tabs.indexOfFirst { it.id == t.id }
        if (idx < 0) return false
        val prevFg = tabs.getOrNull(current)
        if (prevFg != null && prevFg.id != t.id && browserReturnTabId < 0) {
            browserReturnTabId = prevFg.id
        }
        ++resumeWatchGen
        openPanelRequest = null
        closePanelsTick++
        splitFocusSecondary = false
        val kw = t.videoWidth
        val kh = t.videoHeight
        inlineWantLandscape = when {
            kw > 0 && kh > 0 -> autoLandscape && kw >= kh
            preferLandscape != null -> autoLandscape && preferLandscape
            else -> false
        }
        inlineWantPortrait = when {
            kw > 0 && kh > 0 -> kh > kw
            preferLandscape == false -> true
            else -> false
        }
        inlineReturnToHub = true
        inlineVideoReady = true
        inlinePlayer = true
        if (wantPlay) {
            t.videoPlaying = true
            t.videoPaused = false
        }
        if (current != idx) {
            current = idx
            onActiveTabChanged()
        }
        allowMediaResume()
        pipTrustUntil = System.currentTimeMillis() + 4_800L
        (t.web as? AurexWebView)?.let { w ->
            w.armSeamlessReparent(4_000L)
            w.ensureSeamlessPlayAfterAttach(wasPlaying = wantPlay)
        }
        return true
    }

    /** Restores the user's original Browser tab after a borrowed System PiP window is dismissed with X. */
    fun restoreBrowserTabAfterPipClose() {
        val targetId = browserReturnTabId
        browserReturnTabId = -1
        promotedFromMiniPip = false
        inlinePlayer = false
        inlineReturnToHub = false
        inlineVideoReady = true
        if (targetId >= 0) {
            val idx = tabs.indexOfFirst { it.id == targetId }
            if (idx >= 0 && idx != current) {
                current = idx
                splitFocusSecondary = false
                barVisible = true
                onActiveTabChanged()
            }
        }
    }

    /** Separate engine (quality list, subtitles, download) - picks up exactly where the video is. */
    fun openAdvancedPlayer(ctx: android.content.Context, tab: Tab, height: Int = 0) {
        val url = playableMedia(tab) ?: "blob:aurex-page"
        // The in-app player stays on screen while the full player looks the stream up (4K can take a few
        // seconds); it only closes once the full player has really started, so the page never flashes in between.
        launchPlayer(ctx, tab, url, effectiveAccent, playableAudio(tab, url), height, keepLandscape = true,
            onStarted = { PlayerActivity.whenFirstFrame { exitInlinePlayer(allowReturnToHub = false) } })
    }

    /** Quality picked from the page's own HLS ladder: the full player plays that variant, from the same position. */
    fun openVariantPlayer(ctx: android.content.Context, tab: Tab, variantUrl: String) {
        launchPlayer(ctx, tab, variantUrl, effectiveAccent, null, keepLandscape = true,
            onStarted = { PlayerActivity.whenFirstFrame { exitInlinePlayer(allowReturnToHub = false) } })
    }

    // Swipe controls preferences
    var swipeTabClose by mutableStateOf(true)
    /** Skip the quality sheet and always download the highest quality. */
    var alwaysBestQuality by mutableStateOf(prefs.getBoolean("dlAlwaysBest", false))
    /** When true, deleting a download from Aurex also deletes the saved file from local device storage. */
    var deleteLocalFiles by mutableStateOf(prefs.getBoolean("dlDeleteLocalFile", false))
    var swipeLinkTabSwitch by mutableStateOf(prefs.getBoolean("swipeLinkTabSwitch", true))
    /** Downloads list: swipe a download to the right to delete it (and its file), no confirmation. */
    var swipeDlRightDelete by mutableStateOf(prefs.getBoolean("swipeDlDelete", true))
    /** Downloads list: swipe a finished download to the left to share it. */
    var swipeDlLeftShare by mutableStateOf(prefs.getBoolean("swipeDlShare", true))
    /** Tabs grid: swipe any tab card left or right to close it smoothly. */
    /** Permanently on: tab cards in Tabs always swipe left/right to close cleanly (no cross button clutter). */
    var swipeTabCardClose by mutableStateOf(true)
    /** Bookmarks & History lists: swipe right to delete, swipe left to share. */
    var swipeLibraryActions by mutableStateOf(prefs.getBoolean("swipeLibraryActions", true))
    /** Panels & Settings: swipe from the left screen edge to go back / close. */
    var swipeEdgeBack by mutableStateOf(prefs.getBoolean("swipeEdgeBack", true))
    /** Pull down at the top of a webpage to reload it (default on). */
    var pullToRefresh by mutableStateOf(run {
        if (!prefs.getBoolean("mig_ptr_on_v3", false)) {
            prefs.edit().putBoolean("mig_ptr_on_v3", true).putBoolean("pullToRefresh", true).apply()
            true
        } else prefs.getBoolean("pullToRefresh", true)
    })
    /** Press and hold the Tabs button on the toolbar: a new tab opens with the address bar and keyboard ready. */
    var holdTabsNewTab by mutableStateOf(true)
    /** Press and hold the three-dot menu button on the toolbar: Settings opens. */
    var holdMenuSettings by mutableStateOf(true)
    /** Press and hold the Bookmark button on the toolbar to open the Bookmarks list. */
    var holdBookmarkList by mutableStateOf(true)
    /** Press and hold the + (New tab) button to open a Private tab with the keyboard ready. */
    var holdNewTabPrivate by mutableStateOf(true)
    /** Tab that should start in address-bar edit mode (keyboard up) the moment it is shown; -1 = none. */
    var editTabId by mutableIntStateOf(-1)

    // Toolbar layout. 0 = single row, 1 = double row. "menu" is always appended.
    // Double-row option removed: the bar is always a single row.
    var toolbarRows by mutableIntStateOf(0)
    var toolbarItems by mutableStateOf(loadToolbarItems())
    /** Items shown on the top row in double-row mode (-1 = auto: fill up to the cap). */
    var toolbarTop by mutableIntStateOf(-1)
    /** Live horizontal page-swipe offset in px (finger on the address pill). */
    var pageDrag by mutableFloatStateOf(0f)
    /** The long screenshot being captured right now (the capture HUD shows it), null when none runs. */
    var shotSession by mutableStateOf<LongShot?>(null)
    /** Safari-style per-website "Hide Distracting Items" store & active selection session. */
    val distractions = DistractionStore(act.applicationContext)
    var distractionSession by mutableStateOf<DistractionSession?>(null)
    /** Non-null opens the Hidden Items manager sheet ("" = all sites, non-empty = focused host). */
    var hiddenItemsManagerHost by mutableStateOf<String?>(null)
    var hiddenItemsManagerIncognito by mutableStateOf(false)
    fun topCount(size: Int): Int =
        (if (toolbarTop < 0) TOOLBAR_TOP_CAP else toolbarTop).coerceIn(0, minOf(size, TOOLBAR_TOP_CAP))
    // Number of leading toolbarItems drawn to the left of the address pill.
    var toolbarLeft by mutableIntStateOf(prefs.getInt("toolbarLeft", 0))

    // Right-side menu (width locked to fixed 240dp)
    val menuPinned = mutableStateListOf<String>()
    private var menuLoaded = false

    // Debug-build test hooks (set from MainActivity intent extras only when debuggable).
    /** In-app updates from GitHub Releases (see [Updater]). */
    val update = UpdateState(act.applicationContext)
    var openPanelRequest by mutableStateOf<Panel?>(null)
    /** Bumped to close whatever covers the page (Downloads, Tabs, menus ...): see [showMediaPage]. */
    var closePanelsTick by mutableIntStateOf(0)
    var settingsTab by mutableIntStateOf(0)

    // Content
    var desktop by mutableStateOf(prefs.getBoolean("desktop", false))
    var jsEnabled by mutableStateOf(prefs.getBoolean("js", true))
    var blockImages by mutableStateOf(prefs.getBoolean("noimg", false))
    var engine by mutableIntStateOf(prefs.getInt("engine", 0))
    // Videos start by themselves. Older installs saved "false"; flip it once (v3.9), the user can switch it off again.
    var autoplay by mutableStateOf(run {
        if (!prefs.getBoolean("mig_autoplay_v39", false)) {
            prefs.edit().putBoolean("mig_autoplay_v39", true).putBoolean("autoplay", true).apply()
            true
        } else prefs.getBoolean("autoplay", true)
    })
    var showHomeDate by mutableStateOf(prefs.getBoolean("homeDate", true))
    var showHomeClock by mutableStateOf(prefs.getBoolean("homeClock", true))
    var showHomeSites by mutableStateOf(prefs.getBoolean("homeSites", true))
    var showHomeFrequent by mutableStateOf(prefs.getBoolean("homeFrequent", true))
    var showRecent by mutableStateOf(prefs.getBoolean("homeRecent", true))
    /** Optional Compact Interface: slimmer toolbar & tighter Start Page density. */
    var compactUi by mutableStateOf(prefs.getBoolean("compactUi", false))
    /** Configurable new-tab behavior ([NewTabModes]): 0=Start page, 1=Search ready, 2=Custom URL. */
    var newTabBehavior by mutableIntStateOf(prefs.getInt("newTabBehavior", NewTabModes.START_PAGE).coerceIn(0, NewTabModes.CUSTOM_URL))
    var newTabCustomUrl by mutableStateOf(prefs.getString("newTabCustomUrl", "").orEmpty())

    // Media
    var mediaPlayerEnabled by mutableStateOf(prefs.getBoolean("media", true))

    // Transient UI
    var fullscreen by mutableStateOf<View?>(null)
    private var fullscreenCb: WebChromeClient.CustomViewCallback? = null
    var screenshot by mutableStateOf<ScreenshotData?>(null)
    var snack by mutableStateOf<Snack?>(null)
    var jsDialog by mutableStateOf<JsDialogState?>(null)
    var linkMenu by mutableStateOf<LinkContextMenuState?>(null)
    var siteSecurityTab by mutableStateOf<Tab?>(null)
    var homeShortcutPrompt by mutableStateOf<HomeShortcutPrompt?>(null)
    var pendingPasswordSave by mutableStateOf<PendingPasswordPrompt?>(null)
    var autofillBanner by mutableStateOf<AutofillBannerState?>(null)
    /** Non-null when the user taps "Vault" on the floating Autofill Bar to pick any saved login manually. */
    var quickVaultTabId by mutableStateOf<Int?>(null)
    private var lastPassUnlockAt = 0L
    var securityWarning by mutableStateOf<SecurityWarningState?>(null)
    var sitePermissionPrompt by mutableStateOf<SitePermissionPrompt?>(null)
    var isDefaultBrowser by mutableStateOf(false)

    val bookmarks = mutableStateListOf<Bookmark>()
    val privateBookmarks = mutableStateListOf<Bookmark>()
    val bookmarkFolders = mutableStateListOf<String>()
    val privateBookmarkFolders = mutableStateListOf<String>()
    val history = mutableStateListOf<HistoryEntry>()

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPermission: PermissionRequest? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingGeoOrigin: String? = null

    private var lastDarkTheme: Boolean? = null
    private var lastDarkWeb: Boolean? = null

    private val fileLauncher = comp?.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = pendingFileCallback
        pendingFileCallback = null
        cb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data))
    }

    private val defaultRoleLauncher = comp?.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshDefaults()
        if (isDefaultBrowser) notify("Aurex is now your default browser")
    }

    private val permissionLauncher = comp?.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val granted = result.values.all { it }
        pendingPermission?.let { req ->
            if (granted) runCatching { req.grant(req.resources) } else req.deny()
        }
        pendingPermission = null
        if (granted) {
            pendingGeoCallback?.invoke(pendingGeoOrigin ?: "", true, false)
        } else {
            pendingGeoCallback?.invoke(pendingGeoOrigin ?: "", false, false)
        }
        pendingGeoCallback = null
        pendingGeoOrigin = null
    }

    init {
        markLive(this)
        refreshDefaults()
        loadMenu()
        loadLibrary()
        loadTabMeta()
        AurexDns.configure(dohMode, dohCustomUrl)
        sitePrivacy.pruneUnusedPermissions(permAutoResetDays)
        restoreSessionOnBoot()
        pruneInactiveTabs(force = true)
    }

    /** Only the most recently foregrounded browser instance may write preferences. */
    companion object {
        /** A jump the page makes on its own to another site, not an ad for sure but suspicious enough (guard score) to get its own tab. */
        private const val DETOUR_SCORE = 42
        private val SPOTIFY_TITLE_SUFFIX_RE = Regex("""\s*[-|]\s*Spotify.*$""", RegexOption.IGNORE_CASE)
        private val MOBILE_TO_WWW_HOSTS = setOf(
            "m.imdb.com", "m.cricbuzz.com", "m.ndtv.com", "m.rediff.com", "m.espncricinfo.com",
            "m.ebay.com", "m.aliexpress.com", "m.twitch.tv", "m.dailymotion.com", "m.amazon.in",
            "m.amazon.com", "m.flipkart.com", "m.snapdeal.com", "mobile.twitter.com"
        )
        private val MOBILE_TO_BARE_HOSTS = setOf(
            "m.vk.com", "m.ok.ru", "m.soundcloud.com", "m.vimeo.com", "m.reddit.com"
        )
        private val SKIP_SNIFF_EXTS = setOf(
            "js", "mjs", "css", "svg", "ico", "woff", "woff2", "ttf", "otf", "eot",
            "map", "wasm", "ts", "m4s", "cmfv", "cmfa"
        )
        private val EMPTY_BYTES = ByteArray(0)
    private val EMPTY_JSON_BYTES = "{}".toByteArray()
        /** 1x1 transparent poster prevents Chromium's giant stretched grey play-triangle placeholder in fullscreen/PiP. */
private val DEFAULT_VIDEO_POSTER: Bitmap by lazy { Bitmap.createBitmap(16, 16, Bitmap.Config.RGB_565).apply { eraseColor(android.graphics.Color.BLACK) } }

        @Volatile private var live: BrowserState? = null

        fun markLive(state: BrowserState) {
            live = state
        }

        fun onMemoryPressure(aggressive: Boolean) {
            live?.onMemoryPressure(aggressive)
        }

        /** Hands an active OnlineVideoPip seamlessly back into Browser Mini-PiP when MediaHub finishes. */
        fun handoffOnlinePipIfLive(): Boolean = live?.let { OnlineVideoPip.handoffToBrowser(it) } == true

        /** Keeps live BrowserState.autoLandscape synced when toggled from Player Settings inside PlayerActivity. */
        fun syncAutoLandscape(on: Boolean) {
            val st = live ?: return
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                st.autoLandscape = on
            } else {
                st.act.runOnUiThread { st.autoLandscape = on }
            }
        }

        /** Called by [MediaCoordinator] whenever Aurex Player takes media focus. */
        fun pauseAllBrowserMedia(dismissCard: Boolean) {
            val st = live ?: return
            val run = {
                if (st.inlinePlayer) st.inlinePlayer = false
                if (st.pipMode || st.pipEntering) {
                    st.pipMode = false
                    st.pipEntering = false
                    st.togglePipVideoFullscreenCss(false)
                }
                if (OnlineVideoPip.active) {
                    OnlineVideoPip.close(pauseVideo = true, dismissCard = dismissCard)
                }
                if (st.miniPipTabId >= 0) {
                    st.exitMiniPip(returnToTab = false, pauseVideo = true, stopService = dismissCard)
                }
                st.pauseOtherMediaTabs(-1)
                st.mediaTab = null
                if (dismissCard) {
                    MediaNotif.stop()
                    BrowserMediaService.live?.dismissNow()
                }
            }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) run()
            else st.act.runOnUiThread(run)
        }
    }

    // ── Toolbar + menu persistence ───────────────────────────────────────────

    private fun loadToolbarItems(): List<String> {
        val valid = TOOLBAR_ACTIONS.map { it.first }.filter { it != "menu" }.toSet()
        val stored = prefs.getString("toolbarItems", null)
        // One-time upgrade for users still on the previous untouched default ("download,tabs")
        if (!prefs.getBoolean("tbDefaultV3", false)) {
            prefs.edit().putBoolean("tbDefaultV3", true).apply()
            if (stored == null || (stored == "download,tabs" && prefs.getInt("toolbarLeft", 0) == 0)) {
                prefs.edit().putString("toolbarItems", DEFAULT_TOOLBAR_ITEMS).apply()
                return DEFAULT_TOOLBAR_ITEMS.split(',')
            }
        }
        if (stored == null) return DEFAULT_TOOLBAR_ITEMS.split(',')
        // An explicitly empty value stays empty — the user removed every control.
        return stored.split(',').map { it.trim() }
            .filter { it.isNotBlank() && it != "menu" && it in valid }
            .distinct()
            .take(TOOLBAR_MAX_ITEMS)
    }

    /** Adds a control. [lower] puts it on the second row (double-row mode). */
    fun addToolbarControl(id: String, at: Int, leftOfLink: Boolean, lower: Boolean = false) {
        if (id in toolbarItems) return
        if (toolbarItems.size >= TOOLBAR_MAX_ITEMS) {
            notify("Toolbar can hold only $TOOLBAR_MAX_ITEMS icons. Remove one first.")
            return
        }
        val list = toolbarItems.toMutableList()
        val double = toolbarRows == 1
        val oldTop = topCount(list.size)
        var index = at.coerceIn(0, list.size)
        if (double) index = if (lower) index.coerceAtLeast(oldTop) else index.coerceAtMost(oldTop)
        list.add(index, id)
        toolbarItems = list
        toolbarTop = if (double) (if (lower) oldTop else oldTop + 1).coerceIn(0, minOf(list.size, TOOLBAR_TOP_CAP)) else -1
        toolbarLeft = if (leftOfLink) index + 1
        else if (index < toolbarLeft) toolbarLeft + 1 else toolbarLeft
        toolbarLeft = toolbarLeft.coerceIn(0, minOf(list.size, TOOLBAR_TOP_CAP))
        save()
    }

    fun moveToolbarControl(from: Int, to: Int) {
        val list = toolbarItems.toMutableList()
        if (from !in list.indices || to !in list.indices) return
        val oldTop = topCount(list.size)
        val wasLeft = from < toolbarLeft
        val goesLeft = to < toolbarLeft
        val moved = list.removeAt(from)
        list.add(to, moved)
        toolbarItems = list
        toolbarLeft = (toolbarLeft +
            (if (goesLeft && !wasLeft) 1 else 0) -
            (if (wasLeft && !goesLeft) 1 else 0)
            ).coerceIn(0, minOf(list.size, TOOLBAR_TOP_CAP))
        toolbarTop = if (toolbarRows == 1)
            (oldTop - (if (from < oldTop) 1 else 0) + (if (to < oldTop) 1 else 0))
                .coerceIn(0, minOf(list.size, TOOLBAR_TOP_CAP))
        else -1
        save()
    }

    fun removeToolbarControl(id: String) {
        val index = toolbarItems.indexOf(id)
        if (index < 0) return
        val oldTop = topCount(toolbarItems.size)
        toolbarItems = toolbarItems - id
        if (index < toolbarLeft) toolbarLeft = (toolbarLeft - 1).coerceAtLeast(0)
        toolbarLeft = toolbarLeft.coerceIn(0, minOf(toolbarItems.size, TOOLBAR_TOP_CAP))
        toolbarTop = if (toolbarRows == 1)
            (oldTop - (if (index < oldTop) 1 else 0)).coerceIn(0, minOf(toolbarItems.size, TOOLBAR_TOP_CAP))
        else -1
        save()
    }

    fun resetToolbar() {
        toolbarItems = DEFAULT_TOOLBAR_ITEMS.split(',')
        toolbarLeft = 0
        toolbarTop = -1
        barVisible = true
        save()
        notify("Toolbar reset")
    }

    private fun loadMenu() {
        val raw = prefs.getString("menuPinned", null)
        val userEdited = prefs.getBoolean("menuUserEdited", false)
        val parsed = raw?.split(',')?.map { it.trim() }?.filter { MenuAction.byId(it) != null }
        // Auto-seed defaults on fresh install AND auto-heal previously corrupted empty saves from before menuLoaded guard.
        val ids = when {
            parsed == null -> MenuAction.defaultPinned
            parsed.isEmpty() && !userEdited -> MenuAction.defaultPinned
            else -> parsed
        }
        menuPinned.clear()
        ids.distinct().forEach { menuPinned.add(it) }
        if (!userEdited && "hide_items" !in menuPinned) {
            val at = menuPinned.indexOf("darksite").let { if (it >= 0) it + 1 else menuPinned.size }
            menuPinned.add(at, "hide_items")
            prefs.edit().putString("menuPinned", menuPinned.joinToString(",")).apply()
        }
        menuLoaded = true
        if (raw == null || (parsed != null && parsed.isEmpty() && !userEdited)) {
            prefs.edit().putString("menuPinned", menuPinned.joinToString(",")).apply()
        }
    }

    fun isPinned(action: MenuAction): Boolean = action.id in menuPinned

    fun togglePinned(action: MenuAction) {
        if (action.id in menuPinned) menuPinned.remove(action.id) else menuPinned.add(action.id)
        prefs.edit().putBoolean("menuUserEdited", true).apply()
        save()
    }

    fun movePinned(action: MenuAction, delta: Int) {
        val i = menuPinned.indexOf(action.id)
        if (i < 0) return
        val j = (i + delta).coerceIn(0, menuPinned.lastIndex)
        if (i == j) return
        val id = menuPinned.removeAt(i)
        menuPinned.add(j, id)
        prefs.edit().putBoolean("menuUserEdited", true).apply()
        save()
    }

    fun showAllMenu() {
        MenuAction.values().forEach { if (!isPinned(it)) menuPinned.add(it.id) }
        prefs.edit().putBoolean("menuUserEdited", true).apply()
        save()
    }

    fun resetMenu() {
        menuPinned.clear()
        MenuAction.defaultPinned.forEach { menuPinned.add(it) }
        prefs.edit().putBoolean("menuUserEdited", false).apply()
        save()
    }

    // ── Persistence ──────────────────────────────────────────────────────────
    private fun parseBookmarksRaw(raw: String): ArrayList<Bookmark> {
        val out = ArrayList<Bookmark>()
        raw.lines().forEach { line ->
            if (line.contains('\t')) {
                val p = line.split('\t', limit = 3)
                if (p[0].isNotBlank()) {
                    val title = Uri.decode(p.getOrElse(1) { p[0] })
                    val folder = if (p.size >= 3) Uri.decode(p[2]).trim() else ""
                    out.add(Bookmark(p[0], title, 0L, folder))
                }
            }
        }
        return out
    }

    private fun parseBookmarkFoldersRaw(raw: String): ArrayList<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        raw.lines().forEach { line ->
            val name = Uri.decode(line).trim()
            if (name.isNotEmpty() && seen.add(name.lowercase(java.util.Locale.US))) out.add(name)
        }
        return out
    }

    private fun encodeBookmarks(list: List<Bookmark>): String =
        list.joinToString("\n") { bm ->
            val base = bm.url + "\t" + Uri.encode(bm.title)
            if (bm.folder.isNotBlank()) base + "\t" + Uri.encode(bm.folder.trim()) else base
        }

    private fun encodeBookmarkFolders(list: List<String>): String =
        list.filter { it.isNotBlank() }.joinToString("\n") { Uri.encode(it.trim()) }

    private fun seedInitialBookmarksIfNeeded(rawBm: String) {
        if (prefs.getBoolean("bmSeeded_v1", false)) return
        prefs.edit().putBoolean("bmSeeded_v1", true).apply()
        if (rawBm.isNotBlank() || bookmarks.isNotEmpty()) return
        val now = System.currentTimeMillis()
        listOf(
            Bookmark("https://www.google.com", "Google", now),
            Bookmark("https://youtube.com", "YouTube", now),
            Bookmark("https://www.wikipedia.org", "Wikipedia", now),
            Bookmark("https://github.com", "GitHub", now),
            Bookmark("https://www.reddit.com", "Reddit", now),
            Bookmark("https://chatgpt.com", "ChatGPT", now)
        ).forEach { bookmarks.add(it) }
        bookmarksDirty = true
    }

    private fun loadLibrary() {
        val rawBm = prefs.getString("bookmarks", "").orEmpty()
        val rawPrivBm = prefs.getString("privateBookmarks", "").orEmpty()
        val rawBmFolders = prefs.getString("bookmarkFolders", "").orEmpty()
        val rawPrivBmFolders = prefs.getString("privateBookmarkFolders", "").orEmpty()
        val rawHist = prefs.getString("history", "").orEmpty()
        seedInitialBookmarksIfNeeded(rawBm)
        if (rawBm.isEmpty() && rawPrivBm.isEmpty() && rawBmFolders.isEmpty() && rawPrivBmFolders.isEmpty() && rawHist.isEmpty()) {
            libraryLoaded = true
            if (bookmarksDirty) save()
            return
        }
        Thread({
            val parsedBm = parseBookmarksRaw(rawBm)
            val parsedPrivBm = parseBookmarksRaw(rawPrivBm)
            val parsedBmFolders = parseBookmarkFoldersRaw(rawBmFolders)
            val parsedPrivBmFolders = parseBookmarkFoldersRaw(rawPrivBmFolders)
            val parsedHist = ArrayList<HistoryEntry>()
            rawHist.lines().forEach { line ->
                val p = line.split('\t', limit = 3)
                if (p.size == 3 && p[1].isNotBlank()) {
                    parsedHist.add(HistoryEntry(p[1], Uri.decode(p[2]), p[0].toLongOrNull() ?: 0L))
                }
            }
            act.runOnUiThread {
                if (live !== this) return@runOnUiThread
                if (parsedBm.isNotEmpty()) {
                    val existing = bookmarks.map { it.url }.toHashSet()
                    parsedBm.forEach { if (it.url !in existing) bookmarks.add(it) }
                }
                if (parsedPrivBm.isNotEmpty()) {
                    val existing = privateBookmarks.map { it.url }.toHashSet()
                    parsedPrivBm.forEach { if (it.url !in existing) privateBookmarks.add(it) }
                }
                val normFSeen = bookmarkFolders.map { it.lowercase(java.util.Locale.US) }.toHashSet()
                (parsedBmFolders + bookmarks.mapNotNull { it.folder.trim().takeIf { f -> f.isNotEmpty() } }).forEach { f ->
                    if (normFSeen.add(f.lowercase(java.util.Locale.US))) bookmarkFolders.add(f)
                }
                val privFSeen = privateBookmarkFolders.map { it.lowercase(java.util.Locale.US) }.toHashSet()
                (parsedPrivBmFolders + privateBookmarks.mapNotNull { it.folder.trim().takeIf { f -> f.isNotEmpty() } }).forEach { f ->
                    if (privFSeen.add(f.lowercase(java.util.Locale.US))) privateBookmarkFolders.add(f)
                }
                if (parsedHist.isNotEmpty() && !historyClearedEarly) {
                    val existing = history.map { it.url }.toHashSet()
                    parsedHist.forEach { if (it.url !in existing && history.size < 400) history.add(it) }
                }
                libraryLoaded = true
                if (bookmarksDirty || privateBookmarksDirty || historyDirty) save()
            }
        }, "aurex-library-load").apply { isDaemon = true; start() }
    }

    private var libraryLoaded = false
    private var historyClearedEarly = false
    private var bookmarksDirty = false
    private var privateBookmarksDirty = false
    private var historyDirty = false

    fun save() {
        if (live !== this) return
        val ed = prefs.edit()
            .putBoolean("adblock", adblock)
            .remove("ytadblock").remove("pillWidth").remove("pillHeight")
            .putBoolean("popup", popupBlock)
            .putBoolean("dnt", dnt).putBoolean("blockAdult", blockAdult).putBoolean("thirdParty", thirdPartyCookies)
            .putBoolean("httpsOnly", httpsOnly).putBoolean("fpShield", fingerprintShield)
            .putBoolean("gpc", gpcEnabled).putInt("dohMode", dohMode).putString("dohCustom", dohCustomUrl)
            .putBoolean("clrExitHist", clearOnExitHistory).putBoolean("clrExitCook", clearOnExitCookies)
            .putBoolean("clrExitCache", clearOnExitCache).putInt("permResetDays", permAutoResetDays)
            .putInt("blocked", blocked).putInt("adultBlocked", adultBlocked)
            .putBoolean("adultLock", adultLocked).putStringSet("adultAllowed", adultAllowed.toSet())
            .putBoolean("incognitoLock", incognitoLock)
            .putBoolean("pgSmart", smartGuard).putBoolean("pgRedirect", redirectGuard).putBoolean("pgStrict", guardStrict)
            .putInt("pgPopups", popupsBlocked).putInt("pgRedirects", redirectsBlocked)
            .putStringSet("pgTrusted", trustedSites.toSet())
            .putStringSet("darkOffHosts", darkOffHosts).putStringSet("darkOnHosts", darkOnHosts)
            .putInt("accent", accent)
            .remove("wallpaperAccent").remove("matchSiteColor").remove("dynamicAccent").remove("perfMode").remove("followSysFont")
            .putFloat("glass", glass).putFloat("bgGlow", bgGlow)
            .putBoolean("haptics", hapticLevel > 0).putInt("hapticLevel", hapticLevel)
            .putBoolean("reducedMotion", reducedMotion)
            .putBoolean("dynamicIsland", dynamicIsland).putBoolean("glow", glow)
            .putBoolean("barTop", barTop).putBoolean("overlayToolbar", overlayToolbar).remove("overlayToolbarV2").putBoolean("autoHide", autoHide).putBoolean("openInApps", openInApps).putBoolean("networkAware", networkAware)
            .putInt("themeMode", themeMode).putInt("darkWeb", darkWeb)
            .putInt("textZoom", textZoom).putBoolean("backgroundPlay", backgroundPlay)
            .putBoolean("autoPip", autoPip).putBoolean("mediaFab", mediaFab)
            .putBoolean("sponsorBlock", sponsorBlock).putBoolean("autoLandscape", autoLandscape)
            .putInt("prefVideoQuality", defaultVideoQuality.coerceAtLeast(0))
            .putBoolean("videoDl", videoDownload).putBoolean("dlFab", downloadFab)
            .putInt("toolbarRows", toolbarRows)
            .putInt("toolbarTop", toolbarTop)
            .putString("toolbarItems", toolbarItems.joinToString(","))
            .putInt("toolbarLeft", toolbarLeft.coerceIn(0, minOf(toolbarItems.size, TOOLBAR_TOP_CAP)))
            .putBoolean("desktop", desktop).putBoolean("js", jsEnabled)
            .putBoolean("noimg", blockImages).putInt("engine", engine)
            .putBoolean("autoplay", autoplay)
            .putBoolean("homeDate", showHomeDate).putBoolean("homeClock", showHomeClock).remove("homeBrand").putBoolean("homeSites", showHomeSites).putBoolean("homeFrequent", showHomeFrequent).putBoolean("homeRecent", showRecent).remove("homeOffline").remove("homeGreeting").remove("homePrivacy").remove("homeActions").remove("homeWallpaper").putBoolean("compactUi", compactUi).putInt("newTabBehavior", newTabBehavior).putString("newTabCustomUrl", newTabCustomUrl)
            .putBoolean("media", mediaPlayerEnabled)
            .putBoolean("swipeTabClose", swipeTabClose)
            .putBoolean("dlAlwaysBest", alwaysBestQuality).putBoolean("dlDeleteLocalFile", deleteLocalFiles)
            .putBoolean("swipeLinkTabSwitch", swipeLinkTabSwitch)
            .putBoolean("swipeDlDelete", swipeDlRightDelete).putBoolean("swipeDlShare", swipeDlLeftShare)
            .putBoolean("swipeTabCardClose", swipeTabCardClose)
            .putBoolean("swipeLibraryActions", swipeLibraryActions)
            .putBoolean("swipeEdgeBack", swipeEdgeBack)
            .putBoolean("pullToRefresh", pullToRefresh)
            .putBoolean("holdTabsNew", holdTabsNewTab).putBoolean("holdMenuSettings", holdMenuSettings).putBoolean("holdBookmarkList", holdBookmarkList).putBoolean("holdNewTabPrivate", holdNewTabPrivate)
            .putInt("tabViewMode", tabViewMode)
            .putBoolean("tabsBottom", tabsBottom)
            .putBoolean("quickTabCards", quickTabCards)
            .putBoolean("keepBackPage", keepBackPageLoaded)
            .putInt("autoCloseTabsDays", autoCloseTabsDays)
            .putFloat("splitRatio", splitRatio.coerceIn(0.25f, 0.75f))
            .putFloat("miniPipWidthFrac", miniPipWidthFrac.coerceIn(0f, 1f))
        if (menuLoaded) {
            ed.putString("menuPinned", menuPinned.joinToString(","))
        }
        if (bookmarksDirty && libraryLoaded) {
            bookmarksDirty = false
            ed.putString("bookmarks", encodeBookmarks(bookmarks))
            ed.putString("bookmarkFolders", encodeBookmarkFolders(bookmarkFolders))
        }
        if (privateBookmarksDirty && libraryLoaded) {
            privateBookmarksDirty = false
            ed.putString("privateBookmarks", encodeBookmarks(privateBookmarks))
            ed.putString("privateBookmarkFolders", encodeBookmarkFolders(privateBookmarkFolders))
        }
        if (historyDirty && (libraryLoaded || historyClearedEarly)) {
            historyDirty = false
            ed.putString("history", history.joinToString("\n") { "${it.time}\t${it.url}\t${Uri.encode(it.title)}" })
        }
        ed.apply()
    }

    fun closeCurrentTab() {
        if (tabs.isNotEmpty() && current in tabs.indices) {
            closeTab(current)
            notify("Tab closed")
        }
    }

    /** Count of tabs in the given mode (Normal and Private are treated as strictly separate spaces). */
    fun modeTabCount(incognito: Boolean): Int = tabs.count { it.incognito == incognito }

    /**
     * Returns the index of the next (`delta > 0`) or previous (`delta < 0`) tab strictly within
     * the SAME mode as the active tab (Normal <-> Normal, Private <-> Private), or `-1` if <= 1 tab in that mode.
     */
    fun adjacentModeTabIndex(delta: Int): Int {
        val cur = tabs.getOrNull(current) ?: return -1
        val sameMode = tabs.indices.filter { tabs[it].incognito == cur.incognito }
        if (sameMode.size <= 1) return -1
        val pos = sameMode.indexOf(current)
        if (pos < 0) return -1
        val step = if (delta >= 0) 1 else -1
        return sameMode[(pos + step + sameMode.size) % sameMode.size]
    }

    /** Returns the adjacent tab strictly within the active tab's mode (Normal or Private), or null if none. */
    fun adjacentModeTab(delta: Int): Tab? {
        val idx = adjacentModeTabIndex(delta)
        return if (idx in tabs.indices) tabs[idx] else null
    }

    // Silent on purpose: the address pill's dots and the card animation already
    // show where you landed, and a snackbar popping up after every swipe read as a blink.
    fun switchToNextTab() {
        val nextIdx = adjacentModeTabIndex(+1)
        if (nextIdx >= 0 && nextIdx != current) {
            val from = tabs.getOrNull(current)
            autoMiniPipOnLeave(from, tabs.getOrNull(nextIdx))
            current = nextIdx
            onActiveTabChanged()
        }
    }

    fun switchToPrevTab() {
        val prevIdx = adjacentModeTabIndex(-1)
        if (prevIdx >= 0 && prevIdx != current) {
            val from = tabs.getOrNull(current)
            autoMiniPipOnLeave(from, tabs.getOrNull(prevIdx))
            current = prevIdx
            onActiveTabChanged()
        }
    }

    private fun persistableUrlOf(t: Tab): String {
        val u = t.url.ifBlank { t.pendingUrl.orEmpty() }
        return if (u.startsWith("http://", true) || u.startsWith("https://", true)) u else ""
    }

    private fun saveSession(immediate: Boolean = false) {
        if (!sessionRestored) return
        val dv = act.window?.decorView
        if (immediate || dv == null) {
            dv?.removeCallbacks(sessionSaveRun)
            saveSessionNow()
        } else {
            dv.removeCallbacks(sessionSaveRun)
            dv.postDelayed(sessionSaveRun, 350L)
        }
    }

    private fun saveSessionNow() {
        if (!sessionRestored) return
        val normalTabs = tabs.filter { !it.incognito && persistableUrlOf(it).isNotEmpty() }
        val urls = normalTabs.map { persistableUrlOf(it) }
        val activeObj = tabs.getOrNull(current)
        val activeNormalIdx = normalTabs.indexOfFirst { it === activeObj }.coerceAtLeast(0)
        // Private tabs are strictly RAM-only: NEVER write private URLs or titles to SharedPreferences!
        val root = JSONObject().apply {
            put("active", activeNormalIdx)
            put("nextGroupId", nextGroupId)
            val ga = JSONArray()
            tabGroups.forEach { g ->
                ga.put(JSONObject().put("id", g.id).put("name", g.name).put("color", g.color).put("icon", g.icon))
            }
            put("groups", ga)
            val ta = JSONArray()
            normalTabs.forEach { t ->
                val u = persistableUrlOf(t)
                ta.put(
                    JSONObject()
                        .put("url", u)
                        .put("title", t.title)
                        .apply { if (t.customTitle.isNotBlank()) put("customTitle", t.customTitle) }
                        .put("pinned", t.pinned)
                        .put("groupId", t.groupId ?: -1)
                        .put("lastUsed", t.lastUsedMs)
                )
            }
            put("tabs", ta)
        }
        prefs.edit()
            .putString("session", urls.joinToString("\n"))
            .putString("session_v2", root.toString())
            .apply()
    }

    private fun saveTabMeta() {
        val ca = JSONArray()
        recentlyClosed.take(20).forEach { c ->
            ca.put(
                JSONObject()
                    .put("url", c.url)
                    .put("title", c.title)
                    .put("at", c.closedAt)
                    .put("gid", c.groupId ?: -1)
            )
        }
        val sa = JSONArray()
        savedSessions.take(15).forEach { s ->
            val items = JSONArray()
            s.tabs.forEach { (u, t) -> items.put(JSONObject().put("u", u).put("t", t)) }
            sa.put(JSONObject().put("id", s.id).put("name", s.name).put("at", s.savedAt).put("tabs", items))
        }
        prefs.edit()
            .putString("closed_tabs_v1", ca.toString())
            .putString("saved_sessions_v1", sa.toString())
            .apply()
    }

    private fun loadTabMeta() {
        runCatching {
            val raw = prefs.getString("closed_tabs_v1", null) ?: return@runCatching
            val arr = JSONArray(raw)
            for (i in 0 until minOf(arr.length(), 20)) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("url")
                if (u.startsWith("http")) {
                    val gid = o.optInt("gid", -1).takeIf { it >= 0 }
                    recentlyClosed.add(ClosedTab(u, o.optString("title").ifBlank { hostOf(u) }, o.optLong("at", 0L), gid))
                }
            }
        }
        runCatching {
            val raw = prefs.getString("saved_sessions_v1", null) ?: return@runCatching
            val arr = JSONArray(raw)
            for (i in 0 until minOf(arr.length(), 15)) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                if (name.isEmpty()) continue
                val ta = o.optJSONArray("tabs") ?: continue
                val pairs = ArrayList<Pair<String, String>>()
                for (j in 0 until ta.length()) {
                    val to = ta.optJSONObject(j) ?: continue
                    val u = to.optString("u")
                    if (u.startsWith("http")) pairs.add(u to to.optString("t").ifBlank { hostOf(u) })
                }
                if (pairs.isNotEmpty()) {
                    savedSessions.add(SavedSession(o.optLong("id", System.currentTimeMillis() + i), name, pairs, o.optLong("at", 0L)))
                }
            }
        }
    }

    private fun restoreSessionOnBoot() {
        try {
            val restoreCap = when (PerfTier.tier) { PerfTier.TIER_LOW -> 8; PerfTier.TIER_BALANCED -> 16; else -> 30 }
            val v2 = prefs.getString("session_v2", null)
            if (!v2.isNullOrBlank()) {
                val ok = runCatching {
                    val root = JSONObject(v2)
                    nextGroupId = root.optInt("nextGroupId", 1).coerceAtLeast(1)
                    val ga = root.optJSONArray("groups")
                    if (ga != null) {
                        for (i in 0 until ga.length()) {
                            val g = ga.optJSONObject(i) ?: continue
                            val id = g.optInt("id", -1)
                            val name = g.optString("name").trim()
                            if (id >= 0 && name.isNotEmpty()) {
                                tabGroups.add(TabGroup(id, name, g.optInt("color", TAB_GROUP_COLORS[0]), g.optString("icon", "folder")))
                                if (id >= nextGroupId) nextGroupId = id + 1
                            }
                        }
                    }
                    if (root.has("privateTabs") || root.has("activePrivate")) {
                        root.remove("privateTabs")
                        root.remove("activePrivate")
                        prefs.edit().putString("session_v2", root.toString()).apply()
                    }
                    val ta = root.optJSONArray("tabs")
                    val normalCount = minOf(ta?.length() ?: 0, restoreCap)
                    if (normalCount == 0) return@runCatching false

                    val activeNormalIdx = root.optInt("active", normalCount - 1).coerceIn(0, normalCount - 1)
                    val validGroupIds = tabGroups.map { it.id }.toSet()
                    if (ta != null) {
                        for (i in 0 until normalCount) {
                            val o = ta.optJSONObject(i) ?: continue
                            val u = o.optString("url")
                            if (!u.startsWith("http", true)) continue
                            val isSel = i == activeNormalIdx
                            val t = newTab(u, incognito = false, defer = !isSel, select = isSel)
                            o.optString("title").takeIf { it.isNotBlank() }?.let { t.title = it }
                            o.optString("customTitle").trim().takeIf { it.isNotEmpty() }?.let { t.customTitle = it }
                            t.pinned = o.optBoolean("pinned", false)
                            val gid = o.optInt("groupId", -1)
                            t.groupId = if (gid in validGroupIds) gid else null
                            val lu = o.optLong("lastUsed", 0L)
                            if (lu > 0L) t.lastUsedMs = lu
                        }
                    }
                    tabs.isNotEmpty()
                }.getOrDefault(false)
                if (ok) return
            }
            val saved = prefs.getString("session", "").orEmpty().lines().filter { it.isNotBlank() }
            if (saved.isNotEmpty()) {
                val urls = saved.take(restoreCap)
                urls.forEachIndexed { i, u -> newTab(u, defer = i != urls.lastIndex, select = i == urls.lastIndex) }
            }
        } finally {
            sessionRestored = true
        }
    }

    fun onPause() {
        snapshotInlineBrowserWatch(tabs.getOrNull(current))
        runCatching { CookieManager.getInstance().flush() }
        saveSession(immediate = true)
        save()
        if (MemoryWatchdog.isTightMemory(act) || tabs.count { it.web != null } > (if (PerfTier.low) 2 else 6)) {
            hibernateIdleTabs(forceAggressive = MemoryWatchdog.isTightMemory(act))
        }
    }

    fun initialize(intentUrl: String?) {
        if (!intentUrl.isNullOrBlank()) newTab(intentUrl)
        else if (tabs.isEmpty()) newTab()
    }


    fun notify(text: String) {
        snack = Snack(System.currentTimeMillis(), text)
        // small confirmation tick for every toast (link copied, download started ...)
        Haptics.fire(null, Hx.TICK)
    }

    /** Accent used by the chrome. */
    val effectiveAccent: Int get() = accent

    // ── Theme / dark websites ────────────────────────────────────────────────

    private fun isSystemDark(): Boolean =
        (act.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    fun effectiveDarkTheme(): Boolean = when (themeMode) {
        ThemeModes.LIGHT -> false
        ThemeModes.DARK -> true
        else -> isSystemDark()
    }

    fun darkWebEnabled(darkTheme: Boolean = effectiveDarkTheme()): Boolean {
        @Suppress("UNUSED_EXPRESSION")
        darkTheme
        return darkWeb != DarkWebModes.OFF
    }

    private fun hostOf(url: String?): String =
        runCatching { android.net.Uri.parse(url.orEmpty()).host }.getOrNull().orEmpty()

    fun isDarkOffHost(host: String?): Boolean {
        val k = DarkEngine.hostKey(host)
        return k.isNotEmpty() && darkOffHosts.any { k == it || k.endsWith(".$it") }
    }

    fun isDarkOnHost(host: String?): Boolean {
        val k = DarkEngine.hostKey(host)
        return k.isNotEmpty() && darkOnHosts.any { k == it || k.endsWith(".$it") }
    }

    /** Dark mode active for this address (respects global switch + per-site override; Private tabs use RAM-only overrides). */
    fun darkOnFor(url: String?, tab: Tab? = null): Boolean {
        if (tab != null && tab.incognito && tab.privateDarkOverride != null) return tab.privateDarkOverride == true
        val h = hostOf(url)
        return if (darkWebEnabled()) !isDarkOffHost(h) else isDarkOnHost(h)
    }

    private fun darkCfgJsonForHost(host: String?, tab: Tab? = null): String {
        val handsOff = isHandsOffHost(host)
        val siteDark = if (tab != null && tab.incognito && tab.privateDarkOverride != null) {
            tab.privateDarkOverride == true
        } else {
            if (darkWebEnabled()) !isDarkOffHost(host) else isDarkOnHost(host)
        }
        val nativeDark = siteDark && !handsOff && DarkEngine.isNativeHost(host)
        val on = siteDark && !handsOff
        val light = !siteDark && !handsOff
        return "{\"on\":$on,\"light\":$light,\"nativeDark\":$nativeDark}"
    }

    fun toggleDarkForSite(tab: Tab) {
        val key = DarkEngine.hostKey(hostOf(tab.url))
        if (key.isEmpty()) return
        val nowDark: Boolean
        if (tab.incognito) {
            nowDark = !darkOnFor(tab.url, tab)
            tab.privateDarkOverride = nowDark
        } else {
            if (darkWebEnabled()) {
                darkOffHosts = if (key in darkOffHosts) darkOffHosts - key else darkOffHosts + key
            } else {
                darkOnHosts = if (key in darkOnHosts) darkOnHosts - key else darkOnHosts + key
            }
            save()
            nowDark = darkOnFor(tab.url, tab)
        }
        tab.web?.setBackgroundColor(if (nowDark) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt())
        refreshDarkEngine()
        if (DarkEngine.needsReloadOnFlip(key) && tab.url.startsWith("http", true)) {
            reloadForThemeChange(tab)
        }
        notify(if (nowDark) "Dark mode on for $key" else "Dark mode off for $key")
    }

    /** Sends ~70-byte fast config push first; falls back to full injection ONLY if DarkEngine wasn't loaded yet. */
    private fun pushDarkConfig(view: WebView, url: String, tab: Tab? = null) {
        if (!url.startsWith("http", true) || isHandsOffHost(url)) return
        val cfgJson = darkCfgJsonForHost(hostOf(url), tab)
        if (hasDocStartScript) {
            view.evaluateJavascript(DarkEngine.fastApplyJs(cfgJson)) { res ->
                if (res != "1" && runCatching { view.url }.getOrNull() == url) {
                    runCatching { view.evaluateJavascript(DarkEngine.applyJs(cfgJson), null) }
                }
            }
        } else {
            view.evaluateJavascript(DarkEngine.applyJs(cfgJson), null)
        }
    }

    /** Live push of the exact dark/light config into every open page (works even if bridge wasn't attached yet). */
    fun refreshDarkEngine() {
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            val u = runCatching { w.url }.getOrNull()?.takeIf { it.startsWith("http", true) } ?: t.url
            pushDarkConfig(w, u, t)
        }
    }

    /** Page config asked by the document-start engine (runs on a WebView thread). */
    private inner class DarkBridge(private val tab: Tab) {
        @android.webkit.JavascriptInterface
        fun cfg(host: String?): String = darkCfgJsonForHost(host, tab)
    }

    /** Safari-style Hide Distracting Items bridge (document-start CSS + live element picker callbacks). */
    private inner class DistractionBridge(private val tab: Tab) {
        @android.webkit.JavascriptInterface
        fun css(host: String?): String = distractions.cssFor(host, tab.incognito)

        @android.webkit.JavascriptInterface
        fun onSelect(canExpand: Boolean, canShrink: Boolean) {
            act.runOnUiThread {
                val sess = distractionSession ?: return@runOnUiThread
                if (sess.tabId != tab.id) return@runOnUiThread
                sess.canExpand = canExpand
                sess.canShrink = canShrink
                sess.hudVisible = true
            }
        }

        @android.webkit.JavascriptInterface
        fun onClearSelection() {
            act.runOnUiThread {
                val sess = distractionSession ?: return@runOnUiThread
                if (sess.tabId != tab.id) return@runOnUiThread
                sess.canExpand = false
                sess.canShrink = false
            }
        }

        @android.webkit.JavascriptInterface
        fun onHide(selector: String?, label: String?, isModal: Boolean) {
            val sel = selector?.trim().orEmpty()
            if (sel.isEmpty()) return
            act.runOnUiThread {
                val liveUrl = runCatching { tab.web?.url }.getOrNull()?.takeIf { it.startsWith("http", true) } ?: tab.url
                val host = distractions.hostKey(hostOf(liveUrl))
                if (host.isEmpty()) return@runOnUiThread
                val added = distractions.add(
                    host = host,
                    item = HiddenItem(selector = sel, label = label?.take(48).orEmpty().ifBlank { "Hidden item" }, isModal = isModal),
                    incognito = tab.incognito
                )
                if (added) {
                    distractionSession?.let { sess ->
                        if (sess.tabId == tab.id) {
                            sess.undoStack.add(sel)
                            sess.pulse++
                            sess.hudVisible = true
                        }
                    }
                    syncHiddenItemsToHost(host, tab.incognito)
                }
            }
        }

        @android.webkit.JavascriptInterface
        fun haptic(kind: Int) {
            act.runOnUiThread {
                val hx = when (kind) {
                    1 -> Hx.TICK
                    2 -> Hx.THRESHOLD
                    else -> Hx.TAP
                }
                Haptics.fire(tab.web, hx)
            }
        }
    }

    private fun pushHiddenItemsCss(view: WebView, url: String, tab: Tab) {
        if (!url.startsWith("http", true) || isHandsOffHost(url)) return
        val css = distractions.cssFor(hostOf(url), tab.incognito)
        if (css.isNotEmpty() || !hasDocStartScript) {
            runCatching { view.evaluateJavascript(DistractionEngine.applyCssJs(css), null) }
        }
    }

    private fun syncHiddenItemsToHost(host: String, incognito: Boolean, revealSelector: String? = null) {
        val key = distractions.hostKey(host)
        if (key.isEmpty()) return
        val css = distractions.cssFor(key, incognito)
        val applyJs = DistractionEngine.applyCssJs(css)
        val revealJs = revealSelector?.let { DistractionEngine.revealSelectorJs(it) }
        tabs.forEach { t ->
            if (t.incognito != incognito) return@forEach
            val w = t.web ?: return@forEach
            val u = runCatching { w.url }.getOrNull()?.takeIf { it.startsWith("http", true) } ?: t.url
            if (distractions.hostKey(hostOf(u)) == key) {
                runCatching {
                    w.evaluateJavascript(applyJs, null)
                    if (revealJs != null) w.evaluateJavascript(revealJs, null)
                }
            }
        }
    }

    fun startDistractionMode(tab: Tab) {
        val w = tab.web
        val liveUrl = runCatching { w?.url }.getOrNull()?.takeIf { it.startsWith("http", true) } ?: tab.url
        val host = distractions.hostKey(hostOf(liveUrl))
        if (w == null || tab.isHome || host.isEmpty()) {
            notify("Open a webpage first to hide items")
            return
        }
        if (isHandsOffHost(liveUrl)) {
            notify("Not available on this protected site")
            return
        }
        shotSession?.cancel()
        siteSecurityTab = null
        barVisible = false
        val sess = DistractionSession(tabId = tab.id, host = host, incognito = tab.incognito)
        distractionSession = sess
        runCatching {
            w.evaluateJavascript(DistractionEngine.enterPickerJs(distractions.cssFor(host, tab.incognito)), null)
        }
    }

    fun finishDistractionMode(silent: Boolean = false) {
        val sess = distractionSession ?: return
        distractionSession = null
        barVisible = true
        tabs.firstOrNull { it.id == sess.tabId }?.web?.let { w ->
            runCatching { w.evaluateJavascript("(function(){try{if(window.__axDc&&window.__axDc.stop)window.__axDc.stop();}catch(e){}})()", null) }
        }
        if (!silent) {
            Haptics.fire(null, Hx.SUCCESS)
            val total = distractions.countFor(sess.host, sess.incognito)
            if (sess.undoStack.isNotEmpty()) {
                notify("$total ${if (total == 1) "item" else "items"} hidden on ${sess.host}")
            }
        }
    }

    fun expandDistractionSelection() {
        val sess = distractionSession ?: return
        tabs.firstOrNull { it.id == sess.tabId }?.web?.let { w ->
            runCatching { w.evaluateJavascript("(function(){try{if(window.__axDc)window.__axDc.expand();}catch(e){}})()", null) }
        }
    }

    fun shrinkDistractionSelection() {
        val sess = distractionSession ?: return
        tabs.firstOrNull { it.id == sess.tabId }?.web?.let { w ->
            runCatching { w.evaluateJavascript("(function(){try{if(window.__axDc)window.__axDc.shrink();}catch(e){}})()", null) }
        }
    }

    fun undoLastHiddenItem() {
        val sess = distractionSession ?: return
        val lastSel = if (sess.undoStack.isNotEmpty()) {
            sess.undoStack.removeAt(sess.undoStack.lastIndex)
        } else {
            distractions.itemsFor(sess.host, sess.incognito).lastOrNull()?.selector ?: return
        }
        if (distractions.remove(sess.host, lastSel, sess.incognito)) {
            Haptics.fire(null, Hx.TOGGLE_OFF)
            syncHiddenItemsToHost(sess.host, sess.incognito, revealSelector = lastSel)
            notify("Item restored · hold Undo to reset all")
        }
    }

    fun revertHiddenItem(host: String, selector: String, incognito: Boolean) {
        val key = distractions.hostKey(host)
        if (distractions.remove(key, selector, incognito)) {
            distractionSession?.let { sess ->
                if (sess.host == key && sess.incognito == incognito) sess.undoStack.remove(selector)
            }
            Haptics.fire(null, Hx.TOGGLE_OFF)
            syncHiddenItemsToHost(key, incognito, revealSelector = selector)
            notify("Item restored")
        }
    }

    fun restoreAllHiddenItems(host: String, incognito: Boolean) {
        val key = distractions.hostKey(host)
        val existing = distractions.itemsFor(key, incognito)
        val count = distractions.clearHost(key, incognito)
        if (count > 0) {
            distractionSession?.let { sess ->
                if (sess.host == key && sess.incognito == incognito) sess.undoStack.clear()
            }
            Haptics.fire(null, Hx.TOGGLE_OFF)
            syncHiddenItemsToHost(key, incognito, revealSelector = existing.joinToString(",") { it.selector })
            notify("Restored $count hidden ${if (count == 1) "item" else "items"} on $key")
        }
    }

    fun clearAllHiddenItems() {
        val hosts = distractions.allPersistentEntries().map { it.first }
        distractions.clearAll()
        distractionSession?.undoStack?.clear()
        Haptics.fire(null, Hx.TOGGLE_OFF)
        hosts.forEach { h -> syncHiddenItemsToHost(h, false) }
        notify("All hidden items restored")
    }

    /** Enables Android Credential Manager / WebAuthn Passkeys when supported by the installed WebView/AndroidX runtime. */
    private fun enablePasskeysIfSupported(ws: WebSettings) {
        runCatching {
            val featCls = WebViewFeature::class.java
            val isSup = featCls.getMethod("isFeatureSupported", String::class.java)
            if (isSup.invoke(null, "WEB_AUTHENTICATION") == true) {
                val compatCls = WebSettingsCompat::class.java
                val setter = compatCls.getMethod("setWebAuthenticationSupport", WebSettings::class.java, Int::class.javaPrimitiveType)
                // 2 = SUPPORT_FOR_APP_AND_WEB (delegates WebAuthn passkeys to Android Credential Manager)
                setter.invoke(null, ws, 2)
            }
        }
    }

    /** Secure WebView bridge for username/password focus (autofill bar) and form submission (save prompt). */
    private inner class PassBridge(private val tab: Tab) {
        @android.webkit.JavascriptInterface
        fun onLoginFieldFocus(host: String?, kind: Int) {
            @Suppress("UNUSED_EXPRESSION")
            host
            act.runOnUiThread {
                if (live !== this@BrowserState) return@runOnUiThread
                if (!PasswordVault.autofillEnabled(act)) return@runOnUiThread
                val liveUrl = runCatching { tab.web?.url }.getOrNull()?.takeIf { it.isNotBlank() } ?: tab.url
                // Never trust JS-reported host (blocks cross-origin iframe credential phishing on streaming sites!)
                val isHttps = liveUrl.startsWith("https://", true)
                val h = PasswordVault.canonicalHost(liveUrl)
                if (h.isEmpty() || isHandsOffHost(h) || (!isHttps && !isPrivateOrLocalHost(h))) return@runOnUiThread
                val matches = PasswordVault.forHost(act, h)
                val isNew = kind == 2
                val isPw = kind >= 1
                // On username/email fields, only pop the bar if we have saved logins for this site (avoids search-box noise).
                // On password fields, always show saved logins + Vault picker + Strong password generator!
                if (!isPw && matches.isEmpty()) return@runOnUiThread
                autofillBanner = AutofillBannerState(tab.id, h, isNew, matches, focusKind = kind)
            }
        }

        @android.webkit.JavascriptInterface
        fun onPasswordFocus(host: String?, isNewPassword: Boolean) {
            onLoginFieldFocus(host, if (isNewPassword) 2 else 1)
        }

        @android.webkit.JavascriptInterface
        fun onCredentialSubmit(host: String?, url: String?, username: String?, password: String?) {
            @Suppress("UNUSED_EXPRESSION")
            host
            act.runOnUiThread {
                if (live !== this@BrowserState) return@runOnUiThread
                if (tab.incognito || !PasswordVault.saveEnabled(act)) return@runOnUiThread
                val pw = password.orEmpty()
                if (pw.length < 3) return@runOnUiThread
                val liveUrl = runCatching { tab.web?.url }.getOrNull()?.takeIf { it.isNotBlank() } ?: tab.url
                val h = PasswordVault.canonicalHost(liveUrl)
                if (h.isEmpty() || isHandsOffHost(h) || h in PasswordVault.neverSaveHosts(act)) return@runOnUiThread
                val user = username.orEmpty().trim()
                val existing = PasswordVault.forHost(act, h)
                val sameExact = existing.any { it.username.equals(user, true) && it.password == pw }
                if (sameExact) return@runOnUiThread
                val isUpdate = user.isNotEmpty() && existing.any { it.username.equals(user, true) }
                autofillBanner = null
                pendingPasswordSave = PendingPasswordPrompt(
                    tabId = tab.id,
                    host = h,
                    url = url?.takeIf { it.startsWith("http", true) } ?: tab.url,
                    username = user,
                    password = pw,
                    isUpdate = isUpdate
                )
            }
        }
    }

    fun isVaultRecentlyUnlocked(): Boolean =
        (android.os.SystemClock.uptimeMillis() - lastPassUnlockAt) <= 90_000L

    fun markVaultUnlocked() {
        lastPassUnlockAt = android.os.SystemClock.uptimeMillis()
    }

    fun autofillCredential(tabId: Int, cred: SavedCredential, bypassBio: Boolean = false) {
        val t = tabs.firstOrNull { it.id == tabId } ?: return
        val w = t.web ?: return
        fun doFill() {
            autofillBanner = null
            quickVaultTabId = null
            runCatching {
                w.evaluateJavascript(PasswordVault.fillScript(cred.username, cred.password)) { raw ->
                    val r = raw?.trim('"').orEmpty()
                    val msg = when (r) {
                        "both" -> "Filled login for ${cred.host}"
                        "user" -> "Filled username for ${cred.host}"
                        "pass" -> "Filled password for ${cred.host}"
                        else -> "Tap a login field first, then fill"
                    }
                    notify(msg)
                }
            }
        }
        val needBio = !bypassBio && PasswordVault.bioForAutofill(act) && DeviceAuth.isAvailable(act) && !isVaultRecentlyUnlocked()
        if (needBio) {
            DeviceAuth.verify(act, "Autofill password", "${cred.host} · ${cred.username.ifBlank { "Saved login" }}") { ok ->
                if (ok) {
                    markVaultUnlocked()
                    doFill()
                }
            }
        } else {
            doFill()
        }
    }

    fun openQuickVaultPicker(tabId: Int) {
        val needBio = PasswordVault.bioForAutofill(act) && DeviceAuth.isAvailable(act) && !isVaultRecentlyUnlocked()
        if (needBio) {
            DeviceAuth.verify(act, "Unlock Passwords", "Authenticate to pick a saved login") { ok ->
                if (ok) {
                    markVaultUnlocked()
                    quickVaultTabId = tabId
                }
            }
        } else {
            quickVaultTabId = tabId
        }
    }

    fun suggestAndFillStrongPassword(tabId: Int) {
        val t = tabs.firstOrNull { it.id == tabId } ?: return
        val w = t.web ?: return
        val pw = PasswordVault.generate(20)
        autofillBanner = null
        quickVaultTabId = null
        runCatching { w.evaluateJavascript(PasswordVault.fillGeneratedScript(pw), null) }
        copySecret(pw, "Strong password")
        if (!t.incognito && PasswordVault.saveEnabled(act)) {
            val h = PasswordVault.canonicalHost(t.url)
            if (h.isNotEmpty() && h !in PasswordVault.neverSaveHosts(act)) {
                pendingPasswordSave = PendingPasswordPrompt(t.id, h, t.url, "", pw, isUpdate = false)
            }
        }
    }

    fun confirmSavePasswordPrompt(p: PendingPasswordPrompt) {
        pendingPasswordSave = null
        if (PasswordVault.upsert(act, p.host, p.url, p.username, p.password)) {
            notify(if (p.isUpdate) "Password updated in vault" else "Password saved to encrypted vault")
        } else {
            notify("Could not save password")
        }
    }

    fun neverSavePasswordPrompt(p: PendingPasswordPrompt) {
        pendingPasswordSave = null
        PasswordVault.addNeverSaveHost(act, p.host)
        notify("Won't save passwords for ${p.host}")
    }

    /** Keeps Chromium's algorithmic darkener OFF once on WebView creation so DarkEngine v7 has sole control. */
    private fun disableAlgorithmicDarkening(web: WebView) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(web.settings, false)
            } else {
                @Suppress("DEPRECATION")
                WebSettingsCompat.setForceDark(web.settings, WebSettingsCompat.FORCE_DARK_OFF)
            }
        }
    }

    /** Clean no-cache reload sending `Sec-CH-Prefers-Color-Scheme: light|dark` so server-themed sites switch instantly. */
    private fun reloadForThemeChange(tab: Tab) {
        val w = tab.web ?: return
        val liveUrl = runCatching { w.url }.getOrNull()?.takeIf { it.startsWith("http", true) }
            ?: tab.url.takeIf { it.startsWith("http", true) }
            ?: return
        if (isHandsOffHost(liveUrl)) return
        val siteDark = darkOnFor(liveUrl, tab)
        tab.loadedDarkWeb = siteDark
        tab.freshReloadOnce = true
        w.stopLoading()
        w.setBackgroundColor(if (siteDark) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt())
        runCatching { w.settings.cacheMode = WebSettings.LOAD_NO_CACHE }
        val hdr = HashMap<String, String>()
        hdr["Cache-Control"] = "no-cache"
        hdr["Pragma"] = "no-cache"
        hdr["Sec-CH-Prefers-Color-Scheme"] = if (siteDark) "dark" else "light"
        if (dnt) hdr["DNT"] = "1"
        AppLang.webHeader()?.let { hdr["Accept-Language"] = it }
        w.loadUrl(liveUrl, hdr)
    }

    /**
     * Called by the theme and by [setDarkWebMode] whenever light/dark changes.
     * Keeps every live WebView's background, native darkening, and DarkEngine in sync,
     * and cleanly reloads server-themed pages (YouTube, Google, GitHub, Reddit, Wikipedia)
     * with the matching `Sec-CH-Prefers-Color-Scheme` header so nothing stays stuck in dark mode.
     */
    fun syncWebTheme(darkTheme: Boolean, forceReloadActive: Boolean = false) {
        val darkEnabled = darkWebEnabled(darkTheme)
        val themeChanged = lastDarkTheme != null && lastDarkTheme != darkTheme
        val webChanged = lastDarkWeb != null && lastDarkWeb != darkEnabled
        lastDarkTheme = darkTheme
        lastDarkWeb = darkEnabled
        val activeTab = tabs.getOrNull(current)
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            val siteDark = darkOnFor(t.url, t)
            w.setBackgroundColor(if (siteDark) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt())
        }
        refreshDarkEngine()
        if (themeChanged || webChanged || forceReloadActive) {
            if (activeTab != null && !activeTab.isHome && activeTab.url.startsWith("http", true) &&
                !isHandsOffHost(activeTab.url) && DarkEngine.needsReloadOnFlip(hostOf(activeTab.url))
            ) {
                reloadForThemeChange(activeTab)
            }
        }
    }

    /** Switches smart Dark websites ON (auto-detects dark sites, darkens light sites) or OFF. */
    fun setDarkWebMode(mode: Int) {
        val prev = darkWebEnabled()
        darkWeb = if (mode == DarkWebModes.OFF) DarkWebModes.OFF else DarkWebModes.ON
        val now = darkWebEnabled()
        save()
        applySettings()
        syncWebTheme(effectiveDarkTheme(), forceReloadActive = prev != now)
        notify(if (now) "Dark websites on (auto)" else "Dark websites off")
    }

    // ── Tabs & Instant WebView Engine Pre-Warm ───────────────────────────────
    /**
     * Pre-warms Chromium's WebView process + CookieManager + 1 spare AurexWebView right after Frame 1
     * so the very first webpage opens with 0ms Chromium cold-start latency!
     */
    fun prewarmWebViewEngine() {
        if (webEngineWarmed || act.isFinishing || act.isDestroyed) return
        webEngineWarmed = true
        runCatching { CookieManager.getInstance() }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.START_SAFE_BROWSING)) {
            runCatching { WebViewCompat.startSafeBrowsing(act.applicationContext) {} }
        }
        if (!PerfTier.low && spareWebView == null && tabs.none { it.web != null }) {
            runCatching {
                spareWebView = AurexWebView(act).apply {
                    backgroundMediaActive = false
                    sniffEnabled = false
                }
            }
        }
    }

    /** Ensures a tab has a live WebView (waking it seamlessly if it was hibernated to save RAM). */
    private fun wakeWeb(tab: Tab): WebView {
        tab.web?.let { return it }
        val w = createWeb(tab)
        tab.web = w
        installEarlyScript(tab)
        return w
    }

    /**
     * Keeps ONLY the active tab (and any actively playing media tab) at foreground renderer priority;
     * pauses idle background tabs so JS timers & animations never drain CPU/battery on low-end phones.
     */
    @Volatile private var appInBackground = false

    /** Applies the Background Playback toggle immediately across all open tabs without requiring reload. */
    fun updateBackgroundPlay(enabled: Boolean) {
        backgroundPlay = enabled
        save()
        val bgOffFlag = if (enabled) "false" else "true"
        val cur = tabs.getOrNull(current)
        val splitSec = splitSecondaryTab
        if (!enabled && miniPipTabId >= 0) {
            exitMiniPip(returnToTab = false, pauseVideo = true)
        }
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            val aw = w as? AurexWebView
            val inVisiblePip = pipMode && t === cur
            val visibleNow = (t === cur) || (t === splitSec) || inVisiblePip
            runCatching {
                w.evaluateJavascript(
                    "(function(){try{window.__aurexBgOff=$bgOffFlag;" +
                        (if (!enabled) "window.__aurexBgTransitionUntil=0;" else "window.__lqNoBg=false;") +
                        "}catch(e){}})()",
                    null
                )
            }
            if (!enabled) {
                if (!inVisiblePip) aw?.backgroundMediaActive = false
                if (!visibleNow && (t.videoPlaying || t.audioPlaying || aw?.isMediaPlaying == true)) {
                    pauseTabMedia(t)
                }
            } else {
                if (t.videoPlaying || t.audioPlaying) aw?.backgroundMediaActive = true
                val u = t.url
                if (u.contains("youtube.com") || u.contains("youtu.be") || u.contains("youtube-nocookie.com")) {
                    runCatching {
                        w.evaluateJavascript(YT_BACKGROUND_JS, null)
                        w.evaluateJavascript(AUREX_YT_VISIBILITY_JS, null)
                    }
                }
            }
        }
        if (!enabled) {
            BrowserMediaService.live?.dismissNow()
        }
        syncTabActivity()
    }

    /** Called from MainActivity.onResume(): restores foreground WebView state & clears background pause latch. */
    fun onAppForegrounded() {
        appInBackground = false
        tabs.getOrNull(current)?.web?.evaluateJavascript(
            "(function(){try{window.__lqNoBg=false;window.__aurexBgOff=${!backgroundPlay};}catch(e){}})()",
            null
        )
        syncTabActivity()
    }

    /** Called from MainActivity.onUserLeaveHint() when neither PiP nor Background Playback is enabled. */
    fun pauseActiveMediaForBackground() {
        if (backgroundPlay || pipMode || pipEntering) return
        tabs.forEach { t ->
            if (OnlineVideoPip.ownsTab(t.id)) return@forEach
            val aw = t.web as? AurexWebView
            if (t.videoPlaying || t.audioPlaying || aw?.backgroundMediaActive == true || aw?.isMediaPlaying == true) {
                pauseTabMedia(t)
            }
        }
        if (miniPipTabId >= 0) {
            miniPipPlaying = false
            miniPipBuffering = false
        }
        BrowserMediaService.live?.dismissNow()
    }

    fun syncTabActivity() {
        val active = tabs.getOrNull(current)
        val now = System.currentTimeMillis()
        active?.lastUsedMs = now
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            val splitSec = splitSecondaryTab
            val miniPip = miniPipTab
            val bgMediaKept = backgroundPlay && (
                t.videoPlaying || t.videoPaused || t.audioPlaying || t.audioPaused ||
                (t === mediaTab) || ((w as? AurexWebView)?.backgroundMediaActive == true)
            )
            val keepAwake = (t === active) || (t === splitSec) || (t === miniPip) || OnlineVideoPip.ownsTab(t.id) || bgMediaKept
            runCatching {
                if (keepAwake) {
                    w.onResume()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                    }
                } else {
                    w.onPause()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, true)
                    }
                }
            }
        }
    }

    /** Called from MainActivity.onStop(): pauses all non-media WebViews AND halts media when Background Playback is OFF. */
    fun onAppBackgrounded(keepMedia: Boolean) {
        appInBackground = true
        if (!keepMedia) {
            if (miniPipTabId >= 0) {
                miniPipPlaying = false
                miniPipBuffering = false
            }
            BrowserMediaService.live?.dismissNow()
        }
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            val aw = w as? AurexWebView
            val isSysPipOwner = (pipMode || pipEntering) && t === tabs.getOrNull(current)
            val isOnlineHubPip = OnlineVideoPip.ownsTab(t.id)
            val activeMedia = isOnlineHubPip || (keepMedia && (
                isSysPipOwner ||
                (backgroundPlay && (t.videoPlaying || t.audioPlaying || t === mediaTab || t.id == miniPipTabId || aw?.backgroundMediaActive == true)) ||
                (!backgroundPlay && isSysPipOwner)
            ))
            if (!activeMedia) {
                val hadMedia = t.videoPlaying || t.audioPlaying || aw?.backgroundMediaActive == true || aw?.isMediaPlaying == true
                if (hadMedia) {
                    pauseTabMedia(t)
                    // Give Chromium's renderer IPC ~120ms to execute video.pause() cleanly before suspending JS timers!
                    w.postDelayed({
                        if (appInBackground && t.web === w) {
                            runCatching {
                                w.onPause()
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, true)
                                }
                            }
                        }
                    }, 120L)
                } else {
                    runCatching {
                        w.onPause()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, true)
                        }
                    }
                }
            }
        }
    }

    /**
     * LRU Tab Hibernation: frees idle background WebViews past the device's RAM tier budget
     * (LOW: 3 live, BALANCED: 6 live, HIGH: 12 live) while keeping title, URL, and favicon intact.
     * Switching back to a hibernated tab transparently wakes and reloads it.
     */
    fun hibernateIdleTabs(forceAggressive: Boolean = false) {
        val tightMem = forceAggressive || MemoryWatchdog.isTightMemory(act)
        val limit = when (PerfTier.tier) {
            PerfTier.TIER_LOW -> if (tightMem) 1 else 2
            PerfTier.TIER_BALANCED -> if (tightMem) 2 else 5
            else -> if (tightMem) 4 else 10
        }
        val active = tabs.getOrNull(current)
        val liveCount = tabs.count { it.web != null }
        val staleCutoffMs = System.currentTimeMillis() - (if (PerfTier.low || tightMem) 4L * 60_000L else 12L * 60_000L)
        if (liveCount <= limit && !tightMem) return

        val splitSec = splitSecondaryTab
        val miniPip = miniPipTab
        val candidates = tabs.filter { t ->
            val w = t.web
            w != null &&
                t !== active &&
                t !== splitSec &&
                t !== miniPip &&
                !OnlineVideoPip.ownsTab(t.id) &&
                t !== mediaTab &&
                !t.videoPlaying &&
                !t.videoPaused &&
                !t.audioPlaying &&
                !t.audioPaused &&
                (w as? AurexWebView)?.backgroundMediaActive != true &&
                shotSession?.owns(w) != true &&
                distractionSession?.tabId != t.id
        }.sortedBy { it.lastUsedMs }

        var toFree = (liveCount - limit).coerceAtLeast(0)
        for (t in candidates) {
            val isStale = tightMem && t.lastUsedMs in 1L until staleCutoffMs
            if (toFree <= 0 && !isStale) break
            val w = t.web ?: continue
            if (t.url.isNotBlank() && t.pendingUrl == null) {
                t.pendingUrl = t.url
            }
            earlyScriptSigs.remove(t.id); earlyHandles.remove(t.id)?.remove()
            t.media.clear(); t.videoSrcs.clear(); t.mediaRef.clear()
            t.hlsUrls.clear(); t.hlsMasterUrls.clear(); t.hlsDuration.clear(); t.hlsOrder.clear(); synchronized(t.hlsText) { t.hlsText.clear() }
            synchronized(t.subUrls) { t.subUrls.clear() }; synchronized(t.ytSubPayloads) { t.ytSubPayloads.clear() }
            t.web = null
            runCatching {
                (w as? AurexWebView)?.onBackdropDirty = null
                (w.parent as? ViewGroup)?.removeView(w)
                w.stopLoading()
                w.onPause()
                w.destroy()
            }
            toFree--
        }
    }

    private fun onActiveTabChanged() {
        val active = tabs.getOrNull(current) ?: return
        if (distractionSession != null && distractionSession?.tabId != active.id) {
            finishDistractionMode(silent = true)
        }
        if (active.id == miniPipTabId) {
            exitMiniPip(returnToTab = false, pauseVideo = false)
        }
        active.lastUsedMs = System.currentTimeMillis()
        ensureLoaded(active)
        if (!active.isHome && active.url.startsWith("http", true) && !isHandsOffHost(active.url)) {
            if (active.loadedDesktop != null && active.loadedDesktop != desktopOnFor(active.url, active)) {
                reloadForDesktopChange(active)
            } else if (active.loadedDarkWeb != null && active.loadedDarkWeb != darkOnFor(active.url, active) &&
                DarkEngine.needsReloadOnFlip(hostOf(active.url))
            ) {
                reloadForThemeChange(active)
            }
        }
        syncTabActivity()
        hibernateIdleTabs(forceAggressive = false)
        saveSession()
    }

    fun onMemoryPressure(aggressive: Boolean) {
        if (aggressive) blocker.trimCache()
        act.runOnUiThread {
            if (live !== this) return@runOnUiThread
            if (aggressive) {
                spareWebView?.let { sw -> runCatching { sw.destroy() } }
                spareWebView = null
            }
            val curId = tabs.getOrNull(current)?.id
            for (t in tabs) {
                if (aggressive || t.id != curId) {
                    synchronized(t.hlsText) { t.hlsText.clear() }
                    synchronized(t.ytSubPayloads) { t.ytSubPayloads.clear() }
                }
            }
            hibernateIdleTabs(forceAggressive = aggressive)
            syncTabActivity()
        }
    }

    fun newTab(url: String = "", incognito: Boolean = false, defer: Boolean = false, select: Boolean = true): Tab {
        if (tabs.size >= 60) {
            notify("Tab limit reached · close a tab first")
            return tabs.getOrElse(current) { tabs.first() }
        }
        val prevActive = if (select) tabs.getOrNull(current) else null
        val t = Tab(nextTabId++, incognito)
        // Cold-start optimization: blank Start Page tabs are 100% Compose and stay WebView-free until first navigation!
        if (!defer && url.isNotBlank()) {
            wakeWeb(t)
        }
        tabs.add(t)
        if (select) {
            autoMiniPipOnLeave(prevActive, t)
            current = tabs.lastIndex
        }
        if (url.isNotBlank()) {
            if (defer) {
                t.pendingUrl = url
                t.url = url
                t.title = hostOf(url)
            } else load(t, url)
        }
        if (select) {
            barVisible = true
            syncTabActivity()
            hibernateIdleTabs(forceAggressive = false)
        }
        return t
    }

    /** Opens a new tab following the user's configured [newTabBehavior] (Start page, Search ready, or Custom URL). */
    fun openUserNewTab(incognito: Boolean = false): Tab {
        val custom = newTabCustomUrl.trim()
        return when {
            !incognito && newTabBehavior == NewTabModes.CUSTOM_URL && custom.isNotEmpty() ->
                newTab(custom, incognito = false, defer = false, select = true)
            newTabBehavior == NewTabModes.SEARCH_READY -> {
                val nt = newTab("", incognito = incognito, defer = false, select = true)
                editTabId = nt.id
                nt
            }
            else -> newTab("", incognito = incognito, defer = false, select = true)
        }
    }

    /** Wakes a restored or hibernated tab the first time it is shown. */
    fun ensureLoaded(tab: Tab) {
        if (tab.incognito && privateNeedsAuth()) return
        tab.lastUsedMs = System.currentTimeMillis()
        if (tab.web == null && (!tab.isHome || tab.pendingUrl != null)) {
            wakeWeb(tab)
        }
        val u = tab.pendingUrl ?: return
        tab.pendingUrl = null
        load(tab, u)
    }

    /** Safely reloads [tab], recreating the WebView transparently if it was hibernated or recovered from a crash. */
    fun reloadTab(tab: Tab) {
        tab.error = null
        val w = tab.web
        if (w != null) {
            runCatching { w.reload() }
        } else {
            val target = tab.pendingUrl ?: tab.url
            if (target.isNotBlank()) {
                tab.pendingUrl = null
                load(tab, target)
            }
        }
    }

    /** (Re)installs the scripts that must run before the page's own: touch fix + H.264 for YouTube. */
    private val hasDocStartScript: Boolean by lazy {
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
    }

    /** Fast O(1) suffix filter on IO thread: skips media-sniff regexes for JS/CSS/image/font assets. */
    private fun isStaticNonMediaUrl(url: String): Boolean {
        val q = url.indexOf('?')
        val h = url.indexOf('#')
        val end = when {
            q >= 0 && h >= 0 -> minOf(q, h)
            q >= 0 -> q
            h >= 0 -> h
            else -> url.length
        }
        val dot = url.lastIndexOf('.', end - 1)
        if (dot < 0 || end - dot > 6) return false
        return when (url.substring(dot + 1, end).lowercase()) {
            "js", "mjs", "css", "png", "jpg", "jpeg", "webp", "gif", "svg", "ico",
            "woff", "woff2", "ttf", "otf", "eot", "json", "map", "wasm" -> true
            else -> false
        }
    }

    private fun installEarlyScript(tab: Tab) {
        val w = tab.web ?: return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val h264 = !SiteQualityPrefs.needsHiResCodecs(act)
        val desk = desktopOnFor(tab.url, tab)
        val floatBot = overlayToolbar && !barTop
        val slowNet = networkAware && NetworkAdvisor.isSlowOrDataSaver(act)
        val langJs = AppLang.webScript()
        val sig = "$h264|$desk|$floatBot|$slowNet|$adblock|$popupBlock|$smartGuard|$gpcEnabled|$fingerprintShield|${blocker.ruleCount}|${langJs.hashCode()}"
        if (earlyHandles.containsKey(tab.id) && earlyScriptSigs[tab.id] == sig) return
        runCatching {
            earlyHandles.remove(tab.id)?.remove()
            earlyHandles[tab.id] = WebViewCompat.addDocumentStartJavaScript(
                w,
                earlyScript(h264, desk, floatBot, slowNet, adEarlyScripts() + langJs),
                setOf("*")
            )
            earlyScriptSigs[tab.id] = sig
        }
    }

    /** The person picked a website language (the page scripts are renewed by AppLang's listener): say when it applies. */
    fun applyWebLanguage() {
        notify("Website language set · applies to pages you open next")
    }

    /** Document-start scripts for ad / popup protection (empty when both are off). */
    private fun adEarlyScripts(): String {
        val sb = StringBuilder()
        if (adblock) sb.append(AdBlocker.NET_GUARD_JS).append(AdBlocker.ANTI_ADBLOCK_JS).append(AdBlocker.YT_PRUNE_JS).append(blocker.genericScript())
        if ((popupBlock || adblock) && smartGuard) sb.append("\n;").append(AdBlocker.POPUP_GUARD_JS)
        if (gpcEnabled) sb.append("\n;").append(PrivacyScripts.GPC_JS)
        if (fingerprintShield) sb.append("\n;").append(PrivacyScripts.FINGERPRINT_SHIELD_JS)
        return sb.toString()
    }

    private fun destroyTabWeb(t: Tab) {
        val w = t.web ?: return
        t.web = null
        runCatching {
            (w as? AurexWebView)?.onBackdropDirty = null
            (w.parent as? ViewGroup)?.removeView(w)
            w.stopLoading()
            w.onPause()
            w.destroy()
        }
    }

    private fun recordClosedTab(t: Tab) {
        if (t.incognito || !t.url.startsWith("http", true)) return
        recentlyClosed.removeAll { it.url == t.url }
        recentlyClosed.add(0, ClosedTab(t.url, t.title.ifBlank { hostOf(t.url) }, System.currentTimeMillis(), t.groupId))
        while (recentlyClosed.size > 20) recentlyClosed.removeAt(recentlyClosed.lastIndex)
        saveTabMeta()
    }

    fun closeTab(index: Int, recordHistory: Boolean = true) {
        if (index !in tabs.indices) return
        val t = tabs[index]
        if (OnlineVideoPip.ownsTab(t.id)) {
            OnlineVideoPip.close(pauseVideo = true, dismissCard = true)
        }
        val wasCurrent = index == current
        val wasSplitSec = t.id == splitTabId
        val prevSplitSec = splitSecondaryTab
        if (recordHistory && !t.hiddenPopup) recordClosedTab(t)
        if (linkMenu?.tabId == t.id) linkMenu = null
        earlyScriptSigs.remove(t.id); earlyHandles.remove(t.id)?.let { runCatching { it.remove() } }
        topHosts.remove(t.id)
        cacheFallbackTried.remove(t.id)
        lastProtectedUrl.remove(t.id)
        guard.forget(t.id)
        shotSession?.let { if (it.owns(t.web)) it.cancel() }
        if (distractionSession?.tabId == t.id) finishDistractionMode(silent = true)
        t.media.clear(); t.videoSrcs.clear(); t.mediaRef.clear()
        t.hlsUrls.clear(); t.hlsMasterUrls.clear(); t.hlsDuration.clear(); t.hlsOrder.clear()
        synchronized(t.hlsText) { t.hlsText.clear() }; synchronized(t.subUrls) { t.subUrls.clear() }; synchronized(t.ytSubPayloads) { t.ytSubPayloads.clear() }
        destroyTabWeb(t)
        tabs.removeAt(index)
        if (t.id == browserReturnTabId) { browserReturnTabId = -1; promotedFromMiniPip = false }
        if (t.id == miniPipTabId) { miniPipTabId = -1; miniPipAudioOnly = false; miniPipHasVideo = true }
        if (wasSplitSec) {
            splitTabId = -1
            splitFocusSecondary = false
        }
        if (tabs.isEmpty()) {
            splitTabId = -1
            splitFocusSecondary = false
            current = 0
            newTab()
        } else if (wasCurrent && prevSplitSec != null && prevSplitSec.id != t.id) {
            // Primary pane closed during split screen -> promote secondary pane cleanly
            val secIdx = tabs.indexOfFirst { it.id == prevSplitSec.id }
            current = if (secIdx >= 0) secIdx else 0
            splitTabId = -1
            splitFocusSecondary = false
        } else if (wasCurrent) {
            // Keep Normal and Private tabs strictly separated on close:
            // - Closing a Normal tab stays in Normal tabs (if it was the last Normal tab, opens a fresh Normal tab).
            // - Closing a Private tab stays in Private tabs (returns to Normal only when no Private tabs remain).
            val opener = if (t.openerId >= 0) tabs.indexOfFirst { it.id == t.openerId && it.incognito == t.incognito } else -1
            val sameModeIndices = tabs.indices.filter { tabs[it].incognito == t.incognito }
            if (opener >= 0) {
                current = opener
            } else if (sameModeIndices.isNotEmpty()) {
                current = sameModeIndices.lastOrNull { it < index } ?: sameModeIndices.first()
            } else if (!t.incognito) {
                // Closed the last Normal tab while Private tabs exist -> create a fresh Normal Start Page!
                current = 0
                newTab("", incognito = false, defer = false, select = true)
            } else {
                // Closed the last Private tab -> return cleanly to Normal tabs & re-lock Private session
                privateUnlocked = false
                distractions.clearPrivate()
                val normalIdx = tabs.indexOfLast { !it.incognito }
                if (normalIdx >= 0) current = normalIdx else newTab("", incognito = false, defer = false, select = true)
            }
            if (tabs.getOrNull(current)?.id == splitTabId) {
                splitTabId = -1
                splitFocusSecondary = false
            }
        } else {
            current = when {
                current > index -> current - 1
                current >= tabs.size -> tabs.lastIndex
                else -> current
            }
            if (tabs.getOrNull(current)?.id == splitTabId) {
                splitTabId = -1
                splitFocusSecondary = false
            }
        }
        syncTabActivity()
        saveSession()
    }

    fun closeAllTabs(includePinned: Boolean = false) {
        shotSession?.cancel()
        linkMenu = null
        qualityPrompt = null
        miniPipTabId = -1
        miniPipAudioOnly = false
        splitTabId = -1
        splitFocusSecondary = false
        if (fullscreen != null) exitFullscreen()
        val toKeep = if (includePinned) emptyList() else tabs.filter { it.pinned }
        val toClose = tabs.filter { it !in toKeep }
        var closedCount = 0
        toClose.forEach { t ->
            recordClosedTab(t)
            earlyScriptSigs.remove(t.id); earlyHandles.remove(t.id)?.let { runCatching { it.remove() } }
            topHosts.remove(t.id)
            guard.forget(t.id)
            destroyTabWeb(t)
            closedCount++
        }
        tabs.clear()
        if (toKeep.isNotEmpty()) {
            tabs.addAll(toKeep)
            current = 0
            ensureLoaded(tabs[0])
            notify("Closed $closedCount tabs · pinned kept")
        } else {
            current = 0
            newTab()
            notify("All tabs closed")
        }
        syncTabActivity()
        saveSession()
    }

    // ── Bulk Multi-Select Tab Actions ────────────────────────────────────────

    fun closeTabs(targets: List<Tab>) {
        if (targets.isEmpty()) return
        val ids = targets.map { it.id }.toHashSet()
        val toRemove = tabs.filter { it.id in ids }
        if (toRemove.isEmpty()) return
        val curTab = tabs.getOrNull(current)
        toRemove.forEach { t ->
            recordClosedTab(t)
            if (linkMenu?.tabId == t.id) linkMenu = null
            if (miniPipTabId == t.id) { miniPipTabId = -1; miniPipAudioOnly = false; miniPipHasVideo = true }
            if (splitTabId == t.id) {
                splitTabId = -1
                splitFocusSecondary = false
            }
            earlyScriptSigs.remove(t.id); earlyHandles.remove(t.id)?.let { runCatching { it.remove() } }
            topHosts.remove(t.id)
            guard.forget(t.id)
            shotSession?.let { if (it.owns(t.web)) it.cancel() }
            destroyTabWeb(t)
        }
        tabs.removeAll { it.id in ids }
        if (tabs.isEmpty()) {
            splitTabId = -1
            splitFocusSecondary = false
            current = 0
            newTab()
        } else {
            val keptCur = if (curTab != null) tabs.indexOfFirst { it.id == curTab.id } else -1
            current = if (keptCur >= 0) keptCur else current.coerceIn(0, tabs.lastIndex)
            if (tabs.getOrNull(current)?.id == splitTabId) {
                splitTabId = -1
                splitFocusSecondary = false
            }
        }
        syncTabActivity()
        saveSession()
        val n = toRemove.size
        notify(if (n == 1) "Tab closed" else "Closed $n tabs")
    }

    fun groupTabs(targets: List<Tab>, groupId: Int?) {
        val valid = targets.filter { !it.incognito }
        if (valid.isEmpty()) return
        valid.forEach { it.groupId = groupId }
        saveSession()
        val gName = groupId?.let { id -> tabGroups.firstOrNull { it.id == id }?.name }
        notify(
            if (gName != null) "Added ${valid.size} ${if (valid.size == 1) "tab" else "tabs"} to $gName"
            else "Removed ${valid.size} ${if (valid.size == 1) "tab" else "tabs"} from group"
        )
    }

    fun pinTabs(targets: List<Tab>, pin: Boolean) {
        if (targets.isEmpty()) return
        targets.forEach { it.pinned = pin }
        saveSession()
        notify(
            if (pin) "Pinned ${targets.size} ${if (targets.size == 1) "tab" else "tabs"}"
            else "Unpinned ${targets.size} ${if (targets.size == 1) "tab" else "tabs"}"
        )
    }

    fun shareTabs(targets: List<Tab>) {
        val urls = targets.mapNotNull { it.url.takeIf { u -> u.startsWith("http", true) } }.distinct()
        if (urls.isEmpty()) {
            notify("No web links to share")
            return
        }
        share(urls.joinToString("\n"))
    }

    // ── Advanced Tab Management (Pin, Groups, Duplicates, Sleep, Auto-Close, Sessions, Split-Screen) ──

    /** Sets or clears a custom display name for [tab] (blank resets back to the page's live title). */
    fun renameTab(tab: Tab, name: String) {
        val clean = name.trim().take(80)
        if (clean == tab.customTitle) return
        tab.customTitle = clean
        saveSession()
        notify(if (clean.isEmpty()) "Tab name reset" else "Tab renamed")
    }

    /** Opens a duplicate of [tab] in the same mode & group right beside it. */
    fun duplicateTab(tab: Tab) {
        val u = tab.url.ifBlank { tab.pendingUrl.orEmpty() }
        val dup = newTab(u, incognito = tab.incognito, defer = false, select = false)
        if (!tab.incognito && tab.groupId != null) dup.groupId = tab.groupId
        if (tab.customTitle.isNotBlank()) dup.customTitle = tab.customTitle
        if (u.isNotBlank() && tab.title.isNotBlank()) dup.title = tab.title
        saveSession()
        notify("Tab duplicated")
    }

    fun togglePinTab(tab: Tab) {
        tab.pinned = !tab.pinned
        notify(if (tab.pinned) "Tab pinned" else "Tab unpinned")
        saveSession()
    }

    fun createTabGroup(name: String, color: Int, icon: String = "folder"): TabGroup {
        val clean = name.trim().ifBlank { "Group ${tabGroups.size + 1}" }.take(24)
        val g = TabGroup(nextGroupId++, clean, color, icon)
        tabGroups.add(g)
        saveSession()
        return g
    }

    fun updateTabGroup(id: Int, name: String, color: Int, icon: String) {
        val idx = tabGroups.indexOfFirst { it.id == id }
        if (idx < 0) return
        val clean = name.trim().ifBlank { tabGroups[idx].name }.take(24)
        tabGroups[idx] = TabGroup(id, clean, color, icon)
        saveSession()
    }

    fun deleteTabGroup(id: Int) {
        tabGroups.removeAll { it.id == id }
        tabs.forEach { if (it.groupId == id) it.groupId = null }
        saveSession()
    }

    fun assignTabToGroup(tab: Tab, groupId: Int?) {
        tab.groupId = groupId
        saveSession()
    }

    /** Automatically groups 2+ ungrouped tabs sharing the same website domain into color-coded groups. */
    fun autoGroupByDomain(incognito: Boolean): Int {
        val byDomain = LinkedHashMap<String, MutableList<Tab>>()
        tabs.filter { it.incognito == incognito && it.groupId == null && it.url.startsWith("http", true) }
            .forEach { t ->
                val dom = hostOf(t.url).lowercase().removePrefix("www.").removePrefix("m.")
                if (dom.isNotBlank()) byDomain.getOrPut(dom) { ArrayList() }.add(t)
            }
        var groupedTabs = 0
        var colorCursor = tabGroups.size
        byDomain.forEach { (dom, list) ->
            if (list.size < 2) return@forEach
            val label = dom.substringBefore('.').replaceFirstChar { it.uppercase() }
            val existing = tabGroups.firstOrNull { it.name.equals(label, ignoreCase = true) }
            val grp = existing ?: run {
                val col = TAB_GROUP_COLORS[colorCursor % TAB_GROUP_COLORS.size]
                val ic = when {
                    "youtube" in dom || "twitch" in dom || "vimeo" in dom || "netflix" in dom -> "video"
                    "github" in dom || "stackoverflow" in dom || "gitlab" in dom -> "code"
                    "google" in dom || "bing" in dom || "duckduckgo" in dom -> "search"
                    "wikipedia" in dom || "reddit" in dom || "medium" in dom -> "book"
                    else -> "folder"
                }
                colorCursor++
                createTabGroup(label, col, ic)
            }
            list.forEach { it.groupId = grp.id; groupedTabs++ }
        }
        if (groupedTabs > 0) {
            saveSession()
            notify("Grouped $groupedTabs tabs by domain")
        } else {
            notify("No matching domains to group")
        }
        return groupedTabs
    }

    private fun normalizeDupUrl(raw: String): String {
        val s = raw.trim().substringBefore('#')
        return if (s.endsWith("/") && s.count { it == '/' } > 2) s.dropLast(1) else s
    }

    fun duplicateTabCount(incognito: Boolean): Int {
        val seen = HashSet<String>()
        var dupes = 0
        tabs.filter { it.incognito == incognito && it.url.startsWith("http", true) }.forEach { t ->
            if (!seen.add(normalizeDupUrl(t.url))) dupes++
        }
        return dupes
    }

    /** Detects and merges duplicate tabs (keeps pinned, active, or newest copy). */
    fun mergeDuplicateTabs(incognito: Boolean): Int {
        val active = tabs.getOrNull(current)
        val byUrl = LinkedHashMap<String, MutableList<Tab>>()
        tabs.filter { it.incognito == incognito && it.url.startsWith("http", true) }.forEach { t ->
            byUrl.getOrPut(normalizeDupUrl(t.url)) { ArrayList() }.add(t)
        }
        val toRemove = ArrayList<Tab>()
        byUrl.values.forEach { group ->
            if (group.size < 2) return@forEach
            val keeper = group.firstOrNull { it === active }
                ?: group.firstOrNull { it.pinned }
                ?: group.maxByOrNull { it.lastUsedMs }
                ?: group.first()
            group.forEach { t -> if (t !== keeper && !t.pinned) toRemove.add(t) }
        }
        if (toRemove.isEmpty()) {
            notify("No duplicate tabs found")
            return 0
        }
        toRemove.forEach { t ->
            val idx = tabs.indexOf(t)
            if (idx >= 0) closeTab(idx, recordHistory = false)
        }
        notify("Merged ${toRemove.size} duplicate ${if (toRemove.size == 1) "tab" else "tabs"}")
        return toRemove.size
    }

    fun restoreClosedTab(entry: ClosedTab) {
        recentlyClosed.remove(entry)
        saveTabMeta()
        val nt = newTab(entry.url, incognito = false, defer = false, select = true)
        nt.title = entry.title
        if (entry.groupId != null && tabGroups.any { it.id == entry.groupId }) {
            nt.groupId = entry.groupId
        }
        saveSession()
        notify("Tab restored")
    }

    fun removeClosedTab(entry: ClosedTab) {
        if (recentlyClosed.remove(entry)) {
            saveTabMeta()
        }
    }

    fun clearRecentlyClosed() {
        recentlyClosed.clear()
        saveTabMeta()
        notify("Recently closed cleared")
    }

    fun saveCurrentSession(name: String): Boolean {
        val normal = tabs.filter { !it.incognito && it.url.startsWith("http", true) }
        if (normal.isEmpty()) {
            notify("No web tabs to save")
            return false
        }
        val label = name.trim().ifBlank { "Session ${savedSessions.size + 1}" }.take(32)
        val pairs = normal.map { it.url to it.title.ifBlank { hostOf(it.url) } }
        savedSessions.add(0, SavedSession(System.currentTimeMillis(), label, pairs, System.currentTimeMillis()))
        while (savedSessions.size > 15) savedSessions.removeAt(savedSessions.lastIndex)
        saveTabMeta()
        notify("Saved \"$label\" (${pairs.size} tabs)")
        return true
    }

    fun restoreSavedSession(session: SavedSession, replaceCurrent: Boolean = false) {
        if (session.tabs.isEmpty()) return
        if (replaceCurrent) closeAllTabs(includePinned = false)
        val startIdx = tabs.size
        session.tabs.forEachIndexed { i, (u, title) ->
            val nt = newTab(u, incognito = false, defer = i != 0, select = i == 0)
            nt.title = title
        }
        if (startIdx < tabs.size) saveSession()
        notify("Restored \"${session.name}\" (${session.tabs.size} tabs)")
    }

    fun deleteSavedSession(session: SavedSession) {
        savedSessions.remove(session)
        saveTabMeta()
    }

    /** Closes inactive non-pinned normal tabs older than [autoCloseTabsDays] (pushed to recentlyClosed for recovery). */
    fun pruneInactiveTabs(force: Boolean = false): Int {
        val days = autoCloseTabsDays
        if (days <= 0) return 0
        val now = System.currentTimeMillis()
        if (!force && now - lastPruneMs < 3_600_000L) return 0
        lastPruneMs = now
        val cutoff = now - days.toLong() * 86_400_000L
        val active = tabs.getOrNull(current)
        val splitSec = splitSecondaryTab
        val stale = tabs.filter { t ->
            !t.incognito &&
                !t.pinned &&
                !t.isHome &&
                t !== active &&
                t !== splitSec &&
                t !== miniPipTab &&
                !OnlineVideoPip.ownsTab(t.id) &&
                t !== mediaTab &&
                !t.videoPlaying &&
                t.lastUsedMs in 1L until cutoff
        }
        if (stale.isEmpty()) return 0
        stale.forEach { t ->
            val idx = tabs.indexOf(t)
            if (idx >= 0) closeTab(idx, recordHistory = true)
        }
        return stale.size
    }

    fun tabMemoryStats(): TabMemStats {
        val activeW = tabs.count { it.web != null }
        val sleeping = tabs.count { it.isSleeping }
        val rt = Runtime.getRuntime()
        val javaBytes = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val nativeBytes = runCatching { android.os.Debug.getNativeHeapAllocatedSize() }.getOrDefault(0L)
        val mb = ((javaBytes + nativeBytes) / (1024L * 1024L)).toInt().coerceAtLeast(1)
        return TabMemStats(activeW, sleeping, tabs.size, mb)
    }

    // ── In-App Split-Screen Browsing ─────────────────────────────────────────

    fun openSplitScreen(secondTab: Tab? = null, openSearch: Boolean = true) {
        val primary = tabs.getOrNull(current) ?: return
        val picked = secondTab?.takeIf { it.id != primary.id }
        val candidate = picked ?: newTab("", incognito = primary.incognito, defer = false, select = false)
        if (candidate.id == primary.id) return
        if (candidate.id == miniPipTabId || primary.id == miniPipTabId) exitMiniPip(returnToTab = false, pauseVideo = false)
        ensureLoaded(candidate)
        splitTabId = candidate.id
        splitFocusSecondary = true
        editTabId = if (picked == null && openSearch && candidate.isHome) candidate.id else -1
        barVisible = true
        syncTabActivity()
    }

    fun setSplitTab(tab: Tab) {
        val primary = tabs.getOrNull(current) ?: return
        if (tab.id == primary.id) {
            openSplitScreen(secondTab = null, openSearch = true)
            return
        }
        if (tab.id == miniPipTabId || primary.id == miniPipTabId) exitMiniPip(returnToTab = false, pauseVideo = false)
        ensureLoaded(tab)
        splitTabId = tab.id
        splitFocusSecondary = true
        editTabId = -1
        barVisible = true
        syncTabActivity()
    }

    fun swapSplitPanes() {
        val sec = splitSecondaryTab ?: return
        val pri = tabs.getOrNull(current) ?: return
        val secIdx = tabs.indexOf(sec)
        if (secIdx < 0) return
        current = secIdx
        splitTabId = pri.id
        splitFocusSecondary = !splitFocusSecondary
        syncTabActivity()
    }

    fun closeSplitScreen() {
        if (splitTabId < 0) return
        if (splitFocusSecondary) {
            val sec = splitSecondaryTab
            val secIdx = if (sec != null) tabs.indexOf(sec) else -1
            if (secIdx >= 0) current = secIdx
        }
        splitTabId = -1
        splitFocusSecondary = false
        syncTabActivity()
        hibernateIdleTabs(forceAggressive = false)
    }

    // ── Universal In-App Floating Mini-PiP (ALL streaming websites keep playing while browsing other sites/tabs) ──

    /**
     * Strict single source of truth (identical to app-close System PiP in MainActivity):
     * True ONLY when [t] has a real, visible `<video>` actively playing (`vstate == 1`, not paused, not ended).
     * Never trusts stale `AurexWebView.isMediaPlaying` flags from audio tags, paused players, or previous pages.
     */
    fun isVideoPlayingTab(t: Tab?): Boolean {
        if (t == null || t.isHome || t.web == null) return false
        if (isPureAudioSite(t.url)) return false
        if (t.id == miniPipTabId) return miniPipHasVideo && t.videoPlaying && !t.videoPaused && miniPipPlaying
        return t.videoPlaying && !t.videoPaused
    }

    /** True when [t] is actively playing streaming audio (Spotify, YouTube Music, SoundCloud, JioSaavn, podcasts, <audio>). */
    fun isAudioPlayingTab(t: Tab?): Boolean {
        if (t == null || t.isHome || t.web == null) return false
        if (isVideoPlayingTab(t)) return false
        if (t.id == miniPipTabId) return !miniPipHasVideo && miniPipPlaying
        return t.audioPlaying && !t.audioPaused
    }

    /**
     * Universal on-site-switch media handoff:
     *  - Video playing -> Internal Video PiP (requires `autoPip` + >= 1.2s stable playback)
     *  - Audio playing -> Audio Pill (Spotify, SoundCloud, JioSaavn, etc.; requires `backgroundPlay` + >= 0.6s stable playback)
     */
    fun canAutoMiniPip(t: Tab?): Boolean {
        if (!backgroundPlay || t == null || pipMode || inlinePlayer || splitActive) return false
        val now = System.currentTimeMillis()
        if (effectiveAutoPip && isVideoPlayingTab(t) && (t.videoAudible || YtDlpEngine.isQualitySite(t.url))) {
            if (now < pipTrustUntil) return true
            val stableSince = t.videoPlayingStableSince
            val playedFor = if (stableSince > 0L) now - stableSince else -1L
            return playedFor >= 1_200L
        }
        if (backgroundPlay && isAudioPlayingTab(t)) {
            if (now < pipTrustUntil) return true
            val stableSince = t.audioPlayingStableSince
            val playedFor = if (stableSince > 0L) now - stableSince else -1L
            return playedFor >= 600L
        }
        return false
    }

    /** Registrable site key so m.youtube.com / www.youtube.com / youtu.be count as the same site, while google.com is different. */
    private fun siteKeyOf(url: String): String {
        val h = hostOf(url).lowercase().removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
        if (h == "youtu.be" || h.endsWith(".youtube.com") || h == "youtube.com" || h.endsWith(".youtube-nocookie.com")) {
            return "youtube.com"
        }
        val parts = h.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return h
        val last2 = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (last2 in setOf("co.in", "co.uk", "com.au", "co.jp", "com.br", "org.in", "net.in", "ac.in", "gov.in")) {
            parts.takeLast(3).joinToString(".")
        } else {
            last2
        }
    }

    private fun sameSite(urlA: String, urlB: String): Boolean {
        val a = siteKeyOf(urlA)
        val b = siteKeyOf(urlB)
        return a.isNotEmpty() && a == b
    }

    private fun autoMiniPipOnLeave(fromTab: Tab?, toTab: Tab?) {
        if (fromTab == null || fromTab.id == toTab?.id) return
        if (canAutoMiniPip(fromTab)) {
            enterMiniPip(fromTab)
        } else if (!backgroundPlay) {
            val aw = fromTab.web as? AurexWebView
            if (fromTab.videoPlaying || fromTab.audioPlaying || aw?.backgroundMediaActive == true || aw?.isMediaPlaying == true) {
                pauseTabMedia(fromTab)
                if (mediaTab === fromTab) BrowserMediaService.live?.dismissNow()
            }
        }
    }

    /** Unified Home action (Menu → Home & Toolbar Home button): mirrors app-close PiP eligibility cleanly. */
    fun goHome(tab: Tab) {
        if (canAutoMiniPip(tab)) {
            enterMiniPip(tab)
            newTab("", incognito = tab.incognito, defer = false, select = true)
        } else {
            tab.error = null
            cacheFallbackTried.remove(tab.id)
            tab.web?.loadUrl("about:blank")
            tab.url = ""
            barVisible = true
        }
    }

    fun enterMiniPip(tab: Tab, forceVideo: Boolean = false) {
        if (!backgroundPlay) return
        val hasVid = forceVideo || isVideoPlayingTab(tab)
        val hasAud = !hasVid && isAudioPlayingTab(tab)
        if (!hasVid && !hasAud) return
        if (forceVideo) {
            tab.videoPlaying = true
            tab.videoPaused = false
        }
        val w = tab.web ?: return
        if (miniPipTabId >= 0 && miniPipTabId != tab.id) {
            exitMiniPip(returnToTab = false, pauseVideo = true)
        }
        val aw = w as? AurexWebView
        val now = System.currentTimeMillis()
        miniPipTabId = tab.id
        miniPipHasVideo = hasVid
        miniPipAudioOnly = !hasVid
        miniPipPlaying = true
        miniPipBuffering = false
        miniPipSkipUntil = 0L
        miniPipLockUntil = android.os.SystemClock.uptimeMillis() + 900L
        pipTrustUntil = now + 4_500L
        if (hasVid) tab.videoPlayingStableSince = now - MainActivity.AUTO_PIP_STABLE_MS
        else tab.audioPlayingStableSince = now - 2_000L
        miniPipHasNext = tab.mediaHasNext || aw?.hasNextMedia == true || YtDlpEngine.isYoutubeUrl(tab.url) || isPureAudioSite(tab.url)
        runCatching {
            w.settings.mediaPlaybackRequiresUserGesture = false
            aw?.backgroundMediaActive = true
            aw?.armBackgroundTransition(4_800L, forcePlaying = true)
            w.onResume()
            w.resumeTimers()
            if (hasVid) {
                aw?.prepareForPip()
                w.evaluateJavascript(
                    "(function(){try{var p=window.__lqPip;if(p){p.armTransition&&p.armTransition(4800);p.enter&&p.enter(true);p.resume&&p.resume();}window.__aurexReport&&window.__aurexReport();}catch(e){}})()",
                    null
                )
                for (delayMs in longArrayOf(600L, 1_800L)) {
                    w.postDelayed({
                        if (miniPipTabId == tab.id && !miniPipAudioOnly && miniPipPlaying) {
                            runCatching {
                                w.evaluateJavascript("(function(){try{var p=window.__lqPip;if(p&&p.revive)p.revive();}catch(e){}})()", null)
                            }
                        }
                    }, delayMs)
                }
            } else {
                // Pure streaming audio (Spotify, SoundCloud, JioSaavn, etc.) -> enter Audio Pill directly!
                startMediaService(tab)
                w.evaluateJavascript(
                    "(function(){try{var p=window.__lqPip;if(p){p.enterAudio&&p.enterAudio();p.reportAudio&&p.reportAudio();}}catch(e){}})()",
                    null
                )
                for (delayMs in longArrayOf(320L, 900L)) {
                    w.postDelayed({
                        if (miniPipTabId == tab.id && miniPipAudioOnly && miniPipPlaying) {
                            runCatching {
                                w.evaluateJavascript("(function(){try{var p=window.__lqPip;if(p&&p.hasAudio&&!p.hasAudio())p.setAudioPlay&&p.setAudioPlay(true);if(p&&p.reportAudio)p.reportAudio();}catch(e){}})()", null)
                            }
                        }
                    }, delayMs)
                }
            }
        }
    }

    private fun isTabVisible(t: Tab): Boolean =
        (t === tabs.getOrNull(current)) || (t === splitSecondaryTab)

    private fun hasOtherActiveMedia(exceptTabId: Int): Boolean {
        if (miniPipTabId >= 0 && miniPipTabId != exceptTabId && miniPipPlaying) return true
        if (PlayerActivity.isActivelyPlaying()) return true
        if (LocalVideoPip.active && LocalVideoPip.isPlaying) return true
        if (AudioEngine.hasTrack && AudioEngine.isPlaying) return true
        return tabs.any { it.id != exceptTabId && (it.videoPlaying || it.audioPlaying) }
    }

    /** Cleanly pauses all video & audio playback inside [t] without touching its navigation state. */
    private fun pauseTabMedia(t: Tab) {
        val w = t.web
        val aw = w as? AurexWebView
        val nowP = System.currentTimeMillis()
        aw?.backgroundMediaActive = false
        t.videoActive = false
        if (t.videoPlaying) {
            t.videoPlaying = false
            t.videoPaused = true
            t.videoStoppedAt = nowP
        }
        if (t.audioPlaying) {
            t.audioPlaying = false
            t.audioPaused = true
            t.audioStoppedAt = nowP
        }
        runCatching {
            w?.evaluateJavascript(
                "(function(){try{window.__aurexBgTransitionUntil=0;window.__aurexExplicitUserPause=true;window.__lqNoBg=true;var p=window.__lqPip;if(p){p.pause&&p.pause();p.exitAudio&&p.exitAudio(true);}var mp=document.getElementById('movie_player');if(mp&&typeof mp.pauseVideo==='function'){try{mp.pauseVideo();}catch(e){}}var ms=document.querySelectorAll('video,audio');for(var i=0;i<ms.length;i++){try{if(!ms[i].paused)ms[i].pause();}catch(e){}}}catch(e){}})()",
                null
            )
        }
    }

    /** Pauses every tab other than [exceptTabId] that is currently playing video/audio (and pauses TTS). */
    private fun pauseOtherMediaTabs(exceptTabId: Int) {
        val cur = tabs.getOrNull(current)
        tabs.forEach { other ->
            val aw = other.web as? AurexWebView
            val activeInTab = other.videoPlaying || other.audioPlaying || other.videoActive ||
                aw?.backgroundMediaActive == true || aw?.isMediaPlaying == true ||
                (exceptTabId == -1 && other === cur && (pipMode || inlinePlayer))
            if (other.id != exceptTabId && activeInTab) {
                pauseTabMedia(other)
            }
        }
        if (tts.active && tts.playing) {
            runCatching { tts.togglePlay() }
        }
    }

    /**
     * Single-Active-Media Focus:
     * When [winner] starts playing (or an external/local player starts when [winner] is null):
     *  1. Immediately pauses & dismisses any old floating Audio Pill / Internal Video PiP from another tab.
     *  2. Pauses any other background/split tab playing video or audio (zero overlapping sound!).
     *  3. Pauses active Read-Aloud TTS if speaking.
     */
    fun claimMediaFocus(winner: Tab?) {
        val winId = winner?.id ?: -1
        if (miniPipTabId >= 0 && miniPipTabId != winId) {
            exitMiniPip(returnToTab = false, pauseVideo = true, stopService = (winner == null))
        }
        if (winner != null) {
            MediaCoordinator.claim(MediaOwner.BROWSER, act.applicationContext, browserTabId = winner.id)
        }
        pauseOtherMediaTabs(winId)
    }

    /**
     * Smart Audio Focus + Anti-Unwanted-Autoplay Guard:
     *  - Silent/muted videos (feed previews, muted loops, decorative clips) NEVER disrupt active Audio Pill / PiP
     *    and never trigger false MediaFab/notifications on non-video sites.
     *  - Unwanted noisy autoplay on random non-video sites while listening to active audio (no recent finger tap)
     *    is automatically paused so your Spotify / YouTube Music / PiP keeps playing uninterrupted!
     *  - Intentional playback (recent tap OR dedicated video watch URL with sound) cleanly takes focus and dismisses
     *    the previous Audio Pill / PiP.
     */
    private fun acceptIncomingPlayback(
        tab: Tab,
        audible: Boolean,
        isAudioOnly: Boolean = false,
        width: Int = 0,
        height: Int = 0,
        durSec: Int = 0
    ): Boolean {
        if (tab.id == miniPipTabId) return true
        val otherActive = hasOtherActiveMedia(tab.id)
        if (!isTabVisible(tab) && otherActive) {
            pauseTabMedia(tab)
            return false
        }
        val recentTouch = (android.os.SystemClock.uptimeMillis() - tab.lastUserTouchAt) <= 8_000L
        val dedicatedMedia = YtDlpEngine.isQualitySite(tab.url)
        // Unified Smart Video Gate: reject irrelevant videos (auth/login/search/GIFs/tiny loops/silent hero banners)
        // BEFORE they ever reach the player, MediaFab, PiP, or Continue Watching History!
        if (!isAudioOnly && !MediaHubStore.isRealPlayerVideo(
                pageUrl = tab.url,
                title = tab.title,
                width = width,
                height = height,
                durSec = durSec,
                audible = audible,
                recentTouch = recentTouch
            )
        ) {
            return false
        }
        if (otherActive) {
            if (!audible) {
                // Muted/silent clip while user is listening to music/PiP -> never steal focus or interrupt audio!
                return false
            }
            if (!recentTouch && !dedicatedMedia) {
                // Random noisy autoplay on a news/blog/shopping page without user tap -> silence it, keep music alive!
                pauseTabMedia(tab)
                return false
            }
            claimMediaFocus(tab)
            return true
        }
        // Even if the previous Audio Pill / Mini-PiP / Aurex Player PiP was PAUSED, dismiss it cleanly once foreground media starts!
        if (isTabVisible(tab) && (
            (miniPipTabId >= 0 && miniPipTabId != tab.id) ||
            LocalVideoPip.active ||
            AudioEngine.hasTrack
        )) {
            claimMediaFocus(tab)
        }
        return true
    }

    fun exitMiniPip(returnToTab: Boolean = false, pauseVideo: Boolean = false, stopService: Boolean = true) {
        val t = miniPipTab
        if (t == null) {
            miniPipTabId = -1
            miniPipAudioOnly = false
            miniPipHasVideo = true
            return
        }
        val w = t.web
        val aw = w as? AurexWebView
        val wasHasVideo = miniPipHasVideo
        val wasPlaying = !pauseVideo && (t.videoPlaying || t.audioPlaying || miniPipPlaying)
        miniPipTabId = -1
        miniPipAudioOnly = false
        miniPipHasVideo = true
        miniPipBuffering = false
        miniPipSkipUntil = 0L
        if (pauseVideo) {
            aw?.backgroundMediaActive = false
            miniPipPlaying = false
            t.videoActive = false
            t.videoPlaying = false
            t.videoPaused = true
            t.audioPlaying = false
            t.audioPaused = true
            val nowP = System.currentTimeMillis()
            t.videoStoppedAt = nowP
            t.audioStoppedAt = nowP
            runCatching {
                w?.evaluateJavascript(
                    "(function(){try{window.__aurexBgTransitionUntil=0;window.__aurexExplicitUserPause=true;window.__lqNoBg=true;setTimeout(function(){window.__lqNoBg=false},6000);var p=window.__lqPip;if(p){p.pause&&p.pause();p.exit&&p.exit();p.exitAudio&&p.exitAudio(true);}var ms=document.querySelectorAll('video,audio');for(var i=0;i<ms.length;i++){try{if(!ms[i].paused)ms[i].pause();}catch(e){}}}catch(e){}})()",
                    null
                )
            }
            if (stopService && mediaTab === t) stopMediaService(t)
        } else {
            val now = System.currentTimeMillis()
            if (wasPlaying) {
                pipTrustUntil = now + 4_500L
                if (wasHasVideo) t.videoPlayingStableSince = now - MainActivity.AUTO_PIP_STABLE_MS
                else t.audioPlayingStableSince = now - 2_000L
                aw?.armBackgroundTransition(4_200L, forcePlaying = true)
                if (wasHasVideo) aw?.prepareForPip()
            }
            if (wasHasVideo) aw?.onReturnFromPip(keepTransition = wasPlaying)
            runCatching {
                w?.settings?.mediaPlaybackRequiresUserGesture = false
                w?.evaluateJavascript(
                    if (inlinePlayer) "(function(){try{var p=window.__lqPip;if(p&&p.exitAudio)p.exitAudio(false);}catch(e){}})()"
                    else "(function(){try{var p=window.__lqPip;if(p){p.exit&&p.exit();p.exitAudio&&p.exitAudio(false);}}catch(e){}})()",
                    null
                )
            }
            if (wasPlaying && w != null) {
                val resumeJs = if (wasHasVideo) {
                    "(function(){try{var p=window.__lqPip;if(p&&p.resume)p.resume();}catch(e){}})()"
                } else {
                    "(function(){try{var p=window.__lqPip;if(p&&p.hasAudio&&!p.hasAudio())p.setAudioPlay&&p.setAudioPlay(true);}catch(e){}})()"
                }
                w.postDelayed({ runCatching { w.evaluateJavascript(resumeJs, null) } }, 280L)
                w.postDelayed({ runCatching { w.evaluateJavascript(resumeJs, null) } }, 680L)
            }
        }
        if (returnToTab) {
            val idx = tabs.indexOf(t)
            if (idx >= 0) {
                linkMenu = null
                splitFocusSecondary = false
                current = idx
                barVisible = true
                onActiveTabChanged()
            }
        } else {
            syncTabActivity()
        }
    }

    /**
     * Instant 0ms Play/Pause for In-App PiP:
     *  - Flips [miniPipPlaying] synchronously on Frame 0 and locks stale async callbacks for 750ms.
     *  - Sends deterministic setPlay(want) through PIP_JS (works in top frames & iframes, bypasses MP.pause guard).
     */
    fun miniPipTogglePlay(): Boolean {
        val t = miniPipTab ?: return miniPipPlaying
        val w = t.web ?: return miniPipPlaying
        val aw = w as? AurexWebView
        val want = !miniPipPlaying
        if (want) {
            claimMediaFocus(t)
            startMediaService(t, force = true)
        } else {
            pauseMediaService(t)
        }
        miniPipPlaying = want
        miniPipBuffering = false
        miniPipSkipUntil = 0L
        miniPipLockUntil = android.os.SystemClock.uptimeMillis() + 750L
        val isPureAudio = !miniPipHasVideo
        val js = if (isPureAudio) {
            "(function(){try{" +
                "window.__aurexBgTransitionUntil=0;" +
                "window.__aurexExplicitUserPause=" + (!want) + ";" +
                "var p=window.__lqPip;" +
                "if(p&&p.setAudioPlay){p.setAudioPlay($want);}" +
                "if(p&&p.reportAudio){p.reportAudio();}" +
                "}catch(e){}})()"
        } else {
            "(function(){try{" +
                "window.__aurexBgTransitionUntil=0;" +
                "window.__aurexExplicitUserPause=" + (!want) + ";" +
                "var p=window.__lqPip;" +
                "if(p&&p.setPlay){p.setPlay($want);}" +
                "else{" +
                    "var mp=document.getElementById('movie_player');" +
                    "var v=(mp&&mp.querySelector&&mp.querySelector('video'))||document.querySelector('video');" +
                    "if($want){if(mp&&mp.playVideo)mp.playVideo();if(v){var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});}}" +
                    "else{if(mp&&mp.pauseVideo)mp.pauseVideo();if(v)v.pause();}" +
                "}" +
                "window.__aurexReport&&window.__aurexReport();" +
                "}catch(e){}})()"
        }
        runCatching {
            w.settings.mediaPlaybackRequiresUserGesture = false
            aw?.backgroundMediaActive = true
            w.onResume()
            w.resumeTimers()
            w.evaluateJavascript(js, null)
        }
        w.postDelayed({
            if (t.id != miniPipTabId) return@postDelayed
            runCatching {
                w.evaluateJavascript("window.__aurexReport&&window.__aurexReport()", null)
                if (android.os.SystemClock.uptimeMillis() >= miniPipLockUntil) {
                    miniPipPlaying = if (miniPipHasVideo) (t.videoPlaying || aw?.isMediaPlaying == true) else t.audioPlaying
                }
                miniPipHasNext = t.mediaHasNext || aw?.hasNextMedia == true || YtDlpEngine.isYoutubeUrl(t.url) || isPureAudioSite(t.url)
            }
        }, 800L)
        return want
    }

    /** Instant Next Video action (exact System PiP Next logic, zero artificial tap delay). */
    fun miniPipPlayNext() {
        val t = miniPipTab ?: return
        val w = t.web ?: return
        val aw = w as? AurexWebView
        val now = System.currentTimeMillis()
        val upNow = android.os.SystemClock.uptimeMillis()
        val gen = ++miniPipNextGen
        miniPipPlaying = true
        miniPipBuffering = true
        miniPipLockUntil = upNow + 2_200L
        miniPipSkipUntil = upNow + 4_500L
        // Keep PiP/Audio Pill alive across the track/video handoff gap (prevents transient state==0 dismissal!)
        pipTrustUntil = maxOf(pipTrustUntil, now + 6_500L)
        if (miniPipHasVideo) t.videoPlayingStableSince = now - MainActivity.AUTO_PIP_STABLE_MS
        else t.audioPlayingStableSince = now - 2_000L
        runCatching {
            w.settings.mediaPlaybackRequiresUserGesture = false
            aw?.backgroundMediaActive = true
            aw?.armBackgroundTransition(6_000L, forcePlaying = true)
            w.onResume()
            w.resumeTimers()
            if (aw != null) {
                aw.playNextFromPip()
            } else {
                w.evaluateJavascript(
                    "(function(){try{var p=window.__lqPip;if(p){p.armTransition&&p.armTransition(6000);if(p.nextTrack&&p.nextTrack())return;}var mp=document.getElementById('movie_player');if(mp&&mp.nextVideo)mp.nextVideo();}catch(e){}})()",
                    null
                )
            }
        }
        for (delayMs in longArrayOf(200L, 550L, 1_100L, 2_000L, 3_200L)) {
            w.postDelayed({
                if (t.id != miniPipTabId || gen != miniPipNextGen) return@postDelayed
                runCatching {
                    w.evaluateJavascript(
                        "(function(){try{var p=window.__lqPip;if(p){p.report&&p.report();p.reportAudio&&p.reportAudio(true);}window.__aurexReport&&window.__aurexReport();}catch(e){}})()",
                        null
                    )
                    miniPipHasNext = t.mediaHasNext || aw?.hasNextMedia == true || YtDlpEngine.isYoutubeUrl(t.url) || isPureAudioSite(t.url)
                    refreshMediaInfo(t)
                }
            }, delayMs)
        }
        w.postDelayed({
            if (t.id == miniPipTabId && gen == miniPipNextGen && miniPipBuffering) {
                miniPipBuffering = false
            }
        }, 4_600L)
    }

    /** Instant Audio-Only mode (exact System PiP Audio-Only logic: video hidden, audio keeps playing cleanly). */
    fun miniPipEnterAudioOnly() {
        if (!backgroundPlay) return
        val t = miniPipTab ?: return
        val w = t.web ?: return
        val aw = w as? AurexWebView
        miniPipAudioOnly = true
        runCatching {
            w.settings.mediaPlaybackRequiresUserGesture = false
            aw?.backgroundMediaActive = true
            aw?.armBackgroundTransition(4_200L, forcePlaying = miniPipPlaying)
            w.onResume()
            w.resumeTimers()
        }
        startMediaService(t)
        if (miniPipPlaying) {
            val resumeJs = "(function(){try{var p=window.__lqPip;if(p&&p.resume)p.resume();}catch(e){}})()"
            w.postDelayed({ if (miniPipAudioOnly && miniPipPlaying) runCatching { w.evaluateJavascript(resumeJs, null) } }, 320L)
            w.postDelayed({ if (miniPipAudioOnly && miniPipPlaying) runCatching { w.evaluateJavascript(resumeJs, null) } }, 850L)
        }
    }

    fun saveMiniPipWidthFrac(frac: Float) {
        val f = frac.coerceIn(0.25f, 1f)
        if (kotlin.math.abs(f - miniPipWidthFrac) > 0.01f) {
            miniPipWidthFrac = f
            prefs.edit().putFloat("miniPipWidthFrac", f).apply()
        }
    }

    /** Restores the floating video window from Audio-Only mode (zero pause, revives video frames cleanly). */
    fun miniPipRestoreFromAudioOnly() {
        val t = miniPipTab ?: return
        if (!miniPipHasVideo) return
        val w = t.web ?: return
        val aw = w as? AurexWebView
        val wasPlaying = miniPipPlaying || t.videoPlaying || aw?.isMediaPlaying == true
        miniPipAudioOnly = false
        runCatching {
            w.settings.mediaPlaybackRequiresUserGesture = false
            aw?.backgroundMediaActive = true
            if (wasPlaying) {
                pipTrustUntil = System.currentTimeMillis() + 4_500L
                aw?.armBackgroundTransition(4_200L, forcePlaying = true)
            }
            aw?.prepareForPip()
            w.onResume()
            w.resumeTimers()
            val enterJs = "(function(){try{var p=window.__lqPip;if(p){p.enter&&p.enter();" +
                (if (wasPlaying) "p.resume&&p.resume();" else "") +
                "p.revive&&p.revive();}}catch(e){}})()"
            w.evaluateJavascript(enterJs, null)
            w.postDelayed({
                if (t.id == miniPipTabId && !miniPipAudioOnly) {
                    runCatching {
                        val js2 = "(function(){try{var p=window.__lqPip;if(p){" +
                            (if (wasPlaying) "p.resume&&p.resume();" else "") +
                            "p.revive&&p.revive();}}catch(e){}})()"
                        w.evaluateJavascript(js2, null)
                    }
                }
            }, 260L)
        }
    }

    /** Nudges WebView compositor frames after unstashing Mini-PiP from screen edge (same as Android 12+ PiP). */
    fun miniPipRevive() {
        val w = miniPipTab?.web ?: return
        runCatching {
            w.evaluateJavascript("(function(){try{var p=window.__lqPip;if(p&&p.revive)p.revive();}catch(e){}})()", null)
        }
    }

    /** Promotes an active in-app Mini-PiP tab to the foreground tab right before entering Android System PiP (zero reparent pause!). */
    fun promoteMiniPipForSystemPip(): Tab? {
        val t = miniPipTab ?: return null
        val idx = tabs.indexOf(t)
        if (idx < 0) return null
        val prevFg = tabs.getOrNull(current)
        if (prevFg != null && prevFg.id != t.id) {
            browserReturnTabId = prevFg.id
            promotedFromMiniPip = true
        }
        val w = t.web
        val aw = w as? AurexWebView
        val wasPlaying = miniPipPlaying || t.videoPlaying || aw?.isMediaPlaying == true
        val now = System.currentTimeMillis()
        if (wasPlaying) {
            pipTrustUntil = now + 5_500L
            t.videoPlaying = true
            t.videoPaused = false
            t.videoPlayingStableSince = now - MainActivity.AUTO_PIP_STABLE_MS
            runCatching {
                w?.settings?.mediaPlaybackRequiresUserGesture = false
                aw?.backgroundMediaActive = true
                aw?.armBackgroundTransition(5_200L, forcePlaying = true)
                aw?.prepareForPip()
                w?.evaluateJavascript(
                    "(function(){try{var p=window.__lqPip;if(p){p.armTransition&&p.armTransition(5200);p.enter&&p.enter(true);p.resume&&p.resume();}}catch(e){}})()",
                    null
                )
            }
        }
        miniPipTabId = -1
        miniPipAudioOnly = false
        miniPipHasVideo = true
        miniPipBuffering = false
        miniPipSkipUntil = 0L
        current = idx
        splitFocusSecondary = false
        return t
    }

    fun selectTab(tab: Tab) {
        val i = tabs.indexOf(tab)
        if (i >= 0) {
            val prev = tabs.getOrNull(current)
            linkMenu = null
            if (tab.id == splitTabId) {
                splitTabId = -1
                splitFocusSecondary = false
            } else {
                splitFocusSecondary = false
            }
            val returningToMiniPipTab = (miniPipTabId == tab.id)
            if (tab.id != prev?.id && !returningToMiniPipTab) {
                if (prev != null && prev.hasVideo && !prev.incognito) snapshotInlineBrowserWatch(prev)
                autoMiniPipOnLeave(prev, tab)
            }
            if (returningToMiniPipTab) {
                // Switching to the video's own tab -> end Internal Mini-PiP cleanly and continue in webpage player!
                exitMiniPip(returnToTab = false, pauseVideo = false)
            }
            current = i
            barVisible = true
            if (!inlinePlayer && !pipMode && tab.id != miniPipTabId) {
                runCatching {
                    tab.web?.evaluateJavascript(
                        "(function(){try{window.__aurexBgTransitionUntil=0;if(window.__lqPip&&window.__lqPipOn&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}})()",
                        null
                    )
                }
            }
            onActiveTabChanged()
        }
    }

    // ── Navigation ───────────────────────────────────────────────────────────
    fun normalize(input: String): String {
        val t = input.trim()
        if (t.isEmpty()) return ""
        val engines = CustomSearchEngines.all(act)
        val activeEngine = engines[engine.coerceIn(0, engines.lastIndex)]
        val looksLocal = t.startsWith("localhost") ||
            IPV4_HOST_RE.matches(t)
        var url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.startsWith("about:") || t.startsWith("file:") || t.startsWith("content:") -> t
            t.contains("://") -> t
            looksLocal -> "http://$t"
            !t.contains(' ') && t.contains('.') -> "https://$t"
            else -> CustomSearchEngines.buildQueryUrl(activeEngine, t)
        }
        if (url.startsWith("http://") && !looksLocal && !url.contains("localhost")) {
            url = "https://" + url.removePrefix("http://")
        }
        return url
    }

    fun load(tab: Tab, input: String) {
        val typed = normalize(input)
        if (typed.isNotBlank()) {
            val activeMini = miniPipTab
            if (activeMini != null && activeMini.id != tab.id && sameVideoOrPage(activeMini.url, typed)) {
                exitMiniPip(returnToTab = true, pauseVideo = false)
                return
            }
            // Watching an actively playing video and moving to another website -> move video to built-in PiP (same rules as app-close PiP)
            if (tabs.getOrNull(current)?.id == tab.id &&
                canAutoMiniPip(tab) && typed.startsWith("http", true) && !sameSite(tab.url, typed)
            ) {
                enterMiniPip(tab)
                newTab(typed, incognito = tab.incognito, defer = false, select = true)
                return
            }
            if (blockAdult && AdultFilter.matches(typed)) {
                adultBlockedPage(tab, typed)
                return
            }
            val cleaned = if (adblock) AdBlocker.stripTrackingParams(typed) ?: typed else typed
            val url = if (blockAdult) AdultFilter.safeSearchUrl(cleaned) ?: cleaned else cleaned
            val fullHost = hostOf(url)
            val hostKey = fullHost.lowercase().removePrefix("www.")
            if (hostKey.isNotEmpty()) {
                AurexDns.prewarm(fullHost)
            }
            if (adblock && hostKey.isNotEmpty() && blocker.isBadwareHost(hostKey) && hostKey !in badwareBypassHosts) {
                showBadwareWarning(tab, url, hostKey)
                return
            }
            tab.error = null
            val slowLink = networkAware && NetworkAdvisor.isSlowOrDataSaver(act)
            val hdr = HashMap<String, String>(6)
            if (!isHandsOffHost(url)) {
                if (dnt) hdr["DNT"] = "1"
                if (gpcEnabled) hdr["Sec-GPC"] = "1"
                if (blockImages) hdr["Save-Data"] = "on"
                if (DarkEngine.needsReloadOnFlip(fullHost)) {
                    hdr["Sec-CH-Prefers-Color-Scheme"] = if (darkOnFor(url, tab)) "dark" else "light"
                }
                AppLang.webHeader()?.let { hdr["Accept-Language"] = it }
            }
            val w = wakeWeb(tab)
            (w as? AurexWebView)?.sniffEnabled = videoDownload && !slowLink && !isNoCookieReplayHost(url) && tab.pendingResumeVideoMs < 0L
            runCatching {
                w.settings.cacheMode = when {
                    tab.incognito -> WebSettings.LOAD_NO_CACHE
                    networkAware && !NetworkAdvisor.isOnline(act) -> WebSettings.LOAD_CACHE_ELSE_NETWORK
                    else -> WebSettings.LOAD_DEFAULT
                }
            }
            if (url.startsWith("http", true)) {
                val switchingPage = tab.url.isNotBlank() && !sameVideoOrPage(tab.url, url)
                if (switchingPage) {
                    resetTabMediaForNavigation(tab)
                    if (!hostOf(tab.url).equals(fullHost, ignoreCase = true)) tab.title = fullHost
                }
                tab.url = url
                if (tab.title.isBlank() || tab.title == "New tab") tab.title = fullHost
            }
            if (url.startsWith("http", true) && !isHandsOffHost(url)) {
                val wantDesk = tab.pendingResumeDesktop ?: desktopOnFor(url, tab)
                tab.pendingResumeDesktop = null
                (w as? AurexWebView)?.setPreferredUaForUrl(if (wantDesk) DESKTOP_UA else null, url)
                installEarlyScript(tab)
            }
            // Start Chromium navigation IMMEDIATELY before any non-critical bookkeeping or session persistence!
            w.loadUrl(url, hdr)
            barVisible = true
            if (!tab.incognito) {
                SearchSuggestions.recordSearch(act, input)
                if (hostKey.isNotEmpty()) sitePrivacy.touchSite(hostKey)
                if (url.startsWith("http", true)) saveSession()
            }
        }
    }

    /**
     * Shows the "page blocked" screen for [url]: the tab is blanked (so nothing keeps playing underneath),
     * its address stays visible, and Go back returns to the page before. Must run on the UI thread.
     */
    fun adultBlockedPage(tab: Tab, url: String) {
        blocked = blocked + 1
        adultBlocked += 1
        tab.url = url
        tab.title = "Blocked"
        tab.progress = 1f
        tab.videoActive = false; tab.videoPlaying = false; tab.videoPaused = false; tab.videoAudible = false; tab.videoDurationSec = 0; tab.audioDurationSec = 0; tab.activeMedia = null
        tab.error = "Blocked by the adult-content filter · " + guard.hostOf(url)
        barVisible = true
        runCatching { tab.web?.stopLoading(); tab.web?.loadUrl("about:blank") }
    }

    // ── Adult filter lock: the phone's own lock (biometric, or PIN / pattern / password) ────────
    private fun verifyOwner(reason: String, onOk: () -> Unit) {
        DeviceAuth.verify(act, "Aurex Browser", reason) { ok ->
            if (ok) onOk() else notify("Not verified")
        }
    }

    /** Turning the filter on never asks anything; turning it off asks for the phone lock when the lock is on. */
    fun setAdultFilter(on: Boolean) {
        if (on) {
            blockAdult = true
            AdultFilter.loadBigList()
            save()
            notify("Adult filter on")
        } else if (!adultLocked || !DeviceAuth.isAvailable(act)) {
            blockAdult = false
            save()
            notify("Adult filter off")
        } else {
            verifyOwner("Turn off the adult filter") {
                blockAdult = false
                save()
                notify("Adult filter off")
            }
        }
    }

    /** "Allow this site" on the blocked screen: a site the heuristics got wrong. Needs the phone lock when it is on. */
    fun allowAdultSite(tab: Tab) {
        val host = guard.hostOf(tab.url).removePrefix("www.")
        if (host.isBlank() || !AdultFilter.canAllow(tab.url)) {
            notify("This site can't be allowed")
            return
        }
        val go = {
            if (host !in adultAllowed) adultAllowed.add(host)
            AdultFilter.setUserAllowed(adultAllowed.toSet())
            save()
            tab.error = null
            notify("$host allowed")
            tab.web?.loadUrl(tab.url)
        }
        if (adultLocked && DeviceAuth.isAvailable(act)) verifyOwner("Allow $host") { go() } else go()
    }

    fun clearAdultAllowed() {
        val go = {
            adultAllowed.clear()
            AdultFilter.setUserAllowed(emptySet())
            save()
            notify("Allowed sites cleared")
        }
        if (adultLocked && DeviceAuth.isAvailable(act)) verifyOwner("Clear allowed sites") { go() } else go()
    }

    // ── Private tab lock: the same phone lock, asked when the person switches to a private tab ──────
    /** True while the current tab is private and the phone lock has not been passed yet (the screen is covered). */
    val privateLocked: Boolean
        get() = privateNeedsAuth() && tabs.getOrNull(current)?.incognito == true

    /** True when going from normal tabs to private tabs has to ask for the phone lock first. */
    fun privateNeedsAuth(): Boolean = incognitoLock && !privateUnlocked && DeviceAuth.isAvailable(act)

    /** Runs [onOk] straight away when no lock is needed, otherwise after the phone lock was passed. */
    fun requirePrivate(onCancel: () -> Unit = {}, onOk: () -> Unit) {
        if (!privateNeedsAuth()) {
            onOk()
            return
        }
        if (privateAuthBusy) return
        privateAuthBusy = true
        DeviceAuth.verify(act, "Aurex Browser", "Open private tabs") { ok ->
            privateAuthBusy = false
            if (ok) {
                privateUnlocked = true
                onOk()
            } else {
                notify("Not verified")
                onCancel()
            }
        }
    }

    /** Back to the normal side: the last normal tab (or a fresh one). A blank private tab opened just now is closed. */
    fun leavePrivate() {
        val cur = tabs.getOrNull(current)
        val i = tabs.indexOfLast { !it.incognito }
        if (i >= 0) current = i else newTab()
        barVisible = true
        if (cur != null && cur.incognito && cur.isHome) closeTab(tabs.indexOf(cur))
        saveSession()
    }

    /** "Back to normal tabs" on the lock cover. */
    fun cancelPrivateUnlock() {
        privateAuthBusy = false
        leavePrivate()
    }

    /** Turning the lock on never asks anything; turning it off asks for the phone lock. */
    fun toggleIncognitoLock(on: Boolean) {
        if (on) {
            incognitoLock = true
            save()
            notify("Private tab lock on")
        } else if (!DeviceAuth.isAvailable(act)) {
            incognitoLock = false
            save()
            notify("Private tab lock off")
        } else {
            verifyOwner("Turn off the private tab lock") {
                incognitoLock = false
                save()
                notify("Private tab lock off")
            }
        }
    }

    /**
     * Kept for call-sites; the WebView's own back/forward list is the single source of truth now
     * (standard browser behaviour: redirects, scroll position and form state are restored by the engine).
     */
    @Suppress("UNUSED_PARAMETER")
    fun canGoBack(tab: Tab): Boolean = tab.web?.canGoBack() == true

    /**
     * How many steps back lead to a page the user really visited. Pages that sent the tab on by themselves
     * (auto-redirect pages, see [Tab.autoRedirectUrls]) are stepped over. 0 = nothing real behind this page.
     */
    private fun realBackSteps(tab: Tab): Int {
        val w = tab.web ?: return 0
        if (!w.canGoBack()) return 0
        val list = runCatching { w.copyBackForwardList() }.getOrNull() ?: return 1
        val cur = list.currentIndex
        var i = cur - 1
        while (i >= 0) {
            val u = runCatching { list.getItemAtIndex(i)?.url }.getOrNull().orEmpty()
            if (u.isEmpty() || u !in tab.autoRedirectUrls) return cur - i
            i--
        }
        return 0
    }

    /**
     * Back, the way the big browsers do it:
     *  1. steps through the page history, over pages that only redirected (no back-loops),
     *  2. a tab a page opened (new window, redirect) is closed and the page that opened it comes back,
     *  3. the first page of an ordinary tab returns to the start screen (history wiped, so Back does not bounce back into it).
     */
    /** Cancels active webpage loading cleanly (called when pressing Back while a page is still loading). */
    fun stopLoading(tab: Tab) {
        runCatching { tab.web?.stopLoading() }
        tab.progress = 1f
        barVisible = true
    }

    fun navigateBack(tab: Tab) {
        tab.error = null
        val w = tab.web
        val steps = realBackSteps(tab)
        if (w != null && steps > 0) {
            if (keepBackPageLoaded && !tab.incognito) {
                tab.restoreCacheOnFinish = true
                runCatching { w.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK }
                // SPA back-navigation (e.g. YouTube Shorts popstate) never fires onPageFinished:
                // restore default cache mode automatically so API fetches never stick on stale cache!
                w.postDelayed({
                    if (tab.restoreCacheOnFinish) {
                        tab.restoreCacheOnFinish = false
                        runCatching {
                            w.settings.cacheMode = when {
                                tab.incognito -> WebSettings.LOAD_NO_CACHE
                                networkAware && !NetworkAdvisor.isOnline(act) -> WebSettings.LOAD_CACHE_ELSE_NETWORK
                                else -> WebSettings.LOAD_DEFAULT
                            }
                        }
                    }
                }, 1_800L)
            }
            if (steps == 1) w.goBack() else w.goBackOrForward(-steps)
            barVisible = true
            return
        }
        val idx = tabs.indexOf(tab)
        if (idx >= 0 && tab.openerId >= 0 && tabs.any { it.id == tab.openerId }) {
            closeTab(idx)
            barVisible = true
            return
        }
        tab.wipeHistoryOnBlank = true
        w?.loadUrl("about:blank")
        tab.url = ""
        tab.canBack = false
        tab.canForward = false
        barVisible = true
    }

    /** A hidden window a page opened passed the guard: bring it up (only if the user is still on the page that opened it). */
    private fun revealPopup(t: Tab) {
        if (!t.hiddenPopup) return
        val i = tabs.indexOf(t)
        if (i < 0) { t.hiddenPopup = false; return }
        val loadedUrl = t.url.ifBlank { runCatching { t.web?.url }.getOrNull().orEmpty() }
        if (loadedUrl.isBlank() || loadedUrl == "about:blank") {
            closeTab(i, recordHistory = false)
            return
        }
        t.hiddenPopup = false
        if (tabs.getOrNull(current)?.id == t.openerId) {
            current = i
            barVisible = true
        }
    }

    /**
     * A page sent this tab to another site on its own. The page the user is reading stays where it is and the
     * new site opens in a tab of its own: Back / closing that tab returns to the page, nothing is lost or looped.
     */
    private fun openRedirectInNewTab(from: Tab, url: String) {
        val i = tabs.indexOf(from)
        if (i < 0) return
        if (tabs.size >= 25) { from.web?.loadUrl(url); return }
        val now = android.os.SystemClock.uptimeMillis()
        val nt = newTab(url, from.incognito)
        nt.openerId = from.id
        nt.popupGuardUntil = now + 6000
        nt.openerHost = pageHostOf(from)
        quietNotify("Redirect opened in a new tab")
    }

    /**
     * Rewrites desktop/mobile subdomain & sticky query params when flipping Desktop Mode so sites
     * like YouTube (`www.` <-> `m.`, `app=desktop`), Wikipedia (`en.` <-> `en.m.`), IMDb, Cricbuzz,
     * Twitch, etc. immediately switch to the true desktop or true phone version instead of staying stuck.
     */
    private fun rewriteUrlForDesktopMode(rawUrl: String, toDesktop: Boolean): String {
        if (!rawUrl.startsWith("http", true) || isHandsOffHost(rawUrl)) return rawUrl
        return runCatching {
            val uri = Uri.parse(rawUrl)
            val scheme = uri.scheme ?: return rawUrl
            val origHost = uri.host ?: return rawUrl
            val h = origHost.lowercase()
            val newHost = if (toDesktop) {
                when {
                    h == "m.youtube.com" -> "www.youtube.com"
                    h.endsWith(".m.wikipedia.org") -> h.replace(".m.wikipedia.org", ".wikipedia.org")
                    h == "m.wikipedia.org" -> "www.wikipedia.org"
                    h in MOBILE_TO_WWW_HOSTS -> "www." + h.removePrefix("m.").removePrefix("mobile.")
                    h in MOBILE_TO_BARE_HOSTS -> h.removePrefix("m.").removePrefix("mobile.")
                    h.startsWith("m.") && h.count { it == '.' } >= 2 -> h.removePrefix("m.")
                    else -> origHost
                }
            } else {
                when {
                    h == "www.youtube.com" || h == "youtube.com" -> "m.youtube.com"
                    h.endsWith(".wikipedia.org") && !h.endsWith(".m.wikipedia.org") -> {
                        val sub = h.substringBefore(".wikipedia.org")
                        if (sub == "www") "en.m.wikipedia.org" else "$sub.m.wikipedia.org"
                    }
                    h == "www.imdb.com" || h == "imdb.com" -> "m.imdb.com"
                    h == "www.cricbuzz.com" || h == "cricbuzz.com" -> "m.cricbuzz.com"
                    h == "www.twitch.tv" || h == "twitch.tv" -> "m.twitch.tv"
                    else -> origHost
                }
            }
            val dropKeys = if (toDesktop) setOf("app", "m", "mobile") else setOf("app", "persist_app", "nomobile", "desktop", "force_desktop", "view")
            val rawQuery = uri.encodedQuery
            val newQuery = if (rawQuery.isNullOrEmpty()) null else {
                val kept = rawQuery.split('&').filter { part ->
                    if (part.isEmpty()) return@filter false
                    val k = part.substringBefore('=').lowercase()
                    val v = part.substringAfter('=', "").lowercase()
                    when {
                        k == "app" && toDesktop && (v == "m" || v == "mobile") -> false
                        k == "app" && !toDesktop && v == "desktop" -> false
                        k == "m" && toDesktop && v == "1" -> false
                        k == "view" && !toDesktop && v == "desktop" -> false
                        k in dropKeys && k != "app" && k != "m" && k != "view" -> false
                        else -> true
                    }
                }
                if (kept.isEmpty()) null else kept.joinToString("&")
            }
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            val pathPart = uri.encodedPath.orEmpty()
            val qPart = if (newQuery != null) "?$newQuery" else ""
            val fragPart = uri.encodedFragment?.let { "#$it" }.orEmpty()
            "$scheme://$newHost$portPart$pathPart$qPart$fragPart"
        }.getOrDefault(rawUrl)
    }

    /** Effective desktop mode for [url]: Private tabs use RAM-only override, normal tabs use per-website preference. */
    fun desktopOnFor(url: String?, tab: Tab? = null): Boolean {
        if (tab != null && tab.incognito && tab.privateDesktopOverride != null) return tab.privateDesktopOverride == true
        return SiteDesktopPrefs.effectiveDesktop(act, url, desktop)
    }

    /** Cleanly reloads [tab] into its effective desktop/mobile mode with zero stale HTTP cache or stuck zoom. */
    private fun reloadForDesktopChange(tab: Tab) {
        val w = tab.web ?: return
        val liveUrl = runCatching { w.url }.getOrNull()?.takeIf { it.startsWith("http", true) }
            ?: tab.url.takeIf { it.startsWith("http", true) }
            ?: return
        if (isHandsOffHost(liveUrl)) return
        val useDesktop = desktopOnFor(liveUrl, tab)
        val targetUrl = rewriteUrlForDesktopMode(liveUrl, useDesktop)
        w.stopLoading()
        (w as? AurexWebView)?.setPreferredUa(if (useDesktop) DESKTOP_UA else null)
        installEarlyScript(tab)
        if (!useDesktop) {
            runCatching { w.evaluateJavascript(MOBILE_RESET_JS, null) }
            runCatching { w.setInitialScale(0) }
        }
        // Bypass stale cached desktop/mobile HTML for this one toggle navigation (restored in onPageFinished!)
        tab.freshReloadOnce = true
        tab.loadedDesktop = useDesktop
        runCatching { w.settings.cacheMode = WebSettings.LOAD_NO_CACHE }
        val hdr = HashMap<String, String>()
        hdr["Cache-Control"] = "no-cache"
        hdr["Pragma"] = "no-cache"
        if (dnt) hdr["DNT"] = "1"
        hdr["Sec-CH-Prefers-Color-Scheme"] = if (darkOnFor(targetUrl, tab)) "dark" else "light"
        AppLang.webHeader()?.let { hdr["Accept-Language"] = it }
        w.loadUrl(targetUrl, hdr)
    }

    /** Applies docked vs floating toolbar mode immediately across all open tabs. */
    fun syncToolbarViewport() {
        val wantFloat = overlayToolbar && !barTop
        tabs.forEach { t ->
            installEarlyScript(t)
            val w = t.web ?: return@forEach
            if (!t.isHome && !isHandsOffHost(t.url)) {
                val js = if (wantFloat) FLOATING_BAR_INSET_JS
                else "(function(){try{var e=document.getElementById('__axFloatPad');if(e)e.remove();}catch(ex){}})();"
                runCatching { w.evaluateJavascript(js, null) }
            }
        }
    }

    fun toggleDesktop() {
        desktop = !desktop
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            val useDesk = desktopOnFor(t.url, t)
            // Instagram keeps the phone's own user agent whatever the switch says (see AurexWebView.setPreferredUa).
            (w as? AurexWebView)?.setPreferredUa(if (useDesk) DESKTOP_UA else null)
            w.settings.apply {
                useWideViewPort = true
                loadWithOverviewMode = true
            }
            if (!useDesk) runCatching { w.setInitialScale(0) }
            installEarlyScript(t)
        }
        tabs.getOrNull(current)?.let { cur ->
            if (!cur.isHome) reloadForDesktopChange(cur)
        }
        save()
        notify(if (desktop) "Desktop site on" else "Mobile site on")
    }

    /** Sets website-specific Desktop/Mobile mode (`null` = follow global default) and reloads matching open tabs. */
    fun setSiteDesktop(host: String, mode: Boolean?) {
        val key = SiteDesktopPrefs.hostKey(host)
        if (key.isEmpty()) return
        SiteDesktopPrefs.set(act, key, mode)
        tabs.forEach { t ->
            if (SiteDesktopPrefs.hostKey(t.url) == key && !t.isHome) {
                val w = t.web ?: return@forEach
                val useDesk = desktopOnFor(t.url, t)
                (w as? AurexWebView)?.setPreferredUa(if (useDesk) DESKTOP_UA else null)
                if (!useDesk) runCatching { w.setInitialScale(0) }
                installEarlyScript(t)
                if (t === tabs.getOrNull(current) || t === splitSecondaryTab) {
                    reloadForDesktopChange(t)
                }
            }
        }
        val msg = when (mode) {
            true -> "Desktop site on for $key"
            false -> "Mobile site on for $key"
            null -> "Site view reset to default"
        }
        notify(msg)
    }

    /** Toggles Desktop/Mobile mode for the current website (or globally when on Start Page). */
    fun toggleDesktopForSite(tab: Tab) {
        if (tab.isHome || !tab.url.startsWith("http", true)) {
            toggleDesktop()
            return
        }
        val host = SiteDesktopPrefs.hostKey(tab.url)
        if (host.isEmpty()) {
            toggleDesktop()
            return
        }
        if (tab.incognito) {
            val next = !desktopOnFor(tab.url, tab)
            tab.privateDesktopOverride = next
            tab.web?.let { w ->
                (w as? AurexWebView)?.setPreferredUa(if (next) DESKTOP_UA else null)
                if (!next) runCatching { w.setInitialScale(0) }
                installEarlyScript(tab)
                reloadForDesktopChange(tab)
            }
            notify(if (next) "Desktop site on for this private tab" else "Mobile site on for this private tab")
            return
        }
        val next = !desktopOnFor(tab.url, tab)
        // If matching global default again, clear per-site override so global toggles continue to control it.
        setSiteDesktop(host, if (next == desktop) null else next)
    }

    fun readerMode(tab: Tab) {
        val w = tab.web
        if (w == null || tab.isHome) {
            notify("Open an article first")
            return
        }
        val hex = String.format(Locale.US, "#%06X", 0xFFFFFF and effectiveAccent)
        w.evaluateJavascript(ReaderEngine.buildScript(hex)) { raw ->
            val r = raw?.trim('"').orEmpty()
            when {
                r == "exit" -> notify("Reader mode closed")
                r.startsWith("ok:") -> {
                    val m = r.removePrefix("ok:").toIntOrNull() ?: 1
                    notify("Reader mode · ~$m min read")
                }
                else -> notify("No article found on this page")
            }
        }
    }

    fun readAloud(tab: Tab) {
        if (tts.active) {
            tts.stop()
            notify("Read aloud stopped")
            return
        }
        val w = tab.web
        if (w == null || tab.isHome) {
            notify("Open a webpage first")
            return
        }
        w.evaluateJavascript(ReaderEngine.EXTRACT_TEXT_JS) { raw ->
            val decoded = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            tts.start(tab.title.ifBlank { hostOf(tab.url) }, decoded) { err -> notify(err) }
        }
    }

    fun printOrExportPdf(tab: Tab) {
        val w = tab.web
        if (w == null || tab.isHome) {
            notify("Open a webpage first")
            return
        }
        if (!WebPrintHelper.printOrPdf(act, w, tab.title.ifBlank { hostOf(tab.url) })) {
            notify("Print service unavailable")
        }
    }

    fun setSiteZoom(host: String, zoom: Int?) {
        SiteZoomPrefs.set(act, host, zoom)
        tabs.forEach { t ->
            if (SiteZoomPrefs.hostKey(t.url) == SiteZoomPrefs.hostKey(host)) {
                t.web?.let { applySiteZoom(it, t.url) }
            }
        }
    }

    fun applySiteZoom(view: WebView, url: String?) {
        runCatching {
            view.settings.textZoom = SiteZoomPrefs.effectiveZoom(act, url, textZoom)
        }
    }

    /**
     * Pro Screenshot capture (see [LongShot]):
     *  - Ordinary pages: full-page auto/manual scrolling capture with smart fixed-bar hiding & off-thread stitching.
     *  - Instagram / Facebook (hands-off): instant safe 1-screen capture with zero JS injection & zero scrolling!
     */
    fun captureScreenshot(tab: Tab, singleScreen: Boolean = false) {
        if (shotSession != null) return
        val web = tab.web
        if (web == null || tab.isHome || web.width <= 0 || web.height <= 0) {
            notify("Open a webpage first to capture a screenshot")
            return
        }
        val handsOff = isHandsOffHost(runCatching { web.url }.getOrNull() ?: tab.url)
        barVisible = false
        val title = tab.title.ifBlank { hostOf(tab.url).ifBlank { "Webpage" } }
        val pageBg = if (darkOnFor(tab.url, tab)) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
        dismissScreenshot()
        val session = LongShot(web, pageBg, singleScreenOnly = singleScreen, noJsMode = handsOff) { res, message ->
            shotSession = null
            barVisible = true
            if (res != null) {
                screenshot = ScreenshotData(
                    width = res.width,
                    height = res.height,
                    fullPage = !singleScreen,
                    title = title,
                    screens = res.screens,
                    background = res.background,
                    sessionDir = res.sessionDir,
                    strips = res.strips,
                    inlineBitmap = res.inlineBitmap,
                    readyPngFile = res.readyPngFile
                )
                res.limitNote?.let { notify(it) }
            } else if (message != null) {
                notify(message)
            }
        }
        shotSession = session
        session.start()
    }

    fun dismissScreenshot() {
        val old = screenshot
        screenshot = null
        old?.dispose()
    }

    fun cancelShot() {
        shotSession?.cancel()
    }

    private val safeFileRx = Regex("[^a-zA-Z0-9_-]")
    private fun shotFileName(data: ScreenshotData, asJpg: Boolean): String {
        val safeName = data.title.replace(safeFileRx, "_").take(36).ifBlank { "page" }
        val ext = if (asJpg) "jpg" else "png"
        return "Aurex_${safeName}_${System.currentTimeMillis()}.$ext"
    }

    private fun pruneShotExportCache(dir: java.io.File, keepNewest: Int = 3) {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        if (files.size <= keepNewest) return
        for (i in keepNewest until files.size) runCatching { files[i].delete() }
    }

    /** Saves the screenshot (streaming lossless PNG of unlimited length, or compact JPG) atomically to Pictures/AurexBrowser. */
    fun saveScreenshot(
        data: ScreenshotData,
        asJpg: Boolean = false,
        topFrac: Float = 0f,
        bottomFrac: Float = 1f,
        onDone: (Boolean) -> Unit
    ) {
        if (!data.beginExport()) { onDone(false); return }
        Thread {
            val fileName = shotFileName(data, asJpg)
            val mime = if (asJpg) "image/jpeg" else "image/png"
            val ok = try {
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime)
                        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/AurexBrowser")
                        put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val uri = act.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    if (uri == null) {
                        false
                    } else {
                        val written = runCatching {
                            act.contentResolver.openOutputStream(uri)?.use { out ->
                                ShotExporter.export(data, asJpg, topFrac, bottomFrac, out)
                            } == true
                        }.getOrDefault(false)
                        if (written) {
                            val doneVals = android.content.ContentValues().apply {
                                put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                            }
                            runCatching { act.contentResolver.update(uri, doneVals, null, null) }
                            true
                        } else {
                            runCatching { act.contentResolver.delete(uri, null, null) }
                            false
                        }
                    }
                } else {
                    val dir = act.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)?.apply { mkdirs() } ?: act.filesDir
                    val dst = java.io.File(dir, fileName)
                    val written = dst.outputStream().use { out -> ShotExporter.export(data, asJpg, topFrac, bottomFrac, out) }
                    if (!written) runCatching { dst.delete() }
                    written
                }
            } catch (_: Throwable) {
                false
            } finally {
                data.endExport()
            }
            act.runOnUiThread {
                if (ok) Haptics.fire(null, Hx.SUCCESS)
                notify(if (ok) "Saved to Pictures/AurexBrowser" else "Save failed")
                onDone(ok)
            }
        }.start()
    }

    /** Copies the screenshot image URI straight to the Android clipboard so it can be pasted into any app. */
    fun copyScreenshot(
        data: ScreenshotData,
        asJpg: Boolean = false,
        topFrac: Float = 0f,
        bottomFrac: Float = 1f,
        onDone: (Boolean) -> Unit = {}
    ) {
        if (!data.beginExport()) { onDone(false); return }
        Thread {
            val file = try {
                val dir = java.io.File(act.cacheDir, "shots").apply { mkdirs() }
                pruneShotExportCache(dir, keepNewest = 3)
                val f = java.io.File(dir, shotFileName(data, asJpg))
                val written = f.outputStream().use { out -> ShotExporter.export(data, asJpg, topFrac, bottomFrac, out) }
                if (written) f else { runCatching { f.delete() }; null }
            } catch (_: Throwable) {
                null
            } finally {
                data.endExport()
            }
            act.runOnUiThread {
                val ok = if (file != null) {
                    runCatching {
                        val uri = androidx.core.content.FileProvider.getUriForFile(act, "${act.packageName}.files", file)
                        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newUri(act.contentResolver, "Screenshot", uri))
                        true
                    }.getOrDefault(false)
                } else false
                if (ok) Haptics.fire(null, Hx.SUCCESS)
                notify(if (ok) "Screenshot copied" else "Couldn't copy screenshot")
                onDone(ok)
            }
        }.start()
    }

    /** Opens the share sheet with the trimmed streaming PNG or compact JPG screenshot. */
    fun shareScreenshot(
        data: ScreenshotData,
        asJpg: Boolean = false,
        topFrac: Float = 0f,
        bottomFrac: Float = 1f,
        onDone: () -> Unit = {}
    ) {
        if (!data.beginExport()) { onDone(); return }
        Thread {
            val mime = if (asJpg) "image/jpeg" else "image/png"
            val file = try {
                val dir = java.io.File(act.cacheDir, "shots").apply { mkdirs() }
                pruneShotExportCache(dir, keepNewest = 3)
                val f = java.io.File(dir, shotFileName(data, asJpg))
                val written = f.outputStream().use { out -> ShotExporter.export(data, asJpg, topFrac, bottomFrac, out) }
                if (written) f else { runCatching { f.delete() }; null }
            } catch (_: Throwable) {
                null
            } finally {
                data.endExport()
            }
            act.runOnUiThread {
                if (file == null) {
                    notify("Unable to share screenshot")
                } else {
                    runCatching {
                        val uri = androidx.core.content.FileProvider.getUriForFile(act, "${act.packageName}.files", file)
                        val intent = Intent(Intent.ACTION_SEND)
                            .setType(mime)
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        intent.clipData = ClipData.newRawUri("", uri)
                        act.startActivity(Intent.createChooser(intent, "Share Screenshot"))
                    }.onFailure { notify("Unable to share screenshot") }
                }
                onDone()
            }
        }.start()
    }

    fun applySettings() {
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            runCatching {
                w.settings.apply {
                    @SuppressLint("SetJavaScriptEnabled")
                    javaScriptEnabled = jsEnabled
                    blockNetworkImage = blockImages
                    textZoom = SiteZoomPrefs.effectiveZoom(act, t.url, this@BrowserState.textZoom)
                    mediaPlaybackRequiresUserGesture = !autoplay
                    javaScriptCanOpenWindowsAutomatically = !(popupBlock || adblock)
                }
                (w as? AurexWebView)?.setPreferredUa(if (desktopOnFor(t.url, t)) DESKTOP_UA else null)
                CookieManager.getInstance().setAcceptThirdPartyCookies(w, !t.incognito && thirdPartyCookies)
                val sd = darkOnFor(t.url, t)
                w.setBackgroundColor(if (sd) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt())
                installEarlyScript(t)
            }
        }
    }

    fun updateFilters() {
        blocker.refresh(true)
        notify("Updating filter lists…")
    }

    // ── Library actions (Separate Normal & Private Bookmark Vaults) ──────────
    private fun bookmarkListFor(privateMode: Boolean) = if (privateMode) privateBookmarks else bookmarks
    fun bookmarkFoldersFor(privateMode: Boolean) = if (privateMode) privateBookmarkFolders else bookmarkFolders

    private fun ensureFolderRegistered(rawFolder: String, privateMode: Boolean): String {
        val clean = rawFolder.trim().take(40)
        if (clean.isEmpty()) return ""
        val folders = bookmarkFoldersFor(privateMode)
        val existing = folders.firstOrNull { it.equals(clean, ignoreCase = true) }
        if (existing != null) return existing
        folders.add(clean)
        markBookmarksDirty(privateMode)
        return clean
    }

    /** Private bookmarks ALWAYS open in Private mode; Normal bookmarks open in Normal mode. */
    fun openBookmark(bm: Bookmark, privateMode: Boolean) {
        val url = bm.url.trim()
        if (url.isBlank()) return
        val cur = tabs.getOrNull(current)
        if (privateMode) {
            if (cur != null && cur.incognito) {
                load(cur, url)
            } else {
                val emptyPrivIdx = tabs.indexOfFirst { it.incognito && it.isHome }
                if (emptyPrivIdx >= 0) {
                    val t = tabs[emptyPrivIdx]; selectTab(t); load(t, url)
                } else {
                    newTab(url, incognito = true, defer = false, select = true)
                }
            }
        } else {
            if (cur != null && !cur.incognito) {
                load(cur, url)
            } else {
                val emptyNormIdx = tabs.indexOfFirst { !it.incognito && it.isHome }
                if (emptyNormIdx >= 0) {
                    val t = tabs[emptyNormIdx]; selectTab(t); load(t, url)
                } else {
                    newTab(url, incognito = false, defer = false, select = true)
                }
            }
        }
    }

    private fun markBookmarksDirty(privateMode: Boolean) {
        if (privateMode) privateBookmarksDirty = true else bookmarksDirty = true
    }

    fun toggleBookmark(tab: Tab) {
        if (tab.url.isBlank()) return
        val isPriv = tab.incognito
        val list = bookmarkListFor(isPriv)
        val existing = list.firstOrNull { it.url == tab.url }
        if (existing != null) {
            list.remove(existing)
            markBookmarksDirty(isPriv)
            notify(if (isPriv) "Private bookmark removed" else "Bookmark removed")
        } else {
            list.add(0, Bookmark(tab.url, tab.title, System.currentTimeMillis()))
            markBookmarksDirty(isPriv)
            notify(if (isPriv) "Saved to Private bookmarks" else "Bookmark saved")
        }
        save()
    }

    fun isBookmarked(url: String, privateMode: Boolean = false): Boolean =
        bookmarkListFor(privateMode).any { it.url == url }

    fun removeBookmark(bm: Bookmark, privateMode: Boolean = false) {
        val list = bookmarkListFor(privateMode)
        if (list.remove(bm)) {
            markBookmarksDirty(privateMode)
            save()
        }
    }

    fun normalizeBookmarkUrl(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    }

    fun addCustomBookmark(rawUrl: String, rawTitle: String, privateMode: Boolean = false, folder: String = ""): Boolean {
        val url = normalizeBookmarkUrl(rawUrl)
        if (url.isBlank() || hostOf(url).isBlank()) {
            notify("Enter a valid website link")
            return false
        }
        val title = rawTitle.trim().ifBlank { hostOf(url).removePrefix("www.") }.take(64)
        val effFolder = ensureFolderRegistered(folder, privateMode)
        val list = bookmarkListFor(privateMode)
        val existingIdx = list.indexOfFirst { it.url.equals(url, ignoreCase = true) }
        if (existingIdx >= 0) {
            list[existingIdx] = list[existingIdx].copy(url = url, title = title, folder = effFolder)
            notify("Bookmark updated")
        } else {
            list.add(0, Bookmark(url, title, System.currentTimeMillis(), effFolder))
            notify(if (privateMode) "Added to Private bookmarks" else "Bookmark added")
        }
        markBookmarksDirty(privateMode)
        save()
        return true
    }

    fun updateBookmark(old: Bookmark, rawTitle: String, rawUrl: String, privateMode: Boolean = false, folder: String = old.folder): Boolean {
        val list = bookmarkListFor(privateMode)
        val idx = list.indexOf(old)
        if (idx < 0) return false
        val url = normalizeBookmarkUrl(rawUrl)
        if (url.isBlank() || hostOf(url).isBlank()) {
            notify("Enter a valid website link")
            return false
        }
        val title = rawTitle.trim().ifBlank { hostOf(url).removePrefix("www.") }.take(64)
        val effFolder = ensureFolderRegistered(folder, privateMode)
        list[idx] = old.copy(url = url, title = title, folder = effFolder)
        markBookmarksDirty(privateMode)
        save()
        notify("Bookmark updated")
        return true
    }

    /** Reorders a bookmark from [fromIndex] to [toIndex] (used by Home Screen jiggle drag-and-drop). */
    fun reorderBookmark(fromIndex: Int, toIndex: Int, privateMode: Boolean = false) {
        val list = bookmarkListFor(privateMode)
        if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) return
        val moved = list.removeAt(fromIndex)
        list.add(toIndex, moved)
        markBookmarksDirty(privateMode)
        save()
    }

    /** Reorders a bookmark by URL (safe inside filtered folders as well as root). */
    fun reorderBookmarkByUrl(fromUrl: String, toUrl: String, privateMode: Boolean = false) {
        if (fromUrl == toUrl) return
        val list = bookmarkListFor(privateMode)
        val fromIdx = list.indexOfFirst { it.url == fromUrl }
        val toIdx = list.indexOfFirst { it.url == toUrl }
        if (fromIdx < 0 || toIdx < 0 || fromIdx == toIdx) return
        val moved = list.removeAt(fromIdx)
        list.add(toIdx, moved)
        markBookmarksDirty(privateMode)
        save()
    }

    fun createBookmarkFolder(rawName: String, privateMode: Boolean = false): String? {
        val clean = rawName.trim().take(40)
        if (clean.isEmpty()) { notify("Enter a folder name"); return null }
        val folders = bookmarkFoldersFor(privateMode)
        val dup = folders.firstOrNull { it.equals(clean, ignoreCase = true) }
        if (dup != null) { notify("Folder \"$dup\" already exists"); return dup }
        folders.add(clean)
        markBookmarksDirty(privateMode)
        save()
        notify("Folder \"$clean\" created")
        return clean
    }

    fun renameBookmarkFolder(oldName: String, newRawName: String, privateMode: Boolean = false): Boolean {
        val clean = newRawName.trim().take(40)
        if (clean.isEmpty()) { notify("Enter a folder name"); return false }
        val folders = bookmarkFoldersFor(privateMode)
        val idx = folders.indexOfFirst { it.equals(oldName, ignoreCase = true) }
        if (idx < 0) return false
        if (folders.any { it.equals(clean, ignoreCase = true) && !it.equals(oldName, ignoreCase = true) }) {
            notify("Folder \"$clean\" already exists"); return false
        }
        folders[idx] = clean
        val list = bookmarkListFor(privateMode)
        for (i in list.indices) {
            if (list[i].folder.equals(oldName, ignoreCase = true)) list[i] = list[i].copy(folder = clean)
        }
        markBookmarksDirty(privateMode)
        save()
        notify("Folder renamed to \"$clean\"")
        return true
    }

    fun deleteBookmarkFolder(folderName: String, deleteBookmarks: Boolean, privateMode: Boolean = false) {
        bookmarkFoldersFor(privateMode).removeAll { it.equals(folderName, ignoreCase = true) }
        val list = bookmarkListFor(privateMode)
        if (deleteBookmarks) {
            list.removeAll { it.folder.equals(folderName, ignoreCase = true) }
        } else {
            for (i in list.indices) {
                if (list[i].folder.equals(folderName, ignoreCase = true)) list[i] = list[i].copy(folder = "")
            }
        }
        markBookmarksDirty(privateMode)
        save()
        notify(if (deleteBookmarks) "Folder and bookmarks deleted" else "Folder removed · bookmarks moved to main list")
    }

    fun reorderBookmarkFolder(fromIndex: Int, toIndex: Int, privateMode: Boolean = false) {
        val folders = bookmarkFoldersFor(privateMode)
        if (fromIndex !in folders.indices || toIndex !in folders.indices || fromIndex == toIndex) return
        val moved = folders.removeAt(fromIndex)
        folders.add(toIndex, moved)
        markBookmarksDirty(privateMode)
        save()
    }

    fun moveBookmarksToFolder(items: Collection<Bookmark>, targetFolder: String, privateMode: Boolean = false) {
        if (items.isEmpty()) return
        val effFolder = ensureFolderRegistered(targetFolder, privateMode)
        val urls = items.map { it.url }.toHashSet()
        val list = bookmarkListFor(privateMode)
        var moved = 0
        for (i in list.indices) {
            val b = list[i]
            if (b.url in urls && b.folder != effFolder) { list[i] = b.copy(folder = effFolder); moved++ }
        }
        if (moved > 0) {
            markBookmarksDirty(privateMode)
            save()
            val dest = effFolder.ifBlank { "Main list" }
            notify(if (moved == 1) "Moved to $dest" else "Moved $moved bookmarks to $dest")
        }
    }

    fun importBookmarksHtml(html: String, privateMode: Boolean = false): Int {
        val parsed = BookmarkCodec.importHtml(html)
        if (parsed.isEmpty()) return 0
        val list = bookmarkListFor(privateMode)
        val existing = list.map { it.url }.toHashSet()
        var added = 0
        for (b in parsed) {
            if (existing.add(b.url)) {
                val effF = if (b.folder.isNotBlank()) ensureFolderRegistered(b.folder, privateMode) else ""
                list.add(0, if (effF != b.folder) b.copy(folder = effF) else b)
                added++
            }
        }
        if (added > 0) { markBookmarksDirty(privateMode); save() }
        return added
    }

    /** Opens the interactive Home Screen Shortcut editor (customize name & icon image before pinning). */
    fun addToHomeScreen(tab: Tab) {
        val url = tab.url.trim()
        if (tab.isHome || (!url.startsWith("https://", true) && !url.startsWith("http://", true))) {
            notify("Open a webpage first")
            return
        }
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(act)) {
            notify("Launcher does not support pinned shortcuts")
            return
        }
        val defaultName = VideoPage.clean(tab.title).ifBlank { hostOf(url).removePrefix("www.").ifBlank { "Web App" } }.take(32)
        homeShortcutPrompt = HomeShortcutPrompt(url = url, defaultLabel = defaultName, favicon = tab.favicon)
    }

    /** Pins a customized webpage shortcut (user-edited name + optional custom image icon) to the Android Home screen. */
    fun pinHomeShortcut(url: String, customLabel: String, iconSource: Bitmap?, isCustomImage: Boolean) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("https://", true) && !cleanUrl.startsWith("http://", true)) return
        val label = customLabel.trim().ifBlank { hostOf(cleanUrl).removePrefix("www.").ifBlank { "Web App" } }.take(32)
        val iconBmp = buildShortcutIcon(iconSource, label, isCustomImage)
        val launchIntent = Intent(act, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(cleanUrl)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val uniqueId = "aurex_web_${cleanUrl.hashCode()}_${(System.currentTimeMillis() and 0xFFFFF).toString(36)}"
        val shortcut = androidx.core.content.pm.ShortcutInfoCompat.Builder(act, uniqueId)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(androidx.core.graphics.drawable.IconCompat.createWithAdaptiveBitmap(iconBmp))
            .setIntent(launchIntent)
            .build()
        val ok = runCatching {
            androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(act, shortcut, null)
        }.getOrDefault(false)
        notify(if (ok) "Added '$label' to Home screen" else "Could not pin shortcut")
    }

    private fun buildShortcutIcon(iconSource: Bitmap?, label: String, isCustomImage: Boolean): Bitmap {
        val size = 192
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val filterPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        if (isCustomImage && iconSource != null && iconSource.width > 0 && iconSource.height > 0) {
            // Full-bleed center-cropped square so every Android launcher shapes it like a native app icon!
            val side = minOf(iconSource.width, iconSource.height)
            val sx = (iconSource.width - side) / 2
            val sy = (iconSource.height - side) / 2
            val srcRect = android.graphics.Rect(sx, sy, sx + side, sy + side)
            val dstRect = android.graphics.Rect(0, 0, size, size)
            canvas.drawBitmap(iconSource, srcRect, dstRect, filterPaint)
            return out
        }
        val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1C2333.toInt()
        }
        val rect = android.graphics.RectF(0f, 0f, size.toFloat(), size.toFloat())
        canvas.drawRect(rect, bgPaint)
        if (iconSource != null && iconSource.width >= 16 && iconSource.height >= 16) {
            val pad = 48
            val dst = android.graphics.Rect(pad, pad, size - pad, size - pad)
            canvas.drawBitmap(iconSource, null, dst, filterPaint)
        } else {
            val ch = label.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "A"
            val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF0A84FF.toInt()
                textSize = 96f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                textAlign = android.graphics.Paint.Align.CENTER
            }
            val fm = tp.fontMetrics
            val y = size * 0.5f - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(ch, size * 0.5f, y, tp)
        }
        return out
    }

    fun deleteHistory(entry: HistoryEntry) {
        history.remove(entry); historyDirty = true; save()
    }

    /** Removes all history visits for canonical [host] (merges www/m/mobile variants cleanly). */
    fun deleteHistoryForHost(host: String) {
        val clean = canonicalFrequentHost(host)
        if (clean.isEmpty()) return
        val before = history.size
        history.removeAll { canonicalFrequentHost(hostOf(it.url)) == clean }
        if (history.size != before) {
            historyDirty = true
            save()
            notify("Removed ${friendlySiteName(clean)} from history")
        }
    }

    fun deleteHistoryMany(entries: Collection<HistoryEntry>) {
        if (entries.isEmpty()) return
        val ids = entries.map { it.id }.toHashSet()
        val before = history.size
        history.removeAll { it.id in ids }
        val removed = (before - history.size).coerceAtLeast(0)
        if (removed > 0) {
            historyDirty = true
            save()
            notify(if (removed == 1) "Deleted 1 history item" else "Deleted $removed history items")
        }
    }

    /** Number of history entries visited within the last [windowMs] milliseconds (<= 0 means all). */
    fun historyCountWithin(windowMs: Long): Int {
        if (windowMs <= 0L) return history.size
        val cutoff = System.currentTimeMillis() - windowMs
        return history.count { it.time >= cutoff }
    }

    /** Clears history entries within the last [windowMs] milliseconds (e.g. 1 hour, 1 day, 7 days, 30 days). */
    fun clearHistoryWithin(windowMs: Long, label: String) {
        if (windowMs <= 0L) {
            clearHistory()
            return
        }
        val cutoff = System.currentTimeMillis() - windowMs
        val before = history.size
        history.removeAll { it.time >= cutoff }
        val removed = (before - history.size).coerceAtLeast(0)
        if (removed > 0) {
            historyDirty = true
            save()
            notify("Cleared $removed from $label")
        } else {
            notify("No history in $label")
        }
    }

    /** Reopens selected history entries in browser tabs (first active, remaining deferred to save RAM). */
    fun reopenHistoryMany(entries: List<HistoryEntry>) {
        val urls = entries.map { it.url.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
        if (urls.isEmpty()) return
        if (urls.size == 1) {
            val active = tabs.getOrNull(current)
            if (active != null && active.isHome && !active.incognito) {
                load(active, urls[0])
            } else {
                newTab(urls[0], incognito = false, defer = false, select = true)
            }
            notify("Reopened page")
            return
        }
        var opened = 0
        for (u in urls) {
            if (tabs.size >= 60) break
            newTab(u, incognito = false, defer = opened > 0, select = opened == 0)
            opened++
        }
        if (opened > 0) notify("Reopened $opened tabs")
    }

    /** Saves selected history entries into Normal bookmarks (skipping duplicates). */
    fun bookmarkHistoryMany(entries: List<HistoryEntry>) {
        if (entries.isEmpty()) return
        val existing = bookmarks.map { it.url }.toHashSet()
        var added = 0
        val now = System.currentTimeMillis()
        for (h in entries) {
            if (h.url.isNotBlank() && existing.add(h.url)) {
                bookmarks.add(0, Bookmark(h.url, h.title.ifBlank { hostOf(h.url) }, now))
                added++
            }
        }
        if (added > 0) {
            bookmarksDirty = true
            save()
            notify(if (added == 1) "Bookmarked 1 page" else "Bookmarked $added pages")
        } else {
            notify("Already bookmarked")
        }
    }

    /** Opens selected bookmarks in browser tabs (first active, remaining deferred to save RAM). */
    fun openBookmarksMany(items: List<Bookmark>, privateMode: Boolean) {
        val urls = items.map { it.url.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
        if (urls.isEmpty()) return
        var opened = 0
        for (u in urls) {
            if (tabs.size >= 60) break
            newTab(u, incognito = privateMode, defer = opened > 0, select = opened == 0)
            opened++
        }
        if (opened > 0) notify(if (opened == 1) "Opened bookmark" else "Opened $opened tabs")
    }

    /** Removes a batch of selected bookmarks cleanly. */
    fun removeBookmarksMany(items: Collection<Bookmark>, privateMode: Boolean) {
        if (items.isEmpty()) return
        val urls = items.map { it.url }.toHashSet()
        val list = if (privateMode) privateBookmarks else bookmarks
        val before = list.size
        list.removeAll { it.url in urls }
        val removed = (before - list.size).coerceAtLeast(0)
        if (removed > 0) {
            if (privateMode) privateBookmarksDirty = true else bookmarksDirty = true
            save()
            notify(if (removed == 1) "Bookmark removed" else "Removed $removed bookmarks")
        }
    }

    /** Shares one or multiple selected bookmarks via Android Share sheet. */
    fun shareBookmarksMany(items: List<Bookmark>) {
        val valid = items.filter { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
        if (valid.isEmpty()) return
        if (valid.size == 1) { share(valid[0].url); return }
        val text = valid.joinToString("\n\n") { b ->
            val t = b.title.trim().takeIf { it.isNotEmpty() && !it.equals(b.url, true) }
            if (t != null) "$t\n${b.url}" else b.url
        }
        share(text)
    }

    /** Shares one or multiple selected history URLs via Android Share sheet. */
    fun shareHistoryMany(entries: List<HistoryEntry>) {
        val valid = entries.filter { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
        if (valid.isEmpty()) return
        if (valid.size == 1) {
            share(valid[0].url)
            return
        }
        val text = valid.joinToString("\n\n") { h ->
            val t = h.title.trim().takeIf { it.isNotEmpty() && !it.equals(h.url, true) }
            if (t != null) "$t\n${h.url}" else h.url
        }
        share(text)
    }

    fun clearHistory() {
        historyClearedEarly = true; history.clear(); historyDirty = true; MediaHubStore.clearOnlineWatchHistory(act); SearchSuggestions.clearSearches(act); save(); notify("History cleared")
    }

    // ── Cookies: the Meta login survives "clear" ──────────────────────────────
    // Wiping the Instagram / Facebook cookies makes the next visit a brand-new, never-seen device that has to log
    // in again from the same IP. That "new device + fresh login" event is a top trigger for checkpoints, locks and
    // bans. So clearing cookies removes everything EXCEPT the Meta sites' cookies (device id, session, csrf).
    private class KeptCookie(val url: String, val domain: String, val name: String, val value: String)

    private val META_COOKIE_SITES = listOf(
        "https://www.instagram.com/" to "instagram.com",
        "https://m.instagram.com/" to "instagram.com",
        "https://i.instagram.com/" to "instagram.com",
        "https://accountscenter.instagram.com/" to "instagram.com",
        "https://www.facebook.com/" to "facebook.com",
        "https://m.facebook.com/" to "facebook.com",
        "https://web.facebook.com/" to "facebook.com",
        "https://auth.meta.com/" to "meta.com",
        "https://www.meta.com/" to "meta.com",
        "https://www.threads.net/" to "threads.net",
        "https://www.threads.com/" to "threads.com",
        "https://www.messenger.com/" to "messenger.com"
    )
    /** Cookies the sites mark HttpOnly (the cookie manager hands them over without the flag, so it is put back). */
    private val META_HTTP_ONLY = setOf("sessionid", "xs", "datr", "sb", "fr", "rur", "auth_token", "ct0", "sid_tt", "sessionid_ss")

    private fun snapshotMetaCookies(): List<KeptCookie> {
        val cm = CookieManager.getInstance()
        val out = ArrayList<KeptCookie>()
        for ((url, domain) in META_COOKIE_SITES) {
            val raw = runCatching { cm.getCookie(url) }.getOrNull() ?: continue
            for (part in raw.split(';')) {
                val kv = part.trim()
                val i = kv.indexOf('=')
                if (i > 0) out.add(KeptCookie(url, domain, kv.substring(0, i), kv.substring(i + 1)))
            }
        }
        return out.distinctBy { it.domain + "|" + it.name + "|" + it.value }
    }

    private fun restoreMetaCookies(keep: List<KeptCookie>) {
        if (keep.isEmpty()) return
        val cm = CookieManager.getInstance()
        for (c in keep) {
            val httpOnly = if (c.name in META_HTTP_ONLY) "; HttpOnly" else ""
            // RFC 6265: __Host- cookies MUST be host-only (no Domain attribute) or Chromium silently rejects them!
            val domainAttr = if (c.name.startsWith("__Host-", ignoreCase = true)) "" else "; Domain=." + c.domain
            runCatching {
                cm.setCookie(c.url, c.name + "=" + c.value + domainAttr + "; Path=/; Secure; Max-Age=31536000" + httpOnly)
            }
        }
        runCatching { cm.flush() }
    }

    /** Removes every cookie except the Meta (Instagram / Facebook / Threads) login. */
    private fun removeCookiesKeepingMeta() {
        val keep = snapshotMetaCookies()
        CookieManager.getInstance().removeAllCookies { restoreMetaCookies(keep) }
    }

    /**
     * Clears WebStorage (`localStorage` / `IndexedDB`) for every origin EXCEPT hands-off social origins
     * so Instagram / Facebook never end up with valid session cookies + suddenly wiped device localStorage
     * (which looks like a stolen/replayed cookie jar and triggers checkpoints!).
     */
    private fun clearWebStorageKeepingSocial() {
        runCatching {
            val ws = WebStorage.getInstance()
            ws.getOrigins { raw ->
                val map = raw as? Map<*, *> ?: return@getOrigins
                for (k in map.keys) {
                    val origin = k?.toString().orEmpty()
                    if (origin.isNotEmpty() && !isNoCookieReplayHost(origin)) {
                        runCatching { ws.deleteOrigin(origin) }
                    }
                }
            }
        }
    }

    // ── Advanced Privacy & Security Helpers ──────────────────────────────────

    fun isSiteAdblockOn(host: String): Boolean {
        if (!adblock) return false
        val h = host.trim().lowercase().removePrefix("www.")
        if (h.isEmpty()) return true
        return !sitePrivacy.get(h).adblockOff
    }

    fun isSiteFingerprintOn(host: String): Boolean {
        if (!fingerprintShield) return false
        val h = host.trim().lowercase().removePrefix("www.")
        if (h.isEmpty()) return true
        return !sitePrivacy.get(h).fingerprintOff
    }

    fun applyDohSettings() {
        AurexDns.configure(dohMode, dohCustomUrl)
        save()
    }

    fun clearDataOnExitIfEnabled() {
        if (!clearOnExitHistory && !clearOnExitCookies && !clearOnExitCache) return
        if (clearOnExitHistory) {
            historyClearedEarly = true
            history.clear()
            historyDirty = true
            tabs.forEach { runCatching { it.web?.clearHistory() } }
            MediaHubStore.clearOnlineWatchHistory(act); SearchSuggestions.clearSearches(act)
            prefs.edit().remove("history").apply()
        }
        if (clearOnExitCookies) {
            removeCookiesKeepingMeta()
            clearWebStorageKeepingSocial()
        }
        if (clearOnExitCache) {
            tabs.forEach { runCatching { it.web?.clearCache(true) } }
        }
    }

    /** Clears cookies for a single site without touching other logins. */
    fun clearCookiesForSite(host: String) {
        val h = host.trim().lowercase().removePrefix("www.")
        if (h.isEmpty()) return
        runCatching {
            val cm = CookieManager.getInstance()
            listOf("https://$h/", "https://www.$h/", "http://$h/").forEach { origin ->
                val raw = cm.getCookie(origin) ?: return@forEach
                raw.split(';').forEach { pair ->
                    val name = pair.substringBefore('=').trim()
                    if (name.isNotEmpty()) {
                        cm.setCookie(origin, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
                        cm.setCookie(origin, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.$h; Path=/")
                    }
                }
            }
            cm.flush()
        }
        notify("Cookies cleared for $h")
    }

    private fun showBadwareWarning(tab: Tab, url: String, host: String) {
        recordBlocked(host, host, BlockCategory.BADWARE, tab)
        securityWarning = SecurityWarningState(
            tabId = tab.id,
            url = url,
            host = host,
            kind = WarningKind.BADWARE,
            title = "Suspicious site blocked",
            detail = "$host is flagged on the Badware / phishing protection list. Continuing could expose your device or personal information.",
            canBypass = true,
            onProceed = {
                badwareBypassHosts.add(host)
                securityWarning = null
                load(tab, url)
            },
            onBack = {
                securityWarning = null
                if (tab.url == url) navigateBack(tab)
            }
        )
    }

    private fun showHttpsOnlyWarning(tab: Tab, httpUrl: String, host: String) {
        securityWarning = SecurityWarningState(
            tabId = tab.id,
            url = httpUrl,
            host = host,
            kind = WarningKind.HTTPS_ONLY,
            title = "Connection is not secure",
            detail = "HTTPS-Only Mode is active, and $host does not support an encrypted HTTPS connection.",
            canBypass = true,
            onProceed = {
                httpsBypassHosts.add(host)
                securityWarning = null
                wakeWeb(tab).loadUrl(httpUrl)
            },
            onBack = {
                securityWarning = null
                if (tab.url == httpUrl) navigateBack(tab)
            }
        )
    }

    private fun recordBlocked(reqHost: String, pageHost: String, cat: BlockCategory, tab: Tab? = null) {
        countBlocked()
        act.runOnUiThread {
            if (tab?.incognito != true) privacyStats.recordOnUi(reqHost, pageHost, cat)
            if (tab != null) tab.blockedOnTab += 1
        }
    }

    fun pruneUnusedSitePermissions() {
        sitePrivacy.pruneUnusedPermissions(permAutoResetDays)
    }

    fun clearCookies() {
        removeCookiesKeepingMeta()
        clearWebStorageKeepingSocial()
        tabs.forEach { it.web?.clearCache(true) }
        notify("Cookies & site data cleared · Instagram / Facebook login kept")
    }

    fun clearCache() {
        tabs.forEach { it.web?.clearCache(true) }
        notify("Cache cleared")
    }

    fun clearBrowsingData() {
        historyClearedEarly = true; history.clear(); historyDirty = true
        MediaHubStore.clearOnlineWatchHistory(act); SearchSuggestions.clearSearches(act)
        removeCookiesKeepingMeta()
        clearWebStorageKeepingSocial()
        tabs.forEach {
            it.web?.clearCache(true)
            it.web?.clearHistory()
            it.web?.clearFormData()
        }
        save()
        notify("Browsing data cleared · Instagram / Facebook login kept")
    }

    /**
     * "Video download" master switch. Off: running video downloads are paused, the stream list and
     * the engine's look-up cache are dropped, page scanning stops and no download button is shown, so
     * the downloader holds no memory and does no background work. On: the engine warms up again and
     * the pages that are already open are scanned once more.
     */
    fun setVideoDownload(on: Boolean, quiet: Boolean = false) {
        if (videoDownload == on) return
        videoDownload = on
        VideoDl.enabled = on
        val app = act.applicationContext
        if (on) {
            YtDlpEngine.warmUpAsync(app)
            tabs.forEach { t ->
                (t.web as? AurexWebView)?.sniffEnabled = true
                if (mediaPlayerEnabled && !isHandsOffHost(t.web?.url)) t.web?.evaluateJavascript(MEDIA_JS, null)
            }
            if (!quiet) notify("Video download on")
        } else {
            val paused = downloads.pauseVideo()
            qualityPrompt = null
            lastPrefetch = ""
            YtDlpEngine.release()
            tabs.forEach { t ->
                (t.web as? AurexWebView)?.sniffEnabled = false
                t.hasGoogleVideo = false; t.media.clear(); t.videoSrcs.clear(); t.mediaRef.clear(); t.hlsUrls.clear(); t.hlsMasterUrls.clear(); t.hlsDuration.clear(); t.hlsOrder.clear(); synchronized(t.subUrls) { t.subUrls.clear() }; synchronized(t.ytSubPayloads) { t.ytSubPayloads.clear() }
            }
            if (!quiet) {
                notify(
                    if (paused > 0) "Video download off · $paused paused" else "Video download off · engine stopped"
                )
            }
        }
        save()
    }

    fun resetSettings() {
        adblock = true; popupBlock = true; httpsOnly = false; fingerprintShield = true; gpcEnabled = true
        dohMode = 0; dohCustomUrl = ""; AurexDns.configure(0, "")
        clearOnExitHistory = false; clearOnExitCookies = false; clearOnExitCache = false; permAutoResetDays = 30
        dnt = true; thirdPartyCookies = false; incognitoLock = false
        accent = 0xFF0A84FF.toInt()
        glass = 0.86f; haptics = true; hapticLevel = 3; Haptics.applyIntensity(3)
        reducedMotion = false; PerfTier.applyReducedMotion(false)
        dynamicIsland = true; NotifIsland.enabled = true; glow = true
        barTop = false; overlayToolbar = true; autoHide = true; openInApps = true; networkAware = true; textZoom = 100
        themeMode = ThemeModes.AUTO; darkWeb = DarkWebModes.ON; darkOffHosts = emptySet(); darkOnHosts = emptySet()
        backgroundPlay = true; autoPip = true; mediaFab = true; saveOnlineVideoHistory = true; MediaHubStore.setSaveOnlineVideoHistory(act, true)
        sponsorBlock = true; SponsorBlock.resetConfig(act, keepStats = false); PlayerPrefs.reset(act); autoLandscape = true; defaultVideoQuality = 0
        SiteQualityPrefs.clearAllHosts(act); siteQualityVersion++; downloadFab = true
        setVideoDownload(true, quiet = true)
        val wasDesktop = desktop; desktop = false; jsEnabled = true; blockImages = false; engine = 0; SiteZoomPrefs.clearAll(act); CustomSearchEngines.clearAll(act)
        autoplay = true; bgGlow = 1.0f; showHomeDate = true; showHomeClock = true; showHomeSites = true; showHomeFrequent = true; showRecent = true; compactUi = false; newTabBehavior = NewTabModes.START_PAGE; newTabCustomUrl = ""; SiteDesktopPrefs.clearAll(act)
        toolbarRows = 0; toolbarItems = DEFAULT_TOOLBAR_ITEMS.split(','); toolbarLeft = 0; toolbarTop = -1
        tabViewMode = 0; autoCloseTabsDays = 0; splitRatio = 0.5f; miniPipWidthFrac = 0f; closeSplitScreen(); exitMiniPip(returnToTab = false, pauseVideo = true)
        mediaPlayerEnabled = true
        alwaysBestQuality = false; swipeTabClose = true; swipeLinkTabSwitch = true; deleteLocalFiles = false; DlPrefs.reset(act); downloads.onSettingsChanged()
        swipeDlRightDelete = true; swipeDlLeftShare = true; swipeTabCardClose = true; swipeLibraryActions = true; swipeEdgeBack = true; pullToRefresh = true
        holdTabsNewTab = true; holdMenuSettings = true; holdBookmarkList = true; holdNewTabPrivate = true; tabsBottom = false; quickTabCards = false; keepBackPageLoaded = true; StartWallpaper.clear(act)
        resetMenu()
        lastDarkTheme = null; lastDarkWeb = null
        save(); applySettings()
        tabs.forEach { t -> if (wasDesktop && !t.isHome) reloadForDesktopChange(t) else t.web?.reload() }
        notify("Settings reset")
    }

    // ── Default browser ──────────────────────────────────────────────────────

    /** Refreshes whether Aurex is currently the system default browser. */
    fun refreshDefaults() {
        isDefaultBrowser = checkDefaultBrowser()
    }

    private fun checkDefaultBrowser(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = act.getSystemService(android.app.role.RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
                return@runCatching rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)
            }
        }
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val ri = act.packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
        ri?.activityInfo?.packageName == act.packageName
    }.getOrDefault(false)

    /** Opens Android's native Default Browser prompt (Android 10+ RoleManager) or Default Apps settings. */
    fun requestDefaultBrowser() {
        refreshDefaults()
        if (Build.VERSION.SDK_INT >= 29 && !isDefaultBrowser) {
            val rm = runCatching { act.getSystemService(android.app.role.RoleManager::class.java) }.getOrNull()
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)) {
                val launched = runCatching {
                    val req = rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER)
                    if (defaultRoleLauncher != null) defaultRoleLauncher.launch(req)
                    else act.startActivity(req)
                    true
                }.getOrDefault(false)
                if (launched) return
            }
        }
        openSystemDefaultApps("Choose Aurex Browser as your default browser")
    }

    private fun openSystemDefaultApps(hint: String): Boolean {
        val intents = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= 24) {
            intents.add(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
        if (Build.VERSION.SDK_INT >= 31) {
            intents.add(
                Intent(
                    android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
                    Uri.parse("package:${act.packageName}")
                )
            )
        }
        intents.add(
            Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${act.packageName}")
            )
        )
        for (i in intents) {
            val ok = runCatching {
                act.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (ok) {
                notify(hint)
                return true
            }
        }
        return false
    }

    // ── Sharing / printing / clipboard ───────────────────────────────────────
    fun share(url: String) {
        if (url.isBlank()) return
        runCatching {
            act.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url),
                    "Share link"
                )
            )
        }
    }

    fun copy(url: String, silentHaptic: Boolean = false) {
        if (url.isBlank()) return
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("URL", url))
        if (silentHaptic) snack = Snack(System.currentTimeMillis(), "Link copied")
        else notify("Link copied")
    }

    /** True for HTTP(S) or inline `data:image/...` image sources supported by [copyImage]. */
    private fun isCopyableImageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val u = url.trim()
        return u.startsWith("http://", true) || u.startsWith("https://", true) || u.startsWith("data:image/", true)
    }

    /**
     * Copies the actual image (HTTP/HTTPS or inline `data:image/...`) into Android's system clipboard
     * via [androidx.core.content.FileProvider] (`ClipData.newUri`) so it pastes cleanly into WhatsApp,
     * Telegram, Instagram, Notes, Gmail, Gboard, and HyperOS clipboard history.
     * Transcodes WebP/AVIF to lossless PNG for universal paste compatibility while keeping JPG/PNG/GIF intact.
     */
    fun copyImage(tab: Tab, imageUrl: String) {
        val u = imageUrl.trim()
        if (!isCopyableImageUrl(u)) {
            notify("Could not copy image")
            return
        }
        val app = act.applicationContext
        val ua = runCatching { tab.web?.settings?.userAgentString }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"
        val ref = tab.url.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        val ck = if (tab.incognito) null else siteCookie(u)
        Thread({
            val file: java.io.File? = try {
                val maxBytes = 20 * 1024 * 1024
                val rawBytes: ByteArray? = if (u.startsWith("data:image/", true)) {
                    val comma = u.indexOf(',')
                    if (comma <= 0) null
                    else {
                        val meta = u.substring(0, comma)
                        val payload = u.substring(comma + 1)
                        if (meta.contains(";base64", ignoreCase = true)) {
                            android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
                        } else {
                            java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                        }
                    }
                } else {
                    val rb = okhttp3.Request.Builder()
                        .url(u)
                        .header("User-Agent", ua)
                        .header("Accept", "image/png,image/jpeg,image/webp,image/gif,image/*;q=0.9,*/*;q=0.5")
                    if (!ref.isNullOrBlank()) rb.header("Referer", ref)
                    if (!ck.isNullOrBlank()) rb.header("Cookie", ck)
                    AurexHttp.shared.newCall(rb.build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body ?: return@use null
                        if (body.contentLength() > maxBytes.toLong()) return@use null
                        val bytes = body.bytes()
                        if (bytes.size > maxBytes) null else bytes
                    }
                }
                if (rawBytes == null || rawBytes.size < 12) null
                else {
                    val isPng = rawBytes[0] == 0x89.toByte() && rawBytes[1] == 0x50.toByte() &&
                        rawBytes[2] == 0x4E.toByte() && rawBytes[3] == 0x47.toByte()
                    val isJpg = rawBytes[0] == 0xFF.toByte() && rawBytes[1] == 0xD8.toByte() &&
                        rawBytes[2] == 0xFF.toByte()
                    val isGif = rawBytes[0] == 'G'.code.toByte() && rawBytes[1] == 'I'.code.toByte() &&
                        rawBytes[2] == 'F'.code.toByte() && rawBytes[3] == '8'.code.toByte()

                    val dir = java.io.File(app.cacheDir, "clipboard_images").apply { mkdirs() }
                    dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { runCatching { it.delete() } }

                    val stamp = System.currentTimeMillis()
                    if (isGif) {
                        java.io.File(dir, "img_$stamp.gif").also { it.writeBytes(rawBytes) }
                    } else if (isPng || isJpg) {
                        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                            val ext = if (isPng) "png" else "jpg"
                            java.io.File(dir, "img_$stamp.$ext").also { it.writeBytes(rawBytes) }
                        } else null
                    } else {
                        // WebP / AVIF / BMP / ICO -> transcode to lossless PNG for 100% paste compatibility
                        val bmp = android.graphics.BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                        if (bmp != null) {
                            try {
                                java.io.File(dir, "img_$stamp.png").also { f ->
                                    f.outputStream().use { out ->
                                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                                    }
                                }
                            } finally {
                                runCatching { bmp.recycle() }
                            }
                        } else null
                    }
                }
            } catch (_: Throwable) {
                null
            }
            act.runOnUiThread {
                val ok = if (file != null && file.isFile && file.length() > 0L) {
                    runCatching {
                        val uri = androidx.core.content.FileProvider.getUriForFile(act, "${act.packageName}.files", file)
                        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newUri(act.contentResolver, "Image", uri))
                        true
                    }.getOrDefault(false)
                } else false
                if (ok) Haptics.fire(null, Hx.SUCCESS)
                else Haptics.fire(null, Hx.ERROR)
                notify(if (ok) "Image copied" else "Could not copy image")
            }
        }, "aurex-copy-img").apply { isDaemon = true; start() }
    }

    /** Copies a sensitive password with Android 13+ keyboard hiding and 30-second automatic clipboard wipe. */
    fun copySecret(secret: String, label: String = "Password") {
        if (secret.isBlank()) return
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, secret)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        notify("$label copied · clears in 30s")
        act.window?.decorView?.postDelayed({
            runCatching {
                val cur = cm.primaryClip?.getItemAt(0)?.text?.toString()
                if (cur == secret) {
                    if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip()
                    else cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }, 30_000L)
    }

    /** True for link targets that belong in the long-press link context menu. */
    private fun isContextMenuUrl(url: String): Boolean {
        val u = url.trim()
        if (u.isEmpty()) return false
        val low = u.lowercase()
        return low.startsWith("http://") || low.startsWith("https://") ||
            low.startsWith("mailto:") || low.startsWith("tel:") || low.startsWith("sms:")
    }

    fun openLinkInNewTab(from: Tab, url: String) {
        val u = url.trim()
        if (u.isEmpty()) return
        val nt = newTab(u, incognito = from.incognito, defer = false, select = true)
        if (nt.id != from.id) nt.openerId = from.id
        saveSession()
    }

    fun openLinkInBackgroundTab(from: Tab, url: String) {
        val u = url.trim()
        if (u.isEmpty()) return
        val before = tabs.size
        val nt = newTab(u, incognito = from.incognito, defer = true, select = false)
        if (tabs.size > before) {
            nt.openerId = from.id
            saveSession()
            Haptics.fire(null, Hx.TICK)
            notify("Opened in background tab")
        }
    }

    /** Downloads a specific hyperlink or image directly from the long-press context menu. */
    fun downloadLink(tab: Tab, url: String, title: String? = null) {
        val u = url.trim()
        if (u.isBlank() || (!u.startsWith("http://", true) && !u.startsWith("https://", true))) {
            notify("This link cannot be downloaded")
            return
        }
        val ua = tab.web?.settings?.userAgentString
        val ref = tab.url.takeIf { it.startsWith("http", true) }
        val cookie = if (tab.incognito) null else siteCookie(u)
        val cleanName = title?.trim()?.takeIf { it.isNotBlank() }
        val hls = isHlsUrl(u)
        if (hls) {
            if (!videoDownload) {
                notify(VideoDl.OFF_HINT)
                return
            }
            askHlsQuality(tab, u, "application/vnd.apple.mpegurl", ua, ref, null, cookie, cleanName) {
                downloads.start(u, ua, null, "application/vnd.apple.mpegurl", ref, title = cleanName)
                notify("Download started")
            }
            return
        }
        if (videoDownload && YtDlpEngine.isItemUrl(u)) {
            askEngineQuality(tab, u, cleanName.orEmpty(), null)
            return
        }
        val dlItem = downloads.start(u, ua, null, null, ref, title = cleanName)
        sniffPageSha256For(tab, dlItem)
        notify("Download started")
    }

    /** Zero-cost page checksum sniffer: reads official SHA-256 from the open downloading webpage if present. */
    private fun sniffPageSha256For(tab: Tab?, item: DlItem?) {
        if (tab == null || item == null || item.kind != DlKind.FILE) return
        if (!DownloadTools.isHashableFile(item.file.name)) return
        val w = tab.web ?: return
        if (isHandsOffHost(tab.url)) return
        val pageHost = hostOf(tab.url).lowercase()
        if (pageHost == "github.com" || pageHost.endsWith(".github.com")) return
        val urlName = runCatching {
            java.net.URLDecoder.decode(item.url.substringBefore('#').substringBefore('?').substringAfterLast('/'), "UTF-8")
        }.getOrDefault("")
        val script = DownloadTools.pageSha256Script(item.originalFileName ?: item.file.name, urlName)
        runCatching {
            w.evaluateJavascript(script) { raw ->
                val hash = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull()
                if (!hash.isNullOrBlank()) downloads.attachExpectedSha256(item, hash)
            }
        }
    }

    fun download(url: String, mime: String? = null) {
        val curTab = tabs.getOrNull(current)
        val tab = if (curTab != null && (playableMedia(curTab) != null || curTab.hasVideo || YtDlpEngine.isItemUrl(curTab.url))) curTab
                  else miniPipTab?.takeIf { it.hasVideo || playableMedia(it) != null } ?: curTab
        val inlineHls = tab?.let { synchronized(it.hlsText) { it.hlsText[url] } }
        if (url.isBlank() || url.startsWith("data:") || (url.startsWith("blob:") && inlineHls.isNullOrBlank())) {
            notify("This link cannot be downloaded")
            return
        }
        val isHlsLink = !inlineHls.isNullOrBlank() || tab?.hlsUrls?.contains(url) == true || isHlsUrl(url, mime)
        if (!videoDownload) {
            // Engine is off: a plain link is still saved as an ordinary file, streams need the switch.
            if (isHlsLink) notify(VideoDl.OFF_HINT)
            else {
                downloads.start(url, tab?.web?.settings?.userAgentString, null, mime, tab?.url)
                notify("Download started")
            }
            return
        }
        // The page is asked which video is playing, because YouTube changes videos without a page
        // load and the stored tab address can be the home page.
        VideoPage.resolve(tab) { page, title ->
            val ua = tab?.web?.settings?.userAgentString
            val ref = page.ifBlank { tab?.url }
            val name = title.ifBlank { null }
            val cookie = if (tab?.incognito == true) null
            else siteCookie(url)

            // The embed player's own address: video hosts with hotlink protection only answer a request that names it.
            val frameRef = tab?.mediaRef?.get(url)
            // Sites without a quality choice: start the video that is playing right now.
            val direct = {
                val allInline = tab?.let { synchronized(it.hlsText) { it.hlsText.toMap() } }.orEmpty()
                downloads.start(
                    url, ua, null,
                    if (isHlsLink) "application/vnd.apple.mpegurl" else mime,
                    ref, cookieOverride = cookie, title = name, frameReferer = frameRef,
                    inlinePlaylist = inlineHls,
                    inlinePlaylists = allInline
                )
                notify("Download started")
            }
            val hlsOrDirect = {
                if (isHlsLink || tab?.hlsMasterUrls?.isNotEmpty() == true) askHlsQuality(tab, url, mime, ua, ref, frameRef, cookie, name, direct) else direct()
            }
            when {
                YtDlpEngine.isItemUrl(page) && !isHlsLink ->
                    askEngineQuality(tab, page, title, null)
                YtDlpEngine.isYoutubeUrl(page) && !isHlsLink ->
                    notify("Open the YouTube video page, then download")
                YtDlpEngine.isQualitySite(page) ->
                    askEngineQuality(tab, page, title, hlsOrDirect)
                else -> hlsOrDirect()
            }
        }
    }

    /**
     * Download button for pages whose video is a blob: stream with no direct link (Instagram reels
     * on the home feed, the Reels tab, stories). The post that is on screen is found through the
     * page (VideoPage), then handed to the engine with the quality sheet.
     */
    fun downloadPlayingPage() {
        if (!videoDownload) { notify(VideoDl.OFF_HINT); return }
        val tab = tabs.getOrNull(current)
        VideoPage.resolve(tab) { page, title ->
            if (YtDlpEngine.isItemUrl(page)) {
                askEngineQuality(tab, page, title, null)
            } else {
                val direct = tab?.let { playableMedia(it) }
                if (direct != null) {
                    download(direct)
                    return@resolve
                }
                val w = tab?.web
                if (w != null && page.startsWith("http", true) && !isHandsOffHost(page)) {
                    // Live on-demand scan across top frame + child embed iframes for JS-player / HLS streams
                    runCatching {
                        w.evaluateJavascript(
                            "(function(){try{if(window.__aurexScanMedia)window.__aurexScanMedia();" +
                                "var ifs=document.getElementsByTagName('iframe');" +
                                "for(var i=0;i<ifs.length;i++){try{ifs[i].contentWindow.postMessage({ax:'scanMedia'},'*');}catch(e){}}" +
                                "}catch(e){}})()",
                            null
                        )
                    }
                    act.window.decorView.postDelayed({
                        val foundAfterScan = playableMedia(tab)
                        if (foundAfterScan != null) download(foundAfterScan)
                        else askEngineQuality(tab, page, title, null)
                    }, 220L)
                } else if (page.startsWith("http", true) && !isHandsOffHost(page)) {
                    askEngineQuality(tab, page, title, null)
                } else {
                    notify("Open the reel or story first, then tap download")
                }
            }
        }
    }

    private fun sizeDetail(bytes: Long?): String =
        if (bytes != null && bytes > 0) "≈ " + formatBytes(bytes) else ""

    /** Typical total bitrate (kbit/s, video only) of a height, used when a site gives no size at all. */
    private fun typicalKbps(h: Int): Int = when {
        h >= 2160 -> 16000
        h >= 1440 -> 9000
        h >= 1080 -> 4200
        h >= 720 -> 2300
        h >= 480 -> 1100
        h >= 360 -> 650
        h >= 240 -> 330
        else -> 160
    }

    /**
     * Size of every height: the site's own number when it has one, else scaled from the nearest known
     * height, else from a typical bitrate x duration. Second = true when the number is a prediction.
     */
    private fun predictSizes(heights: List<Int>, media: YtDlpEngine.ResolvedMedia): Map<Int, Pair<Long, Boolean>> {
        val known = media.sizeByHeight.filterValues { it > 0 }
        val out = HashMap<Int, Pair<Long, Boolean>>()
        heights.forEach { h ->
            val real = known[h]
            out[h] = when {
                real != null -> real to false
                known.isNotEmpty() -> {
                    val hk = known.keys.minByOrNull { kotlin.math.abs(it - h) }
                    val kv = if (hk != null && hk > 0) known[hk] else null
                    if (hk != null && kv != null) ((kv * Math.pow(h.toDouble() / hk, 1.5)).toLong()) to true
                    else 0L to true
                }
                media.durationSec > 0 ->
                    (((typicalKbps(h) + 128) * 1000.0 / 8.0 * media.durationSec).toLong()) to true
                else -> 0L to true
            }
        }
        return out
    }

    private fun buildQualityOptions(media: YtDlpEngine.ResolvedMedia, isYt: Boolean): List<QualityOption> {
        var heights = media.heights.filter { it >= 144 }
        if (heights.isEmpty() && isYt) {
            // Never trap YouTube videos in Audio-only when a client returned only audio/duration!
            heights = listOf(1080, 720, 480, 360).filter { DeviceCaps.supportsHeight(it) }
        }
        val sizes = predictSizes(heights, media)
        val opts = ArrayList<QualityOption>()
        heights.forEach { h ->
            val (bytes, guess) = sizes[h] ?: (0L to true)
            opts.add(QualityOption(MediaTools.labelForHeight(h), sizeDetail(bytes), h, bytes = bytes, guess = guess))
            if (h in media.hdrHeights) {
                val hb = bytes + bytes / 10
                opts.add(QualityOption(MediaTools.labelForHeight(MediaTools.hdrOf(h)), sizeDetail(hb), MediaTools.hdrOf(h), bytes = hb, guess = guess))
            }
        }
        val m4a = YtDlpEngine.predictAudioBytes(media, YtQuality.M4A)
        val mp3 = YtDlpEngine.predictAudioBytes(media, YtQuality.MP3)
        val mp3Exact = media.bestAudioExt == "mp3" && media.audioBytes > 0L
        val m4aExact = media.directM4aExactBytes > 0L || (media.bestAudioExt == "m4a" && media.audioBytes > 0L)
        opts.add(QualityOption("MP3", "audio only", audioQuality = YtQuality.MP3, bytes = mp3, guess = !mp3Exact))
        opts.add(QualityOption("M4A", "audio only", audioQuality = YtQuality.M4A, bytes = m4a, guess = !m4aExact))
        return opts
    }

    /** Quality sheet fed by the engine (0ms cache + instant ~20ms YouTube WebView read + non-blocking exact upgrade). */
    private fun askEngineQuality(tab: Tab?, page: String, title: String, fallback: (() -> Unit)?) {
        if (alwaysBestQuality) {
            startUniversalFor(tab, page, YtQuality.BEST, title)
            return
        }
        val isYt = YtDlpEngine.isYoutubeUrl(page)
        val prompt = QualityPrompt(title.ifBlank { hostOf(page) })
        prompt.onPick = { o ->
            qualityPrompt = null
            val aq = o.audioQuality
            if (aq != null) startUniversalFor(tab, page, aq, title, estBytes = o.bytes)
            else startUniversalFor(tab, page, YtQuality.BEST, title, o.height, estBytes = o.bytes)
        }
        // Fast path 1: 0ms RAM cache hit -> render immediately with ZERO spinner!
        // On YouTube, only short-circuit completely if cache already includes 1080p+; otherwise also merge live WebView qualities!
        val cached = if (tab?.incognito == true) null else YtDlpEngine.peekCached(page)
        val cacheHasFullHd = cached != null && (!isYt || cached.heights.any { it >= 1080 })
        if (cached != null && (cached.heights.any { it >= 144 } || !isYt)) {
            prompt.options = buildQualityOptions(cached, isYt)
            prompt.loading = false
            qualityPrompt = prompt
            if (cacheHasFullHd) return
        }
        qualityPrompt = prompt
        val cookies = if (tab?.incognito == true) null else siteCookie(page)
        val appCtx = act.applicationContext
        var webViewMedia: YtDlpEngine.ResolvedMedia? = null

        fun mergeYoutubeMedia(a: YtDlpEngine.ResolvedMedia?, b: YtDlpEngine.ResolvedMedia?): YtDlpEngine.ResolvedMedia? {
            if (a == null) return b
            if (b == null) return a
            val mergedH = (a.heights + b.heights).filter { it >= 144 && DeviceCaps.supportsHeight(it) }.distinct().sortedDescending()
            val mergedHdr = (a.hdrHeights + b.hdrHeights).filter { it >= 1080 }.distinct().sortedDescending()
            val mergedSizes = HashMap<Int, Long>(a.sizeByHeight)
            b.sizeByHeight.forEach { (h, sz) -> if (sz > 0L && (mergedSizes[h] ?: 0L) <= 0L) mergedSizes[h] = sz }
            return YtDlpEngine.ResolvedMedia(
                title = b.title.ifBlank { a.title },
                choices = if (b.choices.isNotEmpty()) b.choices else a.choices,
                userAgent = b.userAgent ?: a.userAgent,
                heights = mergedH,
                sizeByHeight = mergedSizes,
                durationSec = if (b.durationSec > 0.0) b.durationSec else a.durationSec,
                audioBytes = maxOf(a.audioBytes, b.audioBytes),
                hdrHeights = mergedHdr,
                directM4aUrl = b.directM4aUrl ?: a.directM4aUrl,
                directM4aHeaders = if (b.directM4aUrl != null) b.directM4aHeaders else a.directM4aHeaders,
                directM4aExactBytes = if (b.directM4aExactBytes > 0L) b.directM4aExactBytes else a.directM4aExactBytes,
                bestAudioExt = b.bestAudioExt ?: a.bestAudioExt,
                audioBitrateKbps = if (b.audioBitrateKbps > 0.0) b.audioBitrateKbps else a.audioBitrateKbps,
                audioTracks = if (b.audioTracks.isNotEmpty()) b.audioTracks else a.audioTracks,
                subtitles = if (b.subtitles.isNotEmpty()) b.subtitles else a.subtitles
            )
        }

        // Fast path 2 (~20ms): on YouTube, read live movie_player levels + ytInitialPlayerResponse directly from WebView!
        val web = tab?.web
        if (isYt && web != null) {
            val wantVid = YtThumb.idOf(page).orEmpty()
            val ytJs = "(function(){try{" +
                "var mp=document.getElementById('movie_player')||document.getElementById('shorts-player')||document.querySelector('.html5-video-player');" +
                "var map={hd2160:2160,hd1440:1440,hd1080:1080,hd720:720,large:480,medium:360,small:240,tiny:144};" +
                "var hs={},sz={},hdr={},dur=0,aud=0;" +
                "if(mp&&mp.getDuration){var d=mp.getDuration();if(isFinite(d)&&d>0)dur=d;}" +
                "if(mp&&mp.getAvailableQualityLevels){var lv=mp.getAvailableQualityLevels()||[];for(var i=0;i<lv.length;i++){var h=map[lv[i]];if(h)hs[h]=1;}}" +
                "var pr=window.ytInitialPlayerResponse;" +
                "var prVid=pr&&pr.videoDetails&&pr.videoDetails.videoId||'';" +
                "if(pr&&pr.streamingData&&(!'$wantVid'||prVid==='$wantVid')){" +
                "if(!dur&&pr.videoDetails&&pr.videoDetails.lengthSeconds)dur=Number(pr.videoDetails.lengthSeconds)||0;" +
                "var af=pr.streamingData.adaptiveFormats||[];" +
                "for(var j=0;j<af.length;j++){var f=af[j];if(!f)continue;var m=(f.mimeType||'').toLowerCase();var cl=Number(f.contentLength)||0;" +
                "if(m.indexOf('audio/')===0){if(cl>aud)aud=cl;}else if(m.indexOf('video/')===0&&f.height>=144){" +
                "var fh=f.height;hs[fh]=1;if(cl>(sz[fh]||0))sz[fh]=cl;" +
                "var cs=f.colorInfo&&f.colorInfo.transferCharacteristics||'';if(/SMPTEST2084|ARIB_STD_B67/i.test(cs))hdr[fh]=1;}}}" +
                "var hl=Object.keys(hs).map(Number).filter(function(x){return x>=144;}).sort(function(a,b){return b-a;});" +
                "var hdl=Object.keys(hdr).map(Number);" +
                "return JSON.stringify({h:hl,sz:sz,hdr:hdl,d:dur,a:aud});" +
                "}catch(e){return '';}})()"
            runCatching {
                web.evaluateJavascript(ytJs) { raw ->
                    if (qualityPrompt !== prompt) return@evaluateJavascript
                    val txt = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
                    val obj = runCatching { JSONObject(txt) }.getOrNull() ?: return@evaluateJavascript
                    val arr = obj.optJSONArray("h")
                    val foundH = ArrayList<Int>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val tier = DeviceCaps.tierOf(0, arr.optInt(i, 0))
                            if (tier >= 144 && DeviceCaps.supportsHeight(tier) && tier !in foundH) foundH.add(tier)
                        }
                    }
                    val dur = obj.optDouble("d", 0.0).takeIf { !it.isNaN() && it > 0.0 }
                        ?: (tab.videoDurationSec.takeIf { it > 0 }?.toDouble() ?: 0.0)
                    val audBytes = obj.optLong("a", 0L).coerceAtLeast(0L)
                    val szObj = obj.optJSONObject("sz")
                    val szMap = HashMap<Int, Long>()
                    if (szObj != null) {
                        val ks = szObj.keys()
                        while (ks.hasNext()) {
                            val k = ks.next()
                            val tier = DeviceCaps.tierOf(0, k.toIntOrNull() ?: 0)
                            val vLen = szObj.optLong(k, 0L)
                            if (tier >= 144 && vLen > 0L) szMap[tier] = vLen + audBytes
                        }
                    }
                    val hdrList = ArrayList<Int>()
                    val hArr = obj.optJSONArray("hdr")
                    if (hArr != null) {
                        for (i in 0 until hArr.length()) {
                            val tier = DeviceCaps.tierOf(0, hArr.optInt(i, 0))
                            if (tier >= 1080 && tier !in hdrList) hdrList.add(tier)
                        }
                    }
                    if (foundH.isNotEmpty()) {
                        val instantMedia = YtDlpEngine.ResolvedMedia(
                            title = title,
                            choices = emptyList(),
                            userAgent = null,
                            heights = foundH.sortedDescending(),
                            sizeByHeight = szMap,
                            durationSec = dur,
                            audioBytes = audBytes,
                            hdrHeights = hdrList.sortedDescending()
                        )
                        webViewMedia = instantMedia
                        val combined = mergeYoutubeMedia(instantMedia, cached) ?: instantMedia
                        prompt.options = buildQualityOptions(combined, isYt = true)
                        prompt.loading = false
                    }
                }
            }
        }

        // Background engine resolve: pre-warms download streams AND upgrades sheet with exact byte sizes!
        Thread {
            val media = runCatching {
                if (tab?.incognito == true) YtDlpEngine.resolveStreams(appCtx, page, null)
                else YtDlpEngine.resolveCached(appCtx, page, cookies)
            }.getOrNull()
            act.runOnUiThread {
                if (qualityPrompt !== prompt) return@runOnUiThread
                val alreadyHasVideo = !prompt.loading && prompt.options.any { it.audioQuality == null }
                val heights = media?.heights.orEmpty().filter { it >= 144 }
                if (media == null || (heights.isEmpty() && !isYt && media.audioBytes <= 0L && media.durationSec <= 0.0)) {
                    if (alreadyHasVideo) return@runOnUiThread
                    qualityPrompt = null
                    if (fallback != null) fallback()
                    else startUniversalFor(tab, page, YtQuality.BEST, title)
                    return@runOnUiThread
                }
                if (alreadyHasVideo && heights.isEmpty()) return@runOnUiThread
                val merged = if (isYt) (mergeYoutubeMedia(webViewMedia, media) ?: media) else media
                prompt.options = buildQualityOptions(merged, isYt)
                prompt.loading = false
            }
        }.start()
    }

    /**
     * Quality sheet for an HLS master playlist; starts at once when it only has one quality.
     * Always hands the MASTER playlist URL + [targetHeight] to [downloads.start] so separate
     * `#EXT-X-MEDIA:TYPE=AUDIO` tracks are preserved and muxed cleanly.
     */
    private fun askHlsQuality(
        tab: Tab?, url: String, mime: String?, ua: String?, pageRef: String?, frameRef: String?, cookie: String?,
        name: String?, direct: () -> Unit
    ) {
        // Check ALL discovered HLS master playlists first (newest first), then the passed URL:
        // guarantees sites like tube.perverzija.com & embed CDNs always show the full Quality Selection sheet!
        val rawCandidates = buildList {
            tab?.hlsMasterUrls?.toList()?.asReversed()?.forEach { add(it) }
            add(url)
        }.distinct()
        // Parse already-cached inline #EXTM3U playlists FIRST (0ms network!) before remote playlists
        val candidates = rawCandidates.sortedByDescending { cand ->
            tab?.let { synchronized(it.hlsText) { !it.hlsText[cand].isNullOrBlank() } } == true
        }.take(4)
        val knownDurSec = (tab?.videoDurationSec ?: 0).takeIf { it > 0 }?.toDouble() ?: 0.0
        val prompt = if (!alwaysBestQuality) QualityPrompt(name ?: hostOf(url)).also { qualityPrompt = it } else null
        Thread {
            var bestUrl = url
            var bestFrameRef = frameRef
            var bestCookie = cookie
            var bestInline = tab?.let { synchronized(it.hlsText) { it.hlsText[url] } }
            var variants: List<DownloadManager.HlsVariant> = emptyList()
            for (cand in candidates) {
                val cFrameRef = tab?.mediaRef?.get(cand) ?: frameRef
                val cEffRef = cFrameRef ?: pageRef
                val cCookie = if (tab?.incognito == true) null else (siteCookie(cand) ?: cookie)
                val cInline = tab?.let { synchronized(it.hlsText) { it.hlsText[cand] } }
                val v = runCatching {
                    downloads.listHlsVariants(cand, ua, cEffRef, cCookie, inlinePlaylist = cInline, knownDurationSec = knownDurSec)
                }.getOrDefault(emptyList())
                if (v.size > variants.size) {
                    variants = v
                    bestUrl = cand
                    bestFrameRef = cFrameRef
                    bestCookie = cCookie
                    bestInline = cInline
                }
                if (variants.size > 1) break
            }
            act.runOnUiThread {
                if (prompt != null && qualityPrompt !== prompt) return@runOnUiThread
                if (variants.size < 2) {
                    if (prompt != null) qualityPrompt = null
                    direct()
                    return@runOnUiThread
                }
                if (alwaysBestQuality || prompt == null) {
                    val best = variants.first()
                    downloads.start(
                        bestUrl, ua, null, "application/vnd.apple.mpegurl", pageRef,
                        cookieOverride = bestCookie, title = name,
                        qualityLabel = MediaTools.qualityLabel(best.width, best.height),
                        frameReferer = bestFrameRef, targetHeight = best.height,
                        estBytesHint = best.estBytes, inlinePlaylist = bestInline,
                        inlinePlaylists = tab?.let { synchronized(it.hlsText) { it.hlsText.toMap() } }.orEmpty()
                    )
                    notify("Download started · best quality")
                    return@runOnUiThread
                }
                prompt.options = variants.map { v ->
                    val label = MediaTools.qualityLabel(v.width, v.height)
                    QualityOption(label, sizeDetail(v.estBytes), v.height, hlsUrl = v.url, bytes = v.estBytes, guess = true)
                }
                prompt.onPick = { o ->
                    qualityPrompt = null
                    downloads.start(
                        bestUrl, ua, null, "application/vnd.apple.mpegurl", pageRef,
                        cookieOverride = bestCookie, title = name, qualityLabel = o.label,
                        frameReferer = bestFrameRef, targetHeight = o.height,
                        estBytesHint = o.bytes, inlinePlaylist = bestInline,
                        inlinePlaylists = tab?.let { synchronized(it.hlsText) { it.hlsText.toMap() } }.orEmpty()
                    )
                    notify("Download started · ${o.label}")
                }
                prompt.loading = false
            }
        }.start()
    }

    /** Looks the playing video up in the background, so Play and Download are instant later. */
    private fun prefetchPage(tab: Tab, url: String) {
        // The look-up starts the engine for every video page: never while "Video download" is off.
        if (!videoDownload || tab.incognito || blockImages || !url.startsWith("http", true) || !YtDlpEngine.isItemUrl(url)) return
        val allowPrefetch = if (YtDlpEngine.isYoutubeUrl(url)) {
            NetworkAdvisor.isOnline(act) && !NetworkAdvisor.isSlowOrDataSaver(act)
        } else {
            NetworkAdvisor.shouldPrefetch(act, networkAware)
        }
        if (!allowPrefetch) return
        if (isHandsOffHost(url)) return   // Instagram: only ever looked up when the user asks
        val id = YT_VIDEO_ID_RE.find(url)?.groupValues?.get(1)
        val key = if (id != null && YtDlpEngine.isYoutubeUrl(url)) "https://www.youtube.com/watch?v=$id" else url
        if (key == lastPrefetch) return
        lastPrefetch = key
        val cookies = siteCookie(key)
        val appCtx = act.applicationContext
        // Starts almost at once: the lookup runs on its own thread and the engine is already warm, so
        // waiting for the page only delayed the quality list / Play / Download that come after it.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            YtDlpEngine.prefetch(appCtx, key, cookies)
        }, 300L)
    }

    /**
     * Universal video/audio download of the page [pageUrl] (any site the engine understands).
     * [title] names the file; when it is null and [pageUrl] is the open page, the page's own
     * video title is used.
     */
    fun downloadUniversal(pageUrl: String, quality: YtQuality, title: String? = null) {
        if (!videoDownload) { notify(VideoDl.OFF_HINT); return }
        if (!YtDlpEngine.canTry(pageUrl)) {
            notify("Open a page with a video first")
            return
        }
        val tab = tabs.getOrNull(current)
        val live = runCatching { tab?.web?.url }.getOrNull()
        val samePage = tab != null && (tab.url == pageUrl || live == pageUrl)
        if (samePage && (YtDlpEngine.isYoutubeUrl(pageUrl) || YtDlpEngine.isInstagramUrl(pageUrl) || YtDlpEngine.isOkUrl(pageUrl))) {
            // Ask the page for the real video id + title (see VideoPage).
            VideoPage.resolve(tab) { page, t -> startUniversalFor(tab, page, quality, title ?: t) }
        } else {
            val t = title ?: if (samePage) VideoPage.clean(tab?.title) else null
            startUniversalFor(tab, pageUrl, quality, t)
        }
    }

    private fun startUniversalFor(
        tab: Tab?, pageUrl: String, quality: YtQuality, title: String?, height: Int = 0, estBytes: Long = 0L
    ) {
        if (!YtDlpEngine.canTry(pageUrl)) {
            notify("Open a page with a video first")
            return
        }
        // YouTube home / feeds / channels are not one video: nothing to download from them.
        if (YtDlpEngine.isYoutubeUrl(pageUrl) && !YtDlpEngine.isItemUrl(pageUrl)) {
            notify("Open a YouTube video first (not the home page), then download")
            return
        }
        // Media links the page exposed are kept as backup sources for sites WITHOUT their own
        // extractor (HLS / DASH / MP4 behind the player).
        val onThisPage = tab != null && (tab.url == pageUrl || runCatching { tab.web?.url }.getOrNull() == pageUrl)
        val backup = if (onThisPage) universalCandidates(tab) else emptyList()
        downloads.startUniversal(
            pageUrl,
            quality,
            tab?.web?.settings?.userAgentString,
            useCookies = tab?.incognito != true,
            title = title?.takeIf { it.isNotBlank() },
            altUrls = backup,
            height = height,
            altRefs = backup.mapNotNull { u -> tab?.mediaRef?.get(u)?.let { r -> u to r } }.toMap(),
            estBytesHint = estBytes.takeIf { it > 0L } ?: (YtDlpEngine.peekCached(pageUrl)?.let { m ->
                if (quality.audio) {
                    YtDlpEngine.predictAudioBytes(m, quality)
                } else {
                    val ph = MediaTools.plainHeight(height)
                    if (ph > 0) m.sizeByHeight[ph] else m.sizeByHeight.maxByOrNull { it.key }?.value
                }
            } ?: 0L)
        )
        notify("Download started" + if (height > 0) " · " + MediaTools.labelForHeight(height) else "")
    }

    private fun mediaRank(tab: Tab, u: String): Int {
        var score = if (u in tab.hlsUrls) maxOf(mediaScore(u), 135) else mediaScore(u)
        if (u in tab.hlsMasterUrls) {
            // Master HLS playlists carry all quality variants: always rank above any single-quality variant playlist!
            score += 220
        } else if (u in tab.hlsUrls) {
            val dur = tab.hlsDuration[u] ?: 0
            score += when {
                dur in 1..45 -> -180
                dur >= 120 -> 130
                dur > 45 -> 80
                else -> 60
            }
        }
        if (u in tab.videoSrcs) score += 15
        return score
    }

    private fun universalCandidates(tab: Tab?): List<String> {
        if (tab == null) return emptyList()
        if (YtDlpEngine.isItemUrl(tab.url)) return emptyList()
        val directStreams = (listOfNotNull(tab.activeMedia) + tab.media.toList())
            .filter { it.startsWith("http", true) && !isSegmentUrl(it) && !isUnwantedMediaUrl(it) && (isMediaUrl(it) || it in tab.videoSrcs || it in tab.hlsUrls) && mediaRank(tab, it) > 0 }
            .filter { YtDlpEngine.isBackupSource(tab.url, it) }
            .distinct()
            .sortedByDescending { mediaRank(tab, it) }
            .take(4)
        // Include external embed player iframe URLs (e.g. embedded Vimeo, ok.ru, Streamtape, anime hosts)
        // so yt-dlp can extract even when the outer wrapper page itself has no extractor!
        val embedFrames = tab.mediaRef.values
            .filter { it.startsWith("http", true) && it != tab.url && !sameSite(tab.url, it) && !isUnwantedMediaUrl(it) }
            .distinct()
            .take(2)
        return (directStreams + embedFrames).distinct().take(6)
    }

    fun playableMedia(tab: Tab): String? {
        fun orderOf(u: String): Int = tab.hlsOrder[u] ?: 0
        fun isAllowedMedia(u: String): Boolean {
            if (u.isBlank() || u.startsWith("data:")) return false
            val isVerifiedHls = u in tab.hlsUrls
            val hasInline = isVerifiedHls && synchronized(tab.hlsText) { !tab.hlsText[u].isNullOrBlank() }
            if (u.startsWith("blob:")) return hasInline
            if (!isVerifiedHls && (isSegmentUrl(u) || isUnwantedMediaUrl(u))) return false
            if ((tab.hlsDuration[u] ?: 0) in 1..8) return false
            return isVerifiedHls || isMediaUrl(u) || u in tab.videoSrcs
        }
        val active = tab.activeMedia?.takeIf { isAllowedMedia(it) && mediaRank(tab, it) > 0 }
        val discovered = tab.media.asSequence()
            .filter { isAllowedMedia(it) && mediaRank(tab, it) > 0 }
            .maxWithOrNull(compareBy<String> { mediaRank(tab, it) }.thenBy { tab.hlsDuration[it] ?: 0 }.thenBy { orderOf(it) })
        val dRank = if (discovered != null) mediaRank(tab, discovered) else Int.MIN_VALUE
        val aRank = if (active != null) mediaRank(tab, active) else Int.MIN_VALUE
        return when {
            discovered != null && discovered in tab.hlsUrls && dRank > 0 && (active == null || dRank >= aRank) -> discovered
            active != null && (discovered == null || aRank >= dRank) -> active
            discovered != null && dRank > 0 -> discovered
            !active.isNullOrBlank() -> active
            else -> null
        }
    }

    /** Audio track that matches an adaptive video stream, if the page exposed one. */
    fun playableAudio(tab: Tab?, videoUrl: String?): String? {
        if (tab == null || videoUrl == null) return null
        val videoKind = if (videoUrl in tab.hlsUrls) "HLS" else mediaKind(videoUrl)
        // Only adaptive streams are split into separate video/audio tracks.
        // Pairing an arbitrary MP3 with a normal MP4 usually breaks playback.
        if (videoKind != "HLS" && videoKind != "DASH") return null
        val videoHost = runCatching { URI(videoUrl).host }.getOrNull()
        return tab.media.asSequence()
            .filter { it != videoUrl && !it.startsWith("blob:") && !it.startsWith("data:") }
            .filter { isMediaUrl(it) }
            .filter { runCatching { URI(it).host }.getOrNull() == videoHost }
            .filter { candidate ->
                val kind = mediaKind(candidate)
                if (kind == "AUDIO") return@filter true
                if (kind != "HLS" && kind != "DASH") return@filter false
                val lower = candidate.lowercase()
                lower.contains("audio") || lower.contains("/aud") ||
                    lower.contains("aac") || lower.contains("aud_")
            }
            .maxByOrNull { mediaScore(it) }
    }

    /** Asks MainActivity to enter browser PiP (used by the YouTube background option). */
    fun enterBrowserPip(): Boolean = (act as? MainActivity)?.enterBrowserPip() == true

    /** Runs a snippet against the page's PiP helper (window.__lqPip) in the current tab. */
    /** A PiP video must be able to resume itself without a fresh tap. */
    fun allowMediaResume() {
        runCatching { tabs.getOrNull(current)?.web?.settings?.mediaPlaybackRequiresUserGesture = false }
    }

    /** Until this time (epoch-ms) a video that was playing in PiP counts as trusted content. */
    @Volatile var pipTrustUntil = 0L

    /**
     * Quality change without leaving the player: the page's own <video> switches to [url] in place and continues
     * at the same position. [done] gets: start | unsupported | nov | err (see PIP_JS setSource).
     */
    fun switchPageSource(url: String, targetHeight: Int = 0, done: (String) -> Unit) {
        val w = tabs.getOrNull(current)?.web ?: run { done("nov"); return }
        w.evaluateJavascript(
            "(function(){try{var p=window.__lqPip;return (p&&p.setSource)?p.setSource(" +
                org.json.JSONObject.quote(url) + "," + targetHeight + "):'nov';}catch(e){return 'err';}})()"
        ) { raw -> done(raw.orEmpty().trim('"')) }
    }

    /** Outcome of the last [switchPageSource]: pending | ok | fail | "" */
    fun pageSourceState(done: (String) -> Unit) {
        val w = tabs.getOrNull(current)?.web ?: run { done("fail"); return }
        w.evaluateJavascript("(function(){try{return window.__lqSrc||'';}catch(e){return '';}})()") { raw ->
            done(raw.orEmpty().trim('"'))
        }
    }

    fun pipCommand(call: String) {
        val w = tabs.getOrNull(current)?.web ?: return
        w.evaluateJavascript(
            "(function(){try{var p=window.__lqPip;if(p){p." + call + "}}catch(e){}})()", null
        )
    }

    private val subDataCallbacks = java.util.concurrent.ConcurrentHashMap<String, (String) -> Unit>()

    /**
     * Fetches a subtitle URL directly inside the active WebView's own JS context (main page or active iframe),
     * inheriting real session cookies, Cloudflare clearance, Origin/Referer, and YouTube PO token!
     */
    fun fetchCaptionViaPage(url: String, onDone: (String) -> Unit) {
        val w = tabs.getOrNull(current)?.web
        if (w == null || url.isBlank()) {
            onDone("")
            return
        }
        val reqId = "sub_${System.nanoTime()}"
        subDataCallbacks[reqId] = onDone
        val safeUrl = org.json.JSONObject.quote(url)
        w.evaluateJavascript(
            "(function(){try{var p=window.__lqPip;if(p&&p.fetchCaption){p.fetchCaption('$reqId',$safeUrl);return 1;}}catch(e){}return 0;})()"
        ) { res ->
            if (res != "1") {
                subDataCallbacks.remove(reqId)?.invoke("")
            }
        }
        act.window?.decorView?.postDelayed({
            subDataCallbacks.remove(reqId)?.invoke("")
        }, 7_500L)
    }

    // ── Find in page (Unified Glow Find Engine + Native WebView Fallback) ────
    fun find(tab: Tab, query: String) {
        if (query.isBlank()) {
            clearFind(tab)
            return
        }
        val wv = tab.web
        if (wv == null) {
            tab.findCurrent = 0
            tab.findTotal = 0
            return
        }
        WebGlowFind.find(wv, query, darkWebEnabled()) { cur, tot ->
            tab.findTotal = tot
            tab.findCurrent = cur
        }
    }

    fun findNext(tab: Tab, forward: Boolean) {
        val wv = tab.web ?: return
        WebGlowFind.step(wv, forward) { cur, tot ->
            tab.findTotal = tot
            tab.findCurrent = cur
        }
    }

    fun clearFind(tab: Tab) {
        tab.findCurrent = 0
        tab.findTotal = 0
        WebGlowFind.clear(tab.web)
    }

    // ── Fullscreen ───────────────────────────────────────────────────────────
    fun exitFullscreen() {
        fullscreen = null
        runCatching { fullscreenCb?.onCustomViewHidden() }
        fullscreenCb = null
    }

    // ── WebView factory ──────────────────────────────────────────────────────
    /** Toggles SponsorBlock live across all open YouTube tabs (clears skips & markers immediately when OFF). */
    fun updateSponsorBlock(on: Boolean) {
        sponsorBlock = on
        SponsorBlock.setEnabled(act, on)
        save()
        refreshSponsorBlockOnOpenTabs()
    }

    /** Syncs BrowserState flag after JSON import / reset and refreshes all open YouTube tabs live. */
    fun syncSponsorBlockFromConfig() {
        sponsorBlock = SponsorBlock.isEnabled(act)
        save()
        refreshSponsorBlockOnOpenTabs()
    }

    /** Re-applies current SponsorBlock categories, whitelist & seekbar settings to all open YouTube tabs. */
    fun refreshSponsorBlockOnOpenTabs() {
        val on = SponsorBlock.isEnabled(act)
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            val u = runCatching { w.url }.getOrNull().orEmpty().ifBlank { t.url }
            if (YtDlpEngine.isYoutubeUrl(u)) {
                if (on) attachSponsorBlock(w, u)
                else runCatching { w.evaluateJavascript(SponsorBlock.CLEAR_JS, null) }
            }
        }
    }

    /** Fetches SponsorBlock segments for YouTube watch pages and installs the skip / marker / undo engine. */
    private fun attachSponsorBlock(view: WebView, url: String) {
        val cfg = SponsorBlock.config(act)
        if (!cfg.enabled) {
            runCatching { view.evaluateJavascript(SponsorBlock.CLEAR_JS, null) }
            return
        }
        val vid = YtThumb.idOf(url) ?: return
        SponsorBlock.fetch(act, vid) { segs ->
            if (live !== this) return@fetch
            val curUrl = runCatching { view.url }.getOrNull()
            if (YtThumb.idOf(curUrl) != vid) return@fetch
            val latestCfg = SponsorBlock.config(act)
            if (!latestCfg.enabled || segs.isEmpty()) {
                runCatching { view.evaluateJavascript(SponsorBlock.CLEAR_JS, null) }
                return@fetch
            }
            val js = SponsorBlock.webInjectScript(vid, segs, latestCfg)
            runCatching { view.evaluateJavascript(js, null) }
        }
    }

    /** Applies the user's saved per-website (or global) video resolution directly to the webpage player. */
    private fun applySiteVideoQuality(view: WebView, url: String, forceReset: Boolean = false) {
        if (url.isBlank() || !url.startsWith("http", true) || isHandsOffHost(url)) return
        val want = SiteQualityPrefs.preferredFor(act, url)
        if (want <= 0 && !forceReset) return
        val js = SiteQualityPrefs.pageAutoQualityScript(want, forceReset = forceReset)
        runCatching { view.evaluateJavascript(js, null) }
    }

    /** Called whenever video quality preferences change in Settings: updates codecs & live open tabs at once. */
    fun onVideoQualityChanged() {
        tabs.forEach { t ->
            val w = t.web ?: return@forEach
            installEarlyScript(t)
            val u = runCatching { w.url }.getOrNull().orEmpty().ifBlank { t.url }
            if (u.startsWith("http", true) && !isHandsOffHost(u)) {
                applySiteVideoQuality(w, u, forceReset = true)
            }
        }
    }

    private fun webBackground(): Int = if (darkWebEnabled()) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createWeb(tab: Tab): WebView = (spareWebView?.also { spareWebView = null } ?: AurexWebView(act)).apply {
        // Fix 1: AurexWebView's init already sets LAYER_TYPE_HARDWARE, RENDERER_PRIORITY_IMPORTANT,
        // mediaPlaybackRequiresUserGesture = false, javaScriptEnabled, domStorageEnabled.
        // Only active media playback enables background renderer keep-alive (stops idle tabs from draining CPU/RAM).
        backgroundMediaActive = false
        sniffEnabled = videoDownload     // off = the stream sniffer never starts in this tab
        setBackgroundColor(webBackground())
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        settings.apply {
            javaScriptEnabled = jsEnabled
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = !(popupBlock || adblock)
            mediaPlaybackRequiresUserGesture = false
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            loadWithOverviewMode = true
            useWideViewPort = true
            offscreenPreRaster = !PerfTier.low
            loadsImagesAutomatically = !blockImages
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
            setGeolocationEnabled(true)
            cacheMode = if (tab.incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            blockNetworkImage = blockImages
            textZoom = this@BrowserState.textZoom
        }
        // Desktop-site switch; Instagram always keeps the phone's own user agent (see AurexWebView.setPreferredUa).
        setPreferredUa(if (desktop) DESKTOP_UA else null)
        // WebView adds "X-Requested-With: <this app's package name>" to every request, which tells a site
        // (Instagram included) exactly which unknown app the account is being used from. Chromium documents
        // it as a passive fingerprinting source; an empty allow-list stops it going to any site. Best effort.
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
            }
        }
        // Note: setRendererPriorityPolicy is already called in AurexWebView.init; skip duplicate.
        disableAlgorithmicDarkening(this)
        runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(this, !tab.incognito && thirdPartyCookies) }
        addJavascriptInterface(WebBridge(tab), "AurexMedia")
        // Fix 3: AurexMediaBridge handles service start/stop from JS video-state callbacks.
        addJavascriptInterface(AurexMediaBridge(tab), "AurexMediaBridge")
        // Lets the document-start script ask the filter engine before a script sends a request (see AdBlocker.NET_GUARD_JS).
        addJavascriptInterface(AdGuardBridge(tab), "AurexAdGuard")
        addJavascriptInterface(AdultBridge(tab), "AurexAdult")
        addJavascriptInterface(DarkBridge(tab), "AurexDark")
        addJavascriptInterface(DistractionBridge(tab), "AurexHide")
        addJavascriptInterface(PassBridge(tab), "AurexPass")
        enablePasskeysIfSupported(settings)
        onMediaStateChanged = { playing, _, hasNext ->
            if (tab.id == miniPipTabId) {
                miniPipHasNext = hasNext || tab.mediaHasNext || YtDlpEngine.isYoutubeUrl(tab.url) || isPureAudioSite(tab.url)
                val up = android.os.SystemClock.uptimeMillis()
                if (playing) {
                    miniPipPlaying = true
                } else if (up >= miniPipLockUntil && up >= miniPipSkipUntil && !miniPipBuffering) {
                    miniPipPlaying = false
                }
            }
        }
        setFindListener { activeOrdinal, numberOfMatches, _ ->
            tab.findTotal = numberOfMatches
            tab.findCurrent = if (numberOfMatches > 0) activeOrdinal + 1 else 0
        }
        // A finger swipe on the page decides the toolbar on its own, whether or not the page can scroll:
        // swipe up always hides it, swipe down brings it back (so a short page can never trap a hidden bar).
        // The listener only watches (returns false), the page still gets every touch.
        val dmDensity = act.resources.displayMetrics.density.coerceAtLeast(1f)
        val swipeDistance = (34f * dmDensity).coerceAtLeast(android.view.ViewConfiguration.get(act).scaledTouchSlop * 2.6f)
        val hideThreshPx = (36f * dmDensity).toInt().coerceAtLeast(36)
        val showThreshPx = (24f * dmDensity).toInt().coerceAtLeast(24)
        val minHideScrollY = (44f * dmDensity).toInt().coerceAtLeast(44)
        val topRevealY = (10f * dmDensity).toInt().coerceAtLeast(10)
        val minFlingStepPx = (5f * dmDensity).toInt().coerceAtLeast(5)
        var swipeX = 0f
        var swipeY = 0f
        var touchAnchorX = 0f
        var touchAnchorY = 0f
        var lastTouchRawY = 0f
        var downScrollY = 0
        var swipeDirSign = 0
        var swipeDone = true
        var isFingerDown = false
        var lastFingerUpAt = 0L
        var scrollAccum = 0
        var scrolledInTouch = false
        var lastResizeAt = 0L
        var barToggledAt = 0L
        var lastNonTopScrollAt = 0L
        val ptrSlopPx = (30f * dmDensity).coerceAtLeast(30f)
        val ptrMaxHorizPx = (28f * dmDensity).coerceAtLeast(28f)
        val ptrTriggerPx = (148f * dmDensity).coerceAtLeast(148f)
        val ptrTopGuardPx = (14f * dmDensity).coerceAtLeast(14f)
        val ptrReverseCancelPx = (-3.5f * dmDensity)
        var ptrEligible = false
        var ptrActive = false
        var ptrArmed = false
        var ptrStartY = 0f
        var ptrActivatedAt = 0L
        var ptrLastY = 0f
        var ptrLastMoveDy = 0f
        addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if (t != ot || b != ob) {
                lastResizeAt = android.os.SystemClock.uptimeMillis()
                scrollAccum = 0
            }
        }
        setOnTouchListener { v, ev ->
            val shot = shotSession
            if (shot != null && shot.owns(v)) {
                shot.onTouch(ev.actionMasked)
                return@setOnTouchListener false
            }
            val dcSessTouch = distractionSession?.takeIf { it.tabId == tab.id }
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    val nowDown = android.os.SystemClock.uptimeMillis()
                    tab.lastUserTouchAt = nowDown
                    tab.lastTouchY = ev.y
                    tab.lastTouchViewH = v.height.toFloat()
                    swipeX = ev.rawX; swipeY = ev.rawY
                    touchAnchorX = ev.rawX; touchAnchorY = ev.rawY
                    lastTouchRawY = ev.rawY
                    downScrollY = v.scrollY
                    swipeDirSign = 0
                    swipeDone = false
                    isFingerDown = true
                    scrollAccum = 0
                    scrolledInTouch = false
                    ptrActive = false
                    ptrArmed = false
                    ptrActivatedAt = 0L
                    ptrLastY = ev.rawY
                    ptrLastMoveDy = 0f
                    tab.ptrDomBlocked = false
                    val zoomedIn = tab.webBaseScale > 0.1f && tab.webScale > tab.webBaseScale * 1.05f
                    val inSafeZone = ev.y >= ptrTopGuardPx && (v.height <= 0 || ev.y <= v.height * 0.84f)
                    val scrollSettled = (nowDown - lastNonTopScrollAt) >= 480L
                    val liveUrlNow = runCatching { (v as? WebView)?.url }.getOrNull()
                    val onVerticalFeed = isVerticalSwipeFeedUrl(liveUrlNow) || isVerticalSwipeFeedUrl(tab.url)
                    ptrEligible = pullToRefresh && dcSessTouch == null && !onVerticalFeed && !tab.isHome && tab.error == null &&
                        !toolbarLocked && fullscreen == null && !inlinePlayer &&
                        !tab.ptrRefreshing && tab.progress >= 0.90f &&
                        !zoomedIn && inSafeZone && scrollSettled &&
                        ev.pointerCount == 1 && v.scrollY <= 0 && !v.canScrollVertically(-1)
                    if (!ptrEligible && tab.ptrProgress != 0f) tab.ptrProgress = 0f
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val nowUp = android.os.SystemClock.uptimeMillis()
                    tab.lastUserTouchAt = nowUp
                    lastFingerUpAt = nowUp
                    isFingerDown = false
                    swipeDone = true
                    if (ptrActive) {
                        val heldMs = nowUp - ptrActivatedAt
                        val deliberateHold = heldMs >= 180L
                        val notCancellingUp = ptrLastMoveDy >= ptrReverseCancelPx
                        val shouldReload = ptrArmed && tab.ptrProgress >= 1f && deliberateHold && notCancellingUp && !tab.ptrDomBlocked
                        ptrActive = false
                        ptrEligible = false
                        ptrArmed = false
                        tab.ptrProgress = 0f
                        if (shouldReload) {
                            Haptics.fire(v, Hx.TOGGLE_ON)
                            tab.ptrRefreshing = true
                            reloadTab(tab)
                        }
                    } else {
                        ptrEligible = false
                        ptrArmed = false
                        if (tab.ptrProgress != 0f) tab.ptrProgress = 0f
                    }
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    val nowCancel = android.os.SystemClock.uptimeMillis()
                    tab.lastUserTouchAt = nowCancel
                    lastFingerUpAt = nowCancel
                    isFingerDown = false
                    swipeDone = true
                    ptrActive = false
                    ptrEligible = false
                    ptrArmed = false
                    if (tab.ptrProgress != 0f) tab.ptrProgress = 0f
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                    swipeDone = true
                    ptrEligible = false
                    if (ptrActive) {
                        ptrActive = false
                        ptrArmed = false
                        tab.ptrProgress = 0f
                    }
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (ptrEligible) {
                        val domBlocked = tab.ptrDomBlocked
                        val onVerticalNow = isVerticalSwipeFeedUrl(tab.url) || isVerticalSwipeFeedUrl(runCatching { (v as? WebView)?.url }.getOrNull())
                        if (!pullToRefresh || onVerticalNow || domBlocked || toolbarLocked || ev.pointerCount > 1 || v.scrollY > 0 || scrolledInTouch) {
                            ptrEligible = false
                            if (ptrActive) {
                                ptrActive = false
                                ptrArmed = false
                                tab.ptrProgress = 0f
                            }
                        } else {
                            val dx = ev.rawX - swipeX
                            val dy = ev.rawY - swipeY
                            if (!ptrActive) {
                                if (dy < -ptrSlopPx * 0.6f || abs(dx) > ptrMaxHorizPx) {
                                    ptrEligible = false
                                } else if (dy > ptrSlopPx && dy > abs(dx) * 2.15f) {
                                    ptrActive = true
                                    swipeDone = true
                                    ptrStartY = ev.rawY
                                    ptrLastY = ev.rawY
                                    ptrLastMoveDy = 0f
                                    ptrActivatedAt = android.os.SystemClock.uptimeMillis()
                                    v.parent?.requestDisallowInterceptTouchEvent(true)
                                }
                            }
                            if (ptrActive) {
                                ptrLastMoveDy = ev.rawY - ptrLastY
                                ptrLastY = ev.rawY
                                val pull = (ev.rawY - ptrStartY).coerceAtLeast(0f)
                                val raw = pull / ptrTriggerPx
                                val prog = if (raw <= 1f) raw else 1f + (1f - 1f / (1f + (raw - 1f) * 0.55f)) * 0.30f
                                tab.ptrProgress = prog
                                if (prog >= 1f && !ptrArmed) {
                                    ptrArmed = true
                                    Haptics.fire(v, Hx.THRESHOLD)
                                } else if (prog < 0.90f && ptrArmed) {
                                    ptrArmed = false
                                    Haptics.fire(v, Hx.TICK)
                                }
                                return@setOnTouchListener true
                            }
                        }
                    }
                    if (!swipeDone && ev.pointerCount == 1) {
                        val stepY = ev.rawY - lastTouchRawY
                        lastTouchRawY = ev.rawY
                        val curSign = if (stepY < -1.5f) -1 else if (stepY > 1.5f) 1 else swipeDirSign
                        if (curSign != 0 && swipeDirSign != 0 && curSign != swipeDirSign) {
                            // Finger reversed direction mid-gesture: re-anchor so scrolling down then up works in one motion!
                            touchAnchorX = ev.rawX
                            touchAnchorY = ev.rawY
                            downScrollY = v.scrollY
                        }
                        swipeDirSign = curSign
                        val dx = ev.rawX - touchAnchorX
                        val dy = ev.rawY - touchAnchorY
                        val canAutoHide = autoHide && overlayToolbar
                        val allowHideNow = (dcSessTouch != null) || (canAutoHide && !toolbarLocked)
                        // Universal inner-CSS-scroll & short-page fallback + unified Distraction Control bar auto-hide!
                        if (allowHideNow && !tab.isHome && fullscreen == null && !inlinePlayer &&
                            abs(dy) >= swipeDistance && abs(dy) > abs(dx) * 1.35f
                        ) {
                            val nativeMoved = scrolledInTouch || abs(v.scrollY - downScrollY) >= 6
                            val next = dy > 0f
                            val nowMs = android.os.SystemClock.uptimeMillis()
                            val curVis = dcSessTouch?.hudVisible ?: barVisible
                            if ((!nativeMoved || (!curVis && next)) && nowMs - barToggledAt >= 180L) {
                                if (curVis != next) {
                                    barToggledAt = nowMs
                                    if (dcSessTouch != null) dcSessTouch.hudVisible = next else barVisible = next
                                    scrollAccum = 0
                                }
                                touchAnchorX = ev.rawX
                                touchAnchorY = ev.rawY
                                downScrollY = v.scrollY
                            }
                        }
                    }
                }
            }
            false
        }
        setOnScrollChangeListener { _, _, y, _, oldY ->
            val nowMs = android.os.SystemClock.uptimeMillis()
            val dy = y - oldY
            if (dy == 0) return@setOnScrollChangeListener
            // Ignore only tiny synthetic scroll-clamp jitter right after viewport resize (never block real user scrolling!)
            if (nowMs - lastResizeAt < 160L && !isFingerDown && abs(dy) < 16) return@setOnScrollChangeListener
            if (y > 0 || oldY > 0 || abs(dy) >= 4) lastNonTopScrollAt = nowMs
            if (abs(dy) >= 4) scrolledInTouch = true
            val dcSessScroll = distractionSession?.takeIf { it.tabId == tab.id }
            val canAutoHide = autoHide && overlayToolbar
            val allowScrollToggle = (dcSessScroll != null) || (canAutoHide && !toolbarLocked)
            if (!allowScrollToggle || tab.isHome || shotSession != null) return@setOnScrollChangeListener
            // Ignore synthetic scroll jumps from slow page loads, lazy images, or DOM reflows when the user isn't scrolling
            if (!isFingerDown && (tab.progress < 0.99f || nowMs - lastFingerUpAt > 900L)) return@setOnScrollChangeListener
            // Ignore micro overscroll-spring rebound ticks after the finger has already lifted
            if (!isFingerDown && abs(dy) < minFlingStepPx && y > topRevealY) return@setOnScrollChangeListener
            val curVis = dcSessScroll?.hudVisible ?: barVisible
            if (dy > 0) {
                if (scrollAccum < 0) scrollAccum = 0
                scrollAccum = (scrollAccum + dy).coerceAtMost(hideThreshPx * 4)
                if (curVis && scrollAccum >= hideThreshPx && y > minHideScrollY && nowMs - barToggledAt >= 180L) {
                    barToggledAt = nowMs
                    if (dcSessScroll != null) dcSessScroll.hudVisible = false else barVisible = false
                    scrollAccum = 0
                }
            } else {
                if (scrollAccum > 0) scrollAccum = 0
                scrollAccum = (scrollAccum + dy).coerceAtLeast(-showThreshPx * 4)
                if (!curVis && (scrollAccum <= -showThreshPx || y <= topRevealY) && nowMs - barToggledAt >= 180L) {
                    barToggledAt = nowMs
                    if (dcSessScroll != null) dcSessScroll.hudVisible = true else barVisible = true
                    scrollAccum = 0
                }
            }
        }
        isLongClickable = true
        setOnLongClickListener {
            if (shotSession != null || distractionSession != null || fullscreen != null || tab.isHome) return@setOnLongClickListener false
            val hit = hitTestResult
            val type = hit.type
            when (type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE,
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val fallbackUrl = if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE) hit.extra.orEmpty() else ""
                    val fallbackImg = if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                        hit.extra?.trim()?.takeIf { isCopyableImageUrl(it) }
                    } else null
                    val h = android.os.Handler(android.os.Looper.getMainLooper()) { msg ->
                        val data = msg.data
                        val resolvedUrl = data.getString("url").orEmpty().ifBlank { fallbackUrl }.trim()
                        val resolvedTitle = data.getString("title").orEmpty().trim()
                        val resolvedImg = data.getString("src")?.trim()
                            ?.takeIf { isCopyableImageUrl(it) }
                            ?: fallbackImg
                        val validLink = isContextMenuUrl(resolvedUrl)
                        if (validLink || !resolvedImg.isNullOrBlank()) {
                            Haptics.fire(this@apply, Hx.TAP)
                            linkMenu = LinkContextMenuState(
                                tabId = tab.id,
                                url = if (validLink) resolvedUrl else "",
                                title = resolvedTitle,
                                imageUrl = resolvedImg
                            )
                        }
                        true
                    }
                    requestFocusNodeHref(h.obtainMessage())
                    true
                }
                WebView.HitTestResult.IMAGE_TYPE -> {
                    val img = hit.extra?.trim().orEmpty()
                    if (isCopyableImageUrl(img)) {
                        Haptics.fire(this@apply, Hx.TAP)
                        linkMenu = LinkContextMenuState(tabId = tab.id, url = "", title = "", imageUrl = img)
                        true
                    } else false
                }
                else -> false
            }
        }
        setDownloadListener { url, ua, cd, mime, _ ->
            if (tab.hiddenPopup) {
                blocked = blocked + 1
                quietNotify("Blocked background popup download")
                return@setDownloadListener
            }
            if (url.startsWith("blob:", true)) {
                val suggestedFromCd = cd?.takeIf { it.contains("filename", true) }?.let { hdr ->
                    runCatching { android.webkit.URLUtil.guessFileName(url, hdr, mime) }.getOrNull()
                }.orEmpty()
                val jsCall = "(function(){try{" +
                    "if(typeof window.__axExportBlob==='function'){" +
                    "window.__axExportBlob(" +
                    org.json.JSONObject.quote(url) + "," +
                    org.json.JSONObject.quote(suggestedFromCd) + "," +
                    org.json.JSONObject.quote(mime.orEmpty()) + "," +
                    org.json.JSONObject.quote(tab.url) + ");" +
                    "}else{" +
                    "fetch(" + org.json.JSONObject.quote(url) + ").then(function(r){return r.blob();}).then(function(b){" +
                    "var B=window.AurexMedia;if(!B||!B.blobBegin)return;" +
                    "var id=B.blobBegin(" + org.json.JSONObject.quote(url) + "," + org.json.JSONObject.quote(suggestedFromCd) + ",b.type||" + org.json.JSONObject.quote(mime.orEmpty()) + ",b.size," + org.json.JSONObject.quote(tab.url) + ");" +
                    "if(!(id>0))return;var off=0,CH=524288;" +
                    "function nxt(){if(off>=b.size){B.blobDone(id);return;}" +
                    "var fr=new FileReader();fr.onload=function(){var s=String(fr.result||'');var i=s.indexOf(',');if(!B.blobChunk(id,i>=0?s.slice(i+1):s))return;off+=CH;setTimeout(nxt,0);};" +
                    "fr.onerror=function(){B.blobFail(id,'Read failed');};fr.readAsDataURL(b.slice(off,Math.min(off+CH,b.size)));}nxt();" +
                    "}).catch(function(e){try{window.AurexMedia&&window.AurexMedia.blobError(String(e));}catch(x){}});" +
                    "}}catch(e){try{window.AurexMedia&&window.AurexMedia.blobError(String(e));}catch(x){}}})()"
                notify("Saving download…")
                runCatching { evaluateJavascript(jsCall, null) }.onFailure { notify("This download cannot be saved") }
                return@setDownloadListener
            }
            if (url.startsWith("data:", true)) {
                val pageUrlSnap = tab.url
                val pageTitleSnap = VideoPage.clean(tab.title).ifBlank { null }
                val prefixQ = org.json.JSONObject.quote(url.take(256))
                runCatching {
                    evaluateJavascript("(function(){try{return window.__axTakeDlName?window.__axTakeDlName($prefixQ):'';}catch(e){return '';}})()") { raw ->
                        val pickedName = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull()?.takeIf { it.isNotBlank() }
                        downloads.saveDataUrl(url, pickedName, cd, mime, pageUrlSnap, pageTitleSnap)
                    }
                }.onFailure {
                    downloads.saveDataUrl(url, null, cd, mime, pageUrlSnap, pageTitleSnap)
                }
                notify("Saving download…")
                return@setDownloadListener
            }
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                notify("This download cannot be saved")
                return@setDownloadListener
            }
            val dlHost = hostOf(url).lowercase().removePrefix("www.")
            val pageHost = pageHostOf(tab)
            if (adblock && dlHost.isNotEmpty() && blocker.isBadwareHost(dlHost) && dlHost !in badwareBypassHosts) {
                recordBlocked(dlHost, pageHost, BlockCategory.BADWARE, tab)
                notify("Blocked suspicious download from $dlHost")
                return@setDownloadListener
            }
            val lowPath = url.substringBefore('?').substringBefore('#').lowercase()
            val lowCd = cd.orEmpty().lowercase()
            val lowMime = mime.orEmpty().lowercase()
            val isDangerousApk = lowMime == "application/vnd.android.package-archive" ||
                lowPath.endsWith(".apk") || lowPath.endsWith(".xapk") || lowPath.endsWith(".apks") ||
                lowCd.contains(".apk") || lowPath.endsWith(".dex") || lowPath.endsWith(".sh")
            val recentTap = (android.os.SystemClock.uptimeMillis() - tab.lastUserTouchAt) <= 12_000L
            val fromAdHost = adblock && dlHost.isNotEmpty() && blocker.blocks(dlHost)
            val isTrustedApkHost = isTrustedDownloadHost(dlHost) || isTrustedDownloadHost(pageHost)
            val isSuspiciousStreamingCrossSite = !isTrustedApkHost && dlHost.isNotEmpty() &&
                !sameSite(url, tab.url) &&
                (tab.videoPlaying || tab.videoActive || guard.knownPopNetwork(pageHost) || guard.knownPopNetwork(dlHost))
            val startSafeDownload = {
                val dlItem = downloads.start(url, ua, cd, mime, tab.url, title = VideoPage.clean(tab.title).ifBlank { null })
                sniffPageSha256For(tab, dlItem)
                notify("Download started · adaptive speed")
            }
            if (fromAdHost && !recentTap) {
                recordBlocked(dlHost, pageHost, BlockCategory.AD, tab)
                quietNotify("Blocked drive-by ad download")
                return@setDownloadListener
            }
            if (isDangerousApk && !isTrustedApkHost && (!recentTap || fromAdHost || isSuspiciousStreamingCrossSite)) {
                val shownHost = dlHost.ifBlank { pageHost.ifBlank { "this site" } }
                securityWarning = SecurityWarningState(
                    tabId = tab.id,
                    url = url,
                    host = shownHost,
                    kind = WarningKind.BADWARE,
                    title = "Confirm app package download",
                    detail = "$shownHost tried to download an Android app package (APK). Fake 'Update Player' APKs on streaming sites can harm your device. Only continue if you trust this source.",
                    canBypass = true,
                    onProceed = {
                        securityWarning = null
                        startSafeDownload()
                    },
                    onBack = {
                        securityWarning = null
                        notify("APK download cancelled")
                    }
                )
                return@setDownloadListener
            }
            startSafeDownload()
        }

        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val scheme = request.url.scheme
                if (scheme == null || (scheme != "https" && scheme != "http" && !scheme.equals("https", true) && !scheme.equals("http", true))) return null
                val url = request.url.toString()
                val reqHost = request.url.host.orEmpty()
                if (request.isForMainFrame) topHosts[tab.id] = reqHost.lowercase()
                // Instagram / Meta CDN: left completely alone. Nothing is blocked, rewritten, probed or re-requested,
                // and its CDN links (signed halves of a DASH stream) are never kept as media links: the page
                // address is what goes to the engine.
                // The same holds for every sub-request of a Meta page (Facebook, Threads ...): nothing of it is filtered.
                val isSub = !request.isForMainFrame
                val pageHost = if (isSub) pageHostOf(tab) else ""
                val handsOffPage = isSub && isHandsOffHost(pageHost)
                if (isSub && (isMetaCdnHost(reqHost) || handsOffPage)) return null
                if (reqHost.endsWith("googlevideo.com")) {
                    if (mediaDetect && isSub && !tab.hasGoogleVideo) {
                        tab.hasGoogleVideo = true
                        addMedia(tab, url)
                    }
                    return null
                }
                if (isSub && (blocker.isGithubEssential(reqHost, pageHost) || blocker.isYoutubeEssential(url, reqHost, pageHost))) return null
                if (!isSub && !isHandsOffHost(reqHost) && vetPopup(tab, url)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(EMPTY_BYTES))
                }
                if (blockAdult) {
                    val adult = if (!isSub) AdultFilter.matches(url) else AdultFilter.isAdultHost(reqHost)
                    if (adult) {
                        countBlocked()
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(EMPTY_BYTES))
                    }
                }
                if (adblock && isSub && !handsOffPage && isSiteAdblockOn(pageHost)) {
                    val hdrs = request.requestHeaders
                    val acceptHdr = hdrs?.get("Accept")
                    val reqType = blocker.inferType(url, acceptHdr, hdrs)
                    val sameHostFast = reqHost.equals(pageHost, ignoreCase = true) &&
                        (reqType == FilterEngine.T_CSS || reqType == FilterEngine.T_FONT || reqType == FilterEngine.T_MEDIA ||
                            (reqType == FilterEngine.T_IMAGE && !url.contains("/ads", true) && !url.contains("pagead", true) && !url.contains("pixel", true) && !url.contains("beacon", true)))
                    if (!sameHostFast && blocker.shouldBlockRequest(url, reqHost, pageHost, reqType, essentialsChecked = true)) {
                        val cat = blocker.classifyBlock(url, reqHost)
                        recordBlocked(reqHost, pageHost, cat, tab)
                        return if (url.contains("/youtubei/", true)) {
                            WebResourceResponse("application/json", "utf-8", ByteArrayInputStream(EMPTY_JSON_BYTES))
                        } else {
                            WebResourceResponse(
                                "text/plain", "utf-8", 403, "Blocked",
                                mapOf("Access-Control-Allow-Origin" to "*"),
                                ByteArrayInputStream(EMPTY_BYTES)
                            )
                        }
                    }
                }
                if (mediaDetect && isSub && !isStaticNonMediaUrl(url)) {
                    val frameRef = request.requestHeaders?.get("Referer") ?: request.requestHeaders?.get("referer")
                    if (looksLikeMediaFetch(request)) {
                        addMedia(tab, url, frameRef, confirmed = true)
                    } else if (Subtitles.isLikelySubtitleUrl(url)) {
                        synchronized(tab.subUrls) {
                            if (tab.subUrls.size >= 24 && !tab.subUrls.containsKey(url)) {
                                tab.subUrls.keys.firstOrNull()?.let { tab.subUrls.remove(it) }
                            }
                            tab.subUrls[url] = frameRef ?: tab.url
                        }
                    } else if (isMediaUrl(url)) {
                        addMedia(tab, url, frameRef)
                    }
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val scheme = uri.scheme?.lowercase() ?: return false
                val reqHostLower = uri.host.orEmpty().lowercase().removePrefix("www.")
                if (request.isForMainFrame && adblock && reqHostLower.isNotEmpty() &&
                    blocker.isBadwareHost(reqHostLower) && reqHostLower !in badwareBypassHosts
                ) {
                    val u = uri.toString()
                    act.runOnUiThread { showBadwareWarning(tab, u, reqHostLower) }
                    return true
                }
                if (request.isForMainFrame && httpsOnly && scheme == "http" &&
                    reqHostLower.isNotEmpty() && reqHostLower != "localhost" && !IPV4_HOST_RE.matches(reqHostLower) &&
                    reqHostLower !in httpsBypassHosts
                ) {
                    val httpUrl = uri.toString()
                    if (httpsTriedUpgrade.add(reqHostLower)) {
                        val upgraded = "https://" + httpUrl.removePrefix("http://")
                        view.loadUrl(upgraded)
                    } else {
                        act.runOnUiThread { showHttpsOnlyWarning(tab, httpUrl, reqHostLower) }
                    }
                    return true
                }
                // Instagram <-> Facebook <-> Threads sign-in and Accounts Center hop between sites with redirects.
                // The popup / redirect guards below must never cut such a hop or push it into another tab: the login
                // would restart (again and again) and that "repeated login attempts" pattern is what gets accounts locked.
                val metaNav = request.isForMainFrame && (isHandsOffHost(uri.host) || isHandsOffHost(guardPageHost(tab)))
                if (request.isForMainFrame && blockAdult && AdultFilter.matches(uri.toString())) {
                    act.runOnUiThread {
                        blocked = blocked + 1
                        notify("Adult content blocked")
                    }
                    return true
                }
                if (request.isForMainFrame && blockAdult && (scheme == "http" || scheme == "https")) {
                    val safe = AdultFilter.safeSearchUrl(uri.toString())
                    if (safe != null) {
                        view.loadUrl(safe)
                        return true
                    }
                }
                fun closeHiddenPopupNow() {
                    if (tab.hiddenPopup || (tab.url.isBlank() && tab.openerId >= 0)) {
                        act.window.decorView.post {
                            val idx = tabs.indexOf(tab)
                            if (idx >= 0 && (tab.hiddenPopup || tab.url.isBlank())) closeTab(idx, recordHistory = false)
                        }
                    }
                }
                if (request.isForMainFrame && !metaNav && vetPopup(tab, uri.toString(), request.isRedirect)) return true
                // Smart redirect guard: checks opener tab's real button/link tap so target=_blank & link-protectors work cleanly.
                val intentTabId = if (tab.openerId >= 0) tab.openerId else tab.id
                val recentTapForGuard = (android.os.SystemClock.uptimeMillis() - tab.lastUserTouchAt) <= 3_500L
                val effGesture = request.hasGesture() || recentTapForGuard || guard.hasRecentInteractiveTap(intentTabId)
                if (request.isForMainFrame && !metaNav && redirectGuard && (popupBlock || adblock) &&
                    (scheme == "http" || scheme == "https")
                ) {
                    val target = uri.toString()
                    val v = guard.assess(
                        PopupGuard.Kind.NAVIGATION, intentTabId, target, guardPageHost(tab),
                        effGesture, request.isRedirect,
                        blocker.shouldBlock(target) || guard.knownPopNetwork(target), guardStrict,
                        adultJump(target, guardPageHost(tab))
                    )
                    if (v.block) {
                        closeHiddenPopupNow()
                        act.runOnUiThread {
                            blocked = blocked + 1
                            redirectsBlocked += 1
                            quietNotifyBlocked("Redirect blocked · " + guard.hostOf(target), target)
                        }
                        return true
                    }
                    // Only split into a separate tab if the page hijacked navigation WITHOUT a user tap.
                    val here = view.url.orEmpty()
                    val now = android.os.SystemClock.uptimeMillis()
                    if (!request.isRedirect && !effGesture && v.score >= DETOUR_SCORE && here.startsWith("http", true) &&
                        !tab.hiddenPopup && now - lastDetourAt > 1200 && tabs.size < 25
                    ) {
                        lastDetourAt = now
                        act.runOnUiThread { openRedirectInNewTab(tab, target) }
                        return true
                    }
                }
                if (request.isForMainFrame && !metaNav && adblock && !guard.isSearchEngine(guardPageHost(tab)) &&
                    (request.isRedirect || !effGesture) &&
                    blocker.shouldBlock(uri.toString())
                ) {
                    closeHiddenPopupNow()
                    act.runOnUiThread { blocked = blocked + 1; quietNotifyBlocked("Blocked an ad redirect", uri.toString()) }
                    return true
                }
                val recentTouch = (android.os.SystemClock.uptimeMillis() - tab.lastUserTouchAt) <= 8_000L
                val userInitiated = request.hasGesture() || recentTouch || guard.clickMatchesSchemeOrHost(tab.id, uri.toString())

                val isBlankPopupHelper = tab.hiddenPopup || (tab.url.isBlank() && tab.openerId >= 0)
                fun closeIfBlankHelper() {
                    if (isBlankPopupHelper) {
                        act.window.decorView.post {
                            val idx = tabs.indexOf(tab)
                            if (idx >= 0 && (tab.hiddenPopup || tab.url.isBlank())) closeTab(idx)
                        }
                    }
                }

                if (scheme == "http" || scheme == "https" || scheme == "about") {
                    if (openInApps && request.isForMainFrame && !metaNav && userInitiated && scheme == "https" &&
                        shouldOpenHttpsInExternalApp(uri, view.url)
                    ) {
                        if (tryLaunchNonBrowserApp(uri)) {
                            closeIfBlankHelper()
                            return true
                        }
                    }
                    if (request.isForMainFrame && uri.toString() != "about:blank") {
                        if (scheme != "about") {
                            if (request.hasGesture()) {
                                tab.autoRedirectUrls.remove(uri.toString())
                            } else if (!request.isRedirect) {
                                val here = view.url.orEmpty()
                                if (here.startsWith("http", true)) tab.autoRedirectUrls.add(here)
                            }
                        }
                    }
                    return false
                }
                if (scheme == "blob" || scheme == "data" || scheme == "javascript" || scheme == "file" || scheme == "content") {
                    return false
                }
                val raw = uri.toString()
                val pageHost = guardPageHost(tab)
                val trustedApp = guard.isTrustedExternalScheme(scheme)
                val directSafeUserScheme = trustedApp && userInitiated && scheme != "market" && scheme != "intent"
                if ((popupBlock || adblock) && !guard.isUserTrusted(pageHost) && !directSafeUserScheme) {
                    val fromAdSource = blocker.shouldBlock(raw) || guard.knownPopNetwork(pageHost)
                    if (fromAdSource || (!userInitiated && !trustedApp)) {
                        act.runOnUiThread { blocked = blocked + 1; redirectsBlocked += 1; quietNotify("Blocked an app redirect") }
                        closeIfBlankHelper()
                        return true
                    }
                }
                if (!openInApps && scheme != "tel" && scheme != "mailto" && scheme != "sms" && scheme != "smsto" &&
                    scheme != "upi" && scheme != "tez" && scheme != "gpay" && scheme != "phonepe" &&
                    scheme != "paytmmp" && scheme != "bhim" && scheme != "credpay"
                ) {
                    if (scheme == "intent") {
                        val fb = fallbackUrlOfIntent(raw)
                        if (fb != null) { view.loadUrl(fb); return true }
                    }
                    return true
                }
                val launched = launchExternalUri(view, uri, raw)
                if (launched) closeIfBlankHelper()
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                val sdStart = darkOnFor(url, tab)
                val targetBg = if (sdStart) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
                if ((view.background as? android.graphics.drawable.ColorDrawable)?.color != targetBg) {
                    view.setBackgroundColor(targetBg)
                }
                applySiteZoom(view, url)
                if (autofillBanner?.tabId == tab.id) autofillBanner = null
                // The blank page behind a "page blocked" screen must not clear that screen.
                if (url == "about:blank" && tab.error?.startsWith("Blocked") == true) {
                    tab.progress = 1f
                    return
                }
                // Adult filter also runs here so anything that slipped past the request check is still stopped.
                if (blockAdult && AdultFilter.matches(url)) {
                    adultBlockedPage(tab, url)
                    return
                }
                lastProtectedUrl.remove(tab.id)
                tab.url = if (url == "about:blank") "" else url
                if (url.startsWith("http", true)) {
                    val siteDesk = desktopOnFor(url, tab)
                    (view as? AurexWebView)?.setPreferredUaForUrl(if (siteDesk) DESKTOP_UA else null, url)
                    val hostLow = hostOf(url).lowercase()
                    val needsCrossSiteCookies = thirdPartyCookies || isSocialOrAuthFpExemptHost(hostLow) ||
                        hostLow.contains("viralmms") || hostLow.contains("hdplay")
                    runCatching {
                        CookieManager.getInstance().setAcceptThirdPartyCookies(view, !tab.incognito && needsCrossSiteCookies)
                    }
                    tab.loadedDesktop = siteDesk
                    tab.loadedDarkWeb = darkOnFor(url, tab)
                    guard.visit(tab.id, guard.hostOf(url))
                }
                if (tab.hiddenPopup && url != "about:blank") revealPopup(tab)
                shotSession?.let { if (it.owns(view)) it.cancel() }
                if (distractionSession?.tabId == tab.id) finishDistractionMode(silent = true)
                tab.progress = 0.08f
                tab.error = null
                tab.favicon = favicon
                tab.navGen++
                tab.videoActive = false
                tab.videoPlaying = false
                tab.videoPaused = false
                tab.videoAudible = false
                tab.videoDurationSec = 0
                tab.videoWidth = 0
                tab.videoHeight = 0
                tab.videoPlayingStableSince = 0L
                tab.videoStoppedAt = 0L
                tab.audioPlaying = false
                tab.audioPaused = false
                tab.audioDurationSec = 0
                tab.audioPlayingStableSince = 0L
                tab.audioStoppedAt = 0L
                tab.mediaHasNext = false
                tab.mediaTitle = ""
                tab.mediaArtist = ""
                tab.mediaArtUrl = ""
                tab.ptrProgress = 0f
                tab.ptrDomBlocked = false
                tab.webBaseScale = 0f
                tab.webScale = 0f
                tab.activeMedia = null
                (view as? AurexWebView)?.resetMediaState()
                tab.canBack = view.canGoBack()
                tab.canForward = view.canGoForward()
                tab.hasGoogleVideo = false; tab.media.clear(); tab.videoSrcs.clear(); tab.mediaRef.clear(); tab.hlsUrls.clear(); tab.hlsMasterUrls.clear(); tab.hlsDuration.clear(); tab.hlsOrder.clear(); synchronized(tab.hlsText) { tab.hlsText.clear() }; synchronized(tab.subUrls) { tab.subUrls.clear() }; synchronized(tab.ytSubPayloads) { tab.ytSubPayloads.clear() }
                tab.findCurrent = 0; tab.findTotal = 0; tab.blockedOnTab = 0
                if (!tab.incognito && url.startsWith("http", true)) sitePrivacy.touchSite(hostOf(url))
                barVisible = true

                // Fix 3: inject visibility-spoof early (document-start) for YouTube so
                // YouTube's own scripts never see the page as hidden.
                val isYt = url.contains("youtube.com") || url.contains("youtu.be") ||
                    url.contains("youtube-nocookie.com")
                if (isYt) {
                    runCatching { view.settings.mediaPlaybackRequiresUserGesture = false }
                    view.evaluateJavascript(YT_UX_JS, null)
                }
                if (backgroundPlay && isYt) {
                    view.evaluateJavascript(AUREX_YT_VISIBILITY_JS, null)
                }
                if (tab.pendingResumeVideoMs >= 0L && url.startsWith("http", true)) {
                    view.postDelayed({
                        if (tab.pendingResumeVideoMs >= 0L && tab.web === view) injectPendingResumeVideo(tab)
                    }, 180L)
                }
            }

            /**
             * Single-page sites (YouTube!) change the address with history.pushState and never
             * fire onPageStarted / onPageFinished. Without this the tab kept the first address
             * (e.g. the YouTube home page) while a video played, and the downloader and the
             * built-in player were given that address instead of the video's.
             */
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (tab.restoreCacheOnFinish) {
                    tab.restoreCacheOnFinish = false
                    runCatching {
                        view.settings.cacheMode = when {
                            tab.incognito -> WebSettings.LOAD_NO_CACHE
                            networkAware && !NetworkAdvisor.isOnline(act) -> WebSettings.LOAD_CACHE_ELSE_NETWORK
                            else -> WebSettings.LOAD_DEFAULT
                        }
                    }
                }
                if (blockAdult && url.startsWith("http", true)) {
                    if (AdultFilter.matches(url)) {
                        adultBlockedPage(tab, url)
                        return
                    }
                    val safe = AdultFilter.safeSearchUrl(url)
                    if (safe != null && !isReload && safe != tab.url && url.substringBefore('#') != tab.url.substringBefore('#')) {
                        view.loadUrl(safe)
                        return
                    }
                    if (!isReload) {
                        view.postDelayed({
                            if (blockAdult && !isHandsOffHost(url) && runCatching { view.url }.getOrNull() == url) {
                                view.evaluateJavascript(AdultFilter.SCAN_JS, null)
                            }
                        }, 600L)
                    }
                }
                if (url.startsWith("http", true) && tab.url != url && !isReload) {
                    val prevBase = tab.url.substringBefore('#')
                    val nextBase = url.substringBefore('#')
                    tab.url = url
                    if (prevBase.isNotEmpty() && prevBase != nextBase) {
                        if (!sameVideoOrPage(prevBase, nextBase)) tab.navGen++
                        barVisible = true
                        tab.activeMedia = null
                        tab.ptrDomBlocked = isVerticalSwipeFeedUrl(url)
                        if (tab.ptrDomBlocked) tab.ptrProgress = 0f
                        tab.hasGoogleVideo = false
                        if (YtDlpEngine.isYoutubeUrl(url) && !isYoutubeMusicUrl(url)) {
                            tab.mediaTitle = ""
                            tab.mediaArtist = ""
                            tab.mediaArtUrl = ""
                        }
                        tab.media.clear(); tab.videoSrcs.clear(); tab.mediaRef.clear()
                        tab.hlsUrls.clear(); tab.hlsMasterUrls.clear(); tab.hlsDuration.clear(); tab.hlsOrder.clear(); synchronized(tab.hlsText) { tab.hlsText.clear() }; synchronized(tab.subUrls) { tab.subUrls.clear() }; synchronized(tab.ytSubPayloads) { tab.ytSubPayloads.clear() }
                        if (tab === mediaTab && (tab.videoPlaying || tab.audioPlaying)) {
                            refreshMediaInfo(tab)
                        }
                    }
                    saveSession()
                }
                attachSponsorBlock(view, url)
                applySiteVideoQuality(view, url)
                prefetchPage(tab, url)
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                // Inject before first paint so ads, popups, and white flashes never show.
                injectProtection(view, url, tab)
                pushDarkConfig(view, url, tab)
                pushHiddenItemsCss(view, url, tab)
                if (YtDlpEngine.isYoutubeUrl(url) && YtDlpEngine.isItemUrl(url)) prefetchPage(tab, url)
                if (tab.pendingResumeVideoMs >= 0L && url.startsWith("http", true)) {
                    injectPendingResumeVideo(tab)
                }
                (view as? AurexWebView)?.let { aw ->
                    aw.postDelayed({ if (runCatching { aw.url }.getOrNull() == url) aw.notifyBackdropDirty() }, 110L)
                }
            }

            override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
                super.onScaleChanged(view, oldScale, newScale)
                if (tab.webBaseScale <= 0.1f && oldScale > 0.1f) tab.webBaseScale = oldScale
                tab.webScale = newScale
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.webBaseScale = 0f
                tab.webScale = 0f
                if (url == "about:blank" && tab.error?.startsWith("Blocked") == true) {
                    tab.progress = 1f
                    return
                }
                tab.progress = 1f
                tab.canBack = view.canGoBack()
                tab.canForward = view.canGoForward()
                (view as? AurexWebView)?.let { aw ->
                    aw.notifyBackdropDirty()
                    aw.postDelayed({ aw.notifyBackdropDirty() }, 320L)
                }
                if (url == "about:blank") {
                    tab.url = ""
                    tab.title = "New tab"
                    if (tab.wipeHistoryOnBlank) {
                        tab.wipeHistoryOnBlank = false
                        tab.autoRedirectUrls.clear()
                        runCatching { view.clearHistory() }
                        tab.canBack = false
                        tab.canForward = false
                    }
                    return
                }
                tab.url = url
                tab.title = view.title?.takeIf { it.isNotBlank() && !it.startsWith("file:", true) } ?: hostOf(url)
                if (!tab.incognito && url.startsWith("http")) recordHistory(url, tab.title)
                if (tab.pendingResumeVideoMs >= 0L && url.startsWith("http", true)) injectPendingResumeVideo(tab)
                prefetchPage(tab, url)
                val alreadyProtected = lastProtectedUrl[tab.id] == url
                if (!alreadyProtected) injectProtection(view, url, tab)
                val isSlowNow = networkAware && NetworkAdvisor.isSlowOrDataSaver(act)
                val isYt = url.contains("youtube.com") || url.contains("youtu.be") ||
                    url.contains("youtube-nocookie.com")
                if (backgroundPlay && isYt) {
                    view.evaluateJavascript(YT_BACKGROUND_JS, null)
                    view.evaluateJavascript(AUREX_YT_VISIBILITY_JS, null)
                }
                if (isYt) attachSponsorBlock(view, url)
                applySiteVideoQuality(view, url)
                val runPostLoad = {
                    if (!isHandsOffHost(url)) {
                        if (mediaPlayerEnabled) view.evaluateJavascript(MEDIA_JS, null)
                        if (!hasDocStartScript) view.evaluateJavascript(PIP_JS, null)
                    }
                    view.postDelayed({
                        if (runCatching { view.url }.getOrNull() != url || isHandsOffHost(url)) return@postDelayed
                        if (blockAdult && url.startsWith("http", true)) view.evaluateJavascript(AdultFilter.SCAN_JS, null)
                        if (url.startsWith("http", true)) view.evaluateJavascript(PasswordVault.PASSWORD_JS, null)
                    }, 140L)
                }
                val warmingPlayer = inlinePlayer && !inlineVideoReady && tabs.getOrNull(current)?.id == tab.id
                if (warmingPlayer) {
                    view.postDelayed({ if (runCatching { view.url }.getOrNull() == url) runPostLoad() }, 1_800L)
                } else if (isSlowNow) {
                    view.postDelayed({ if (runCatching { view.url }.getOrNull() == url) runPostLoad() }, 240L)
                } else {
                    runPostLoad()
                }
                if (tab.freshReloadOnce || tab.restoreCacheOnFinish) {
                    val wasFresh = tab.freshReloadOnce
                    tab.freshReloadOnce = false
                    tab.restoreCacheOnFinish = false
                    runCatching {
                        view.settings.cacheMode = when {
                            tab.incognito -> WebSettings.LOAD_NO_CACHE
                            networkAware && !NetworkAdvisor.isOnline(act) -> WebSettings.LOAD_CACHE_ELSE_NETWORK
                            else -> WebSettings.LOAD_DEFAULT
                        }
                        if (wasFresh && !desktopOnFor(url, tab)) view.setInitialScale(0)
                    }
                }
                val darkEnabled = darkOnFor(url, tab)
                val finBg = if (darkEnabled) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
                if ((view.background as? android.graphics.drawable.ColorDrawable)?.color != finBg) {
                    view.setBackgroundColor(finBg)
                }
                if (!alreadyProtected) {
                    pushDarkConfig(view, url, tab)
                    pushHiddenItemsCss(view, url, tab)
                } else {
                    // External stylesheets have finished loading now: re-verify dark detection once (zero 25KB re-inject!)
                    runCatching { view.evaluateJavascript("(function(){if(window.__aurexDark&&window.__aurexDark.detect)window.__aurexDark.detect();})()", null) }
                }
                if (!tab.incognito) saveSession()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame) {
                    val failUrl = request.url?.toString().orEmpty()
                    val code = error.errorCode
                    val transientNetErr = code == ERROR_TIMEOUT || code == ERROR_HOST_LOOKUP ||
                        code == ERROR_CONNECT || code == ERROR_IO
                    // Slow/flaky internet rescue: if the live load timed out or dropped, try serving a cached copy once!
                    if (networkAware && !tab.incognito && transientNetErr &&
                        failUrl.startsWith("http", true) &&
                        cacheFallbackTried[tab.id] != failUrl &&
                        view.settings.cacheMode != WebSettings.LOAD_CACHE_ONLY
                    ) {
                        cacheFallbackTried[tab.id] = failUrl
                        tab.restoreCacheOnFinish = true
                        runCatching {
                            view.settings.cacheMode = WebSettings.LOAD_CACHE_ONLY
                            view.loadUrl(failUrl)
                        }
                        return
                    }
                    cacheFallbackTried.remove(tab.id)
                    if (tab.restoreCacheOnFinish) {
                        tab.restoreCacheOnFinish = false
                        runCatching {
                            view.settings.cacheMode = if (tab.incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                        }
                    }
                    tab.progress = 1f
                    tab.error = error.description?.toString() ?: "Page could not be loaded"
                }
            }

            override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                val badUrl = error.url ?: view.url.orEmpty()
                val host = hostOf(badUrl).lowercase().removePrefix("www.")
                val pageUrl = runCatching { view.url }.getOrNull().orEmpty().ifBlank { tab.url }
                val isThirdPartySub = pageUrl.startsWith("http", true) && badUrl.startsWith("http", true) &&
                    host.isNotEmpty() && !sameSite(badUrl, pageUrl)
                // Broken TLS certificate on a 3rd-party ad/tracker/embed sub-resource: reject silently without prompting user to weaken security!
                if (isThirdPartySub) {
                    recordBlocked(host, pageHostOf(tab), BlockCategory.BADWARE, tab)
                    handler.cancel()
                    return
                }
                if (host.isNotEmpty() && host in sslBypassHosts) {
                    handler.proceed()
                    return
                }
                tab.progress = 1f
                act.runOnUiThread {
                    recordBlocked(host.ifEmpty { "ssl" }, host, BlockCategory.BADWARE, tab)
                    securityWarning = SecurityWarningState(
                        tabId = tab.id,
                        url = badUrl,
                        host = host.ifEmpty { "this site" },
                        kind = WarningKind.SSL_ERROR,
                        title = "Security certificate warning",
                        detail = sslErrorReason(error),
                        canBypass = true,
                        onProceed = {
                            if (host.isNotEmpty()) sslBypassHosts.add(host)
                            securityWarning = null
                            handler.proceed()
                        },
                        onBack = {
                            securityWarning = null
                            handler.cancel()
                            if (view.canGoBack()) view.goBack()
                            else tab.error = "Secure connection failed · " + sslErrorReason(error)
                        }
                    )
                }
            }

            override fun onSafeBrowsingHit(
                view: WebView,
                request: WebResourceRequest,
                threatType: Int,
                callback: android.webkit.SafeBrowsingResponse
            ) {
                if (Build.VERSION.SDK_INT < 27) return
                val badUrl = request.url?.toString().orEmpty()
                val host = request.url?.host.orEmpty().lowercase().removePrefix("www.")
                val reason = when (threatType) {
                    android.webkit.WebViewClient.SAFE_BROWSING_THREAT_MALWARE -> "This page may contain malware."
                    android.webkit.WebViewClient.SAFE_BROWSING_THREAT_PHISHING -> "This page is reported as a phishing / deceptive site."
                    android.webkit.WebViewClient.SAFE_BROWSING_THREAT_UNWANTED_SOFTWARE -> "This page may distribute unwanted software."
                    android.webkit.WebViewClient.SAFE_BROWSING_THREAT_BILLING -> "This page may attempt unauthorized billing."
                    else -> "This website was flagged as potentially harmful by Safe Browsing."
                }
                act.runOnUiThread {
                    recordBlocked(host.ifEmpty { "safebrowsing" }, host, BlockCategory.BADWARE, tab)
                    securityWarning = SecurityWarningState(
                        tabId = tab.id,
                        url = badUrl,
                        host = host.ifEmpty { "this site" },
                        kind = WarningKind.SAFE_BROWSING,
                        title = "Dangerous site warning",
                        detail = reason,
                        canBypass = true,
                        onProceed = {
                            securityWarning = null
                            runCatching { callback.proceed(false) }
                        },
                        onBack = {
                            securityWarning = null
                            runCatching { callback.backToSafety(true) }
                        }
                    )
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: android.webkit.RenderProcessGoneDetail
            ): Boolean {
                val crashed = if (Build.VERSION.SDK_INT >= 26) detail.didCrash() else false
                CrashVault.recordRendererCrash()
                AppLog.warn("WebView", "renderer gone tab=${tab.id} crashed=$crashed url=${AppLog.url(tab.url)}")
                act.runOnUiThread {
                    if (live !== this@BrowserState) return@runOnUiThread
                    val savedUrl = tab.url.takeIf { it.startsWith("http", true) || it.startsWith("file:", true) }
                    earlyScriptSigs.remove(tab.id); earlyHandles.remove(tab.id)?.let { runCatching { it.remove() } }
                    if (tab.web === view) tab.web = null
                    runCatching {
                        (view as? AurexWebView)?.onBackdropDirty = null
                        (view.parent as? ViewGroup)?.removeView(view)
                        view.destroy()
                    }
                    // Free sibling background tabs right away if Android OOM-killed the renderer!
                    if (!crashed) hibernateIdleTabs(forceAggressive = true)
                    if (savedUrl != null) {
                        tab.pendingUrl = savedUrl
                        tab.error = if (crashed) {
                            "Page renderer crashed · Tap Retry to recover"
                        } else {
                            "Tab paused to save memory · Tap Retry to reload"
                        }
                    }
                    notify(if (crashed) "Tab recovered from renderer crash" else "Recovered tab after low memory")
                }
                return true
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun getDefaultVideoPoster(): Bitmap = DEFAULT_VIDEO_POSTER

            override fun onProgressChanged(view: WebView, newProgress: Int) {
                tab.progress = newProgress / 100f
                if (newProgress >= 40 && newProgress % 20 == 0) {
                    (view as? AurexWebView)?.notifyBackdropDirty()
                }
            }

            override fun onReceivedTitle(view: WebView, title: String) {
                if (title.isNotBlank()) {
                    tab.title = title
                    // Instant Spotify track sync when document.title flips to "Song • Artist" (auto-advance or Next!)
                    if (hostOf(tab.url).contains("spotify.com", true)) {
                        val sep = when {
                            title.contains(" • ") -> " • "
                            title.contains(" · ") -> " · "
                            title.contains(" – ") -> " – "
                            title.contains(" — ") -> " — "
                            else -> null
                        }
                        if (sep != null) {
                            val tPart = title.substringBefore(sep).trim()
                            val aPart = title.substringAfter(sep)
                                .replace(SPOTIFY_TITLE_SUFFIX_RE, "")
                                .trim()
                            if (tPart.isNotBlank() && !tPart.startsWith("Spotify", true)) {
                                tab.mediaTitle = tPart
                                if (aPart.isNotBlank() && !aPart.startsWith("Spotify", true)) tab.mediaArtist = aPart
                            }
                        }
                    }
                    if (tab.id == miniPipTabId || tab.audioPlaying || tab.videoPlaying || isPureAudioSite(tab.url)) {
                        val syncJs = "(function(){try{var p=window.__lqPip;if(p&&p.reportAudio)p.reportAudio(true);}catch(e){}})()"
                        runCatching { view.evaluateJavascript(syncJs, null) }
                        view.postDelayed({ runCatching { view.evaluateJavascript(syncJs, null) } }, 320L)
                        view.postDelayed({ runCatching { view.evaluateJavascript(syncJs, null) } }, 950L)
                    }
                    refreshMediaInfo(tab)
                }
            }

            override fun onReceivedIcon(view: WebView, icon: Bitmap) {
                tab.favicon = icon
                if (!tab.incognito) Favicons.saveFromWebView(act, view.url ?: tab.url, icon)
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val now = android.os.SystemClock.uptimeMillis()
                if ((popupBlock || adblock) && !guard.isUserTrusted(pageHostOf(tab))) {
                    // Allowed only for a real tap, and at most one window per tap burst.
                    val tooSoon = now - lastPopupAt < 1500
                    if (!isUserGesture || tooSoon || tabs.size >= 25) {
                        lastPopupAt = now
                        act.runOnUiThread { blocked = blocked + 1; popupsBlocked += 1; quietNotify("Popup blocked") }
                        return false
                    }
                }
                lastPopupAt = now
                // The window starts hidden and comes up when its first address passed the guard: an ad window
                // is closed unseen instead of flashing up and snapping back to the page.
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val nt = newTab("", tab.incognito, select = false)
                nt.hiddenPopup = true
                nt.openerId = tab.id
                if (isUserGesture) nt.lastUserTouchAt = now
                nt.popupGuardUntil = now + 6000
                nt.openerHost = pageHostOf(tab)
                val childWeb = wakeWeb(nt)
                val tappedHref = guard.lastClickUrl(tab.id)
                if (isHandsOffHost(nt.openerHost) || isHandsOffHost(tappedHref)) {
                    (childWeb as? AurexWebView)?.hideBridgesBeforeLoad()
                }
                transport.webView = childWeb
                resultMsg.sendToTarget()
                // Never open a blank/blocked hidden popup! Auto-close if it still has no real URL after 2.5s.
                act.window.decorView.postDelayed({
                    if (nt.hiddenPopup) {
                        val u = nt.url.ifBlank { runCatching { nt.web?.url }.getOrNull().orEmpty() }
                        if (u.isBlank() || u == "about:blank") {
                            val idx = tabs.indexOf(nt)
                            if (idx >= 0) closeTab(idx, recordHistory = false)
                        } else {
                            revealPopup(nt)
                        }
                    }
                }, 2500)
                return true
            }

            override fun onCloseWindow(window: WebView) {
                // window.close() from a page we opened: drop the tab and go back to the opener.
                act.window.decorView.post {
                    val i = tabs.indexOfFirst { it.web === window }
                    if (i >= 0) closeTab(i)
                }
            }

            override fun onShowFileChooser(
                view: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                val intent = fileChooserParams.createIntent()
                return try {
                    fileLauncher?.launch(intent); true
                } catch (e: Exception) {
                    pendingFileCallback = null; false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val host = (request.origin?.host ?: hostOf(tab.url)).lowercase().removePrefix("www.")
                val resources = request.resources
                val kinds = ArrayList<PermKind>()
                val androidPerms = ArrayList<String>()
                resources.forEach { r ->
                    when (r) {
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                            kinds.add(PermKind.CAMERA); androidPerms.add(Manifest.permission.CAMERA)
                        }
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                            kinds.add(PermKind.MICROPHONE); androidPerms.add(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                }
                // Strictly allow Widevine DRM (`RESOURCE_PROTECTED_MEDIA_ID`) ONLY on secure HTTPS non-badware origins;
                // deny MIDI SysEx & unknown resources so shady streaming sites cannot probe device hardware!
                if (kinds.isEmpty()) {
                    val isHttpsOrigin = request.origin?.scheme.equals("https", ignoreCase = true)
                    val isBadHost = adblock && host.isNotEmpty() && (blocker.isBadwareHost(host) || blocker.blocks(host))
                    val safeDrm = resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }.toTypedArray()
                    act.runOnUiThread {
                        if (isHttpsOrigin && !isBadHost && safeDrm.isNotEmpty()) {
                            runCatching { request.grant(safeDrm) }
                        } else {
                            runCatching { request.deny() }
                        }
                    }
                    return
                }
                fun grantWithOsCheck() {
                    val missing = androidPerms.filter {
                        ContextCompat.checkSelfPermission(act, it) != PackageManager.PERMISSION_GRANTED
                    }
                    if (missing.isEmpty()) {
                        runCatching { request.grant(request.resources) }
                    } else {
                        pendingPermission = request
                        permissionLauncher?.launch(missing.toTypedArray())
                    }
                }
                val states = kinds.map { sitePrivacy.permissionOf(host, it) }
                if (states.any { it == SitePerm.BLOCK }) {
                    runCatching { request.deny() }
                    return
                }
                if (states.all { it == SitePerm.ALLOW }) {
                    if (!tab.incognito) sitePrivacy.touchSite(host)
                    grantWithOsCheck()
                    return
                }
                act.runOnUiThread {
                    sitePermissionPrompt = SitePermissionPrompt(
                        host = host.ifEmpty { "This site" },
                        kinds = kinds.distinct(),
                        onDecision = { allow, rememberChoice ->
                            sitePermissionPrompt = null
                            if (rememberChoice && host.isNotEmpty()) {
                                kinds.forEach { k ->
                                    sitePrivacy.setPermission(host, k, if (allow) SitePerm.ALLOW else SitePerm.BLOCK)
                                }
                            }
                            if (allow) grantWithOsCheck() else runCatching { request.deny() }
                        }
                    )
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String,
                callback: GeolocationPermissions.Callback
            ) {
                if (isHandsOffHost(origin)) {
                    callback.invoke(origin, false, false)
                    return
                }
                val host = hostOf(origin).lowercase().removePrefix("www.")
                fun grantLocWithOsCheck() {
                    val perms = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                    val missing = perms.filter {
                        ContextCompat.checkSelfPermission(act, it) != PackageManager.PERMISSION_GRANTED
                    }
                    if (missing.isEmpty()) {
                        callback.invoke(origin, true, false)
                    } else {
                        pendingGeoCallback = callback
                        pendingGeoOrigin = origin
                        permissionLauncher?.launch(missing.toTypedArray())
                    }
                }
                when (sitePrivacy.permissionOf(host, PermKind.LOCATION)) {
                    SitePerm.BLOCK -> { callback.invoke(origin, false, false); return }
                    SitePerm.ALLOW -> { if (!tab.incognito) sitePrivacy.touchSite(host); grantLocWithOsCheck(); return }
                }
                act.runOnUiThread {
                    sitePermissionPrompt = SitePermissionPrompt(
                        host = host.ifEmpty { origin },
                        kinds = listOf(PermKind.LOCATION),
                        onDecision = { allow, rememberChoice ->
                            sitePermissionPrompt = null
                            if (rememberChoice && host.isNotEmpty()) {
                                sitePrivacy.setPermission(host, PermKind.LOCATION, if (allow) SitePerm.ALLOW else SitePerm.BLOCK)
                            }
                            if (allow) grantLocWithOsCheck() else callback.invoke(origin, false, false)
                        }
                    )
                }
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                // The page's own fullscreen / player button must open OUR player: the page's <video> goes full-window
                // with the in-app controls (same element, nothing reloads). The system fullscreen view is only the
                // fallback for pages without a usable video.
                val web = tab.web
                // Our player (or the PiP window) already owns the screen: the page may NOT put its own fullscreen view on
                // top of it (that view covered the in-app controls: touch dead in landscape, picture jumping).
                if (web != null && (inlinePlayer || pipMode)) {
                    runCatching { callback.onCustomViewHidden() }
                    return
                }
                if (web == null) { fullscreen = view; fullscreenCb = callback; return }
                allowMediaResume()
                (web as? AurexWebView)?.armBackgroundTransition(2_500L, forcePlaying = tab.videoPlaying || (web as? AurexWebView)?.isMediaPlaying == true)
                web.evaluateJavascript(
                    "(function(){try{var p=window.__lqPip;return !!(p&&p.enter&&p.enter(true));}catch(e){return false;}})()"
                ) { r ->
                    if (r == "true") {
                        allowMediaResume()
                        if (fullscreen != null) exitFullscreen()
                        inlineWantLandscape = autoLandscape && tab.videoWidth > 0 && tab.videoHeight > 0 && tab.videoWidth >= tab.videoHeight
                        inlineWantPortrait = tab.videoWidth > 0 && tab.videoHeight > 0 && tab.videoHeight > tab.videoWidth
                        inlinePlayer = true
                        runCatching { callback.onCustomViewHidden() }   // let the page leave its own fullscreen
                    } else {
                        fullscreen = view
                        fullscreenCb = callback
                    }
                }
            }

            override fun onHideCustomView() {
                fullscreen = null
                fullscreenCb = null
            }

            /** "Leave this page?" traps: leaving is never blocked, and a flood of prompts is answered with "leave". */
            override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                if (!(popupBlock || adblock)) return false
                if (!dialogAllowed(view)) { result.confirm(); return true }
                jsDialog = JsDialogState("Leave this page?", message.ifBlank { "Changes you made may not be saved." }, "", false) { ok, _ ->
                    if (ok) result.confirm() else result.cancel()
                }
                return true
            }

            override fun onJsAlert(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                if (!dialogAllowed(view)) { result.cancel(); return true }
                jsDialog = JsDialogState("Alert", message, "", false) { _, _ -> result.confirm() }
                return true
            }

            override fun onJsConfirm(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                if (!dialogAllowed(view)) { result.cancel(); return true }
                jsDialog = JsDialogState("Confirm", message, "", false) { ok, _ ->
                    if (ok) result.confirm() else result.cancel()
                }
                return true
            }

            override fun onJsPrompt(
                view: WebView, url: String, message: String,
                defaultValue: String?, result: android.webkit.JsPromptResult
            ): Boolean {
                if (!dialogAllowed(view)) { result.cancel(); return true }
                jsDialog = JsDialogState("Input", message, defaultValue ?: "", true) { ok, text ->
                    if (ok) result.confirm(text ?: "") else result.cancel()
                }
                return true
            }
        }
    }

    /** True for well-known HTTPS app-launcher links (Play Store, WhatsApp, Telegram, Maps, Meet, Zoom, Teams). */
    private fun shouldOpenHttpsInExternalApp(uri: Uri, currentUrl: String?): Boolean {
        val h = uri.host?.lowercase()?.removePrefix("www.") ?: return false
        val path = uri.path.orEmpty().lowercase()
        val curHost = runCatching { Uri.parse(currentUrl.orEmpty()).host?.lowercase()?.removePrefix("www.") }.getOrNull().orEmpty()
        if (curHost == h && h != "play.google.com") return false
        return when {
            h == "play.google.com" && path.startsWith("/store/") -> true
            h == "wa.me" || h == "chat.whatsapp.com" -> true
            h == "whatsapp.com" && path.startsWith("/channel/") -> true
            h == "api.whatsapp.com" && path.startsWith("/send") -> true
            h == "t.me" || h == "telegram.me" || h == "telegram.dog" -> true
            h == "maps.app.goo.gl" || h == "maps.google.com" -> true
            h == "goo.gl" && path.startsWith("/maps") -> true
            h == "meet.google.com" && path.length > 4 -> true
            h == "teams.microsoft.com" && path.startsWith("/l/") -> true
            (h == "zoom.us" || h.endsWith(".zoom.us")) && (path.startsWith("/j/") || path.startsWith("/wc/")) -> true
            else -> false
        }
    }

    /** Launches an HTTPS link strictly in an installed native app (Android 11+ flag, plus Android 10 & below PackageManager resolver). */
    private fun tryLaunchNonBrowserApp(uri: Uri): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            return try {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
                }
                act.startActivity(intent)
                true
            } catch (_: Throwable) {
                false
            }
        }
        return try {
            val pm = act.packageManager
            val viewIntent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
            val browsers = pm.queryIntentActivities(browserIntent, 0).map { it.activityInfo.packageName }.toSet()
            val target = pm.queryIntentActivities(viewIntent, 0)
                .firstOrNull { it.activityInfo.packageName != act.packageName && it.activityInfo.packageName !in browsers }
                ?: return false
            val launch = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                `package` = target.activityInfo.packageName
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            act.startActivity(launch)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun fallbackUrlOfIntent(raw: String, parsed: Intent? = null): String? {
        val fromExtra = parsed?.getStringExtra("browser_fallback_url")?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        if (fromExtra != null) return fromExtra
        val fb = raw.substringAfter("S.browser_fallback_url=", "").substringBefore(';')
        if (fb.isBlank()) return null
        val decoded = runCatching { java.net.URLDecoder.decode(fb, "UTF-8") }.getOrDefault("")
        return decoded.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    /** Launches `intent://`, UPI, messaging, Play Store, dialer, mailto, and custom-scheme deep links reliably. */
    private fun launchExternalUri(view: WebView, uri: Uri, raw: String): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme == "intent") {
            val parsed = runCatching {
                Intent.parseUri(raw, Intent.URI_INTENT_SCHEME).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    component = null
                    selector = null
                    flags = (flags and Intent.FLAG_GRANT_READ_URI_PERMISSION.inv() and Intent.FLAG_GRANT_WRITE_URI_PERMISSION.inv()) or
                        Intent.FLAG_ACTIVITY_NEW_TASK
                }
            }.getOrNull()
            if (parsed != null && parsed.`package` != act.packageName) {
                if (runCatching { act.startActivity(parsed); true }.getOrDefault(false)) return true
                val dataScheme = parsed.data?.scheme?.lowercase().orEmpty()
                if (!parsed.`package`.isNullOrBlank() && dataScheme.isNotEmpty() && dataScheme != "http" && dataScheme != "https") {
                    val generic = Intent(Intent.ACTION_VIEW, parsed.data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (runCatching { act.startActivity(generic); true }.getOrDefault(false)) return true
                }
                val fb = fallbackUrlOfIntent(raw, parsed)
                if (fb != null) { view.loadUrl(fb); return false }
                val pkg = parsed.`package`
                if (!pkg.isNullOrBlank()) {
                    val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (runCatching { act.startActivity(market); true }.getOrDefault(false)) return true
                }
                notify("No app installed to open this link")
                return true
            }
            val fb = fallbackUrlOfIntent(raw, parsed)
            if (fb != null) { view.loadUrl(fb); return false }
            notify("No app installed to open this link")
            return true
        }
        val direct = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { act.startActivity(direct); true }.getOrDefault(false)) return true
        if (scheme == "tel") {
            val dial = Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { act.startActivity(dial); true }.getOrDefault(false)) return true
        }
        if (scheme == "market") {
            val pkg = uri.getQueryParameter("id")
            if (!pkg.isNullOrBlank()) {
                view.loadUrl("https://play.google.com/store/apps/details?id=$pkg")
                return false
            }
        }
        notify("No app installed for $scheme links")
        return true
    }

    /** Cosmetic, popup and YouTube ad protection, safe to run more than once. */
    private fun injectProtection(view: WebView, url: String, tab: Tab? = null) {
        if (isHandsOffHost(url)) return
        if (tab != null) lastProtectedUrl[tab.id] = url
        if (desktopOnFor(url, tab)) view.evaluateJavascript(DESKTOP_VIEWPORT_JS, null)
        val host = hostOf(url)
        val siteAb = isSiteAdblockOn(host)
        val isYt = url.contains("youtube.com") || url.contains("youtu.be") ||
            url.contains("youtube-nocookie.com")
        if (siteAb && !isYt) view.evaluateJavascript(AdBlocker.HIDE_JS, null)
        if ((popupBlock || siteAb) && !(hasDocStartScript && smartGuard)) {
            view.evaluateJavascript(AdBlocker.POPUP_JS, null)
        }
        if (siteAb && isYt) view.evaluateJavascript(AdBlocker.YT_JS, null)
        if (siteAb && host.isNotEmpty()) {
            blocker.hostCosmeticJs(host)?.let { view.evaluateJavascript(it, null) }
        }
    }

    // ── Popup / dialog guards ────────────────────────────────────────────────
    private val pendingBlocked = java.util.concurrent.atomic.AtomicInteger()
    private val blockedFlush = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Called from network threads; the counter state is touched once per ~400 ms burst. */
    private fun countBlocked() {
        pendingBlocked.incrementAndGet()
        if (blockedFlush.compareAndSet(false, true)) {
            act.window.decorView.postDelayed({
                blockedFlush.set(false)
                val n = pendingBlocked.getAndSet(0)
                if (n > 0) blocked = blocked + n
            }, 400)
        }
    }

    @Volatile private var lastPopupAt = 0L
    @Volatile private var lastDetourAt = 0L
    private var lastQuietAt = 0L
    private var dialogBurst = 0
    private var dialogBurstAt = 0L

    /** Same message as notify(), but a burst of blocks shows one toast instead of a pile of them. */
    private fun quietNotify(text: String) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastQuietAt < 2500) return
        lastQuietAt = now
        notify(text)
    }

    private fun quietNotifyBlocked(text: String, blockedUrl: String) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastQuietAt < 2200) return
        lastQuietAt = now
        val canOpen = blockedUrl.startsWith("http://", true) || blockedUrl.startsWith("https://", true)
        if (canOpen) {
            snack = Snack(System.currentTimeMillis(), text, actionLabel = "Open") {
                guard.allowForSession(blockedUrl)
                tabs.getOrNull(current)?.let { load(it, blockedUrl) }
            }
            Haptics.fire(null, Hx.TICK)
        } else {
            notify(text)
        }
    }

    /**
     * A window a page just opened is closed again if its first address is an ad/tracker one, or (smart guard)
     * if the jump behaves like an ad: script-opened window to another site with ad-style address.
     * Returns true when the load must be stopped.
     */
    private fun vetPopup(tab: Tab, url: String, redirect: Boolean = false): Boolean {
        if (!(popupBlock || adblock)) return false
        if (tab.popupGuardUntil == 0L || android.os.SystemClock.uptimeMillis() > tab.popupGuardUntil) return false
        if (url == "about:blank") return false
        val lowScheme = url.substringBefore(':', "").lowercase()
        if (lowScheme.isNotEmpty() && lowScheme != "http" && lowScheme != "https" && guard.isTrustedExternalScheme(lowScheme)) {
            return false
        }
        if (blockAdult && AdultFilter.matches(url)) {
            act.window.decorView.post {
                val i = tabs.indexOf(tab)
                if (i >= 0) {
                    blocked = blocked + 1; adultBlocked += 1; popupsBlocked += 1
                    quietNotify("Adult popup blocked")
                    closeTab(i)
                }
            }
            return true
        }
        if (guard.isUserTrusted(tab.openerHost)) return false
        val listHit = blocker.shouldBlock(url) || guard.knownPopNetwork(url)
        val bad = if (smartGuard) {
            // The tap that opened this window was recorded on the OPENER tab.
            val src = if (tab.openerId >= 0) tab.openerId else tab.id
            guard.assess(PopupGuard.Kind.WINDOW, src, url, tab.openerHost, true, redirect, listHit, guardStrict, adultJump(url, tab.openerHost)).block
        } else listHit
        if (!bad) return false
        act.window.decorView.post {
            val i = tabs.indexOf(tab)
            if (i >= 0) {
                blocked = blocked + 1
                popupsBlocked += 1
                val h = guard.hostOf(url)
                quietNotifyBlocked(if (h.isNotEmpty()) "Popup blocked · $h" else "Popup blocked", url)
                closeTab(i, recordHistory = false)
            }
        }
        return true
    }

    /** A normal page jumping to an adult site: an adult ad (an adult page linking to adult pages is not). */
    private fun adultJump(target: String, pageHost: String): Boolean =
        AdultFilter.isAdultHost(guard.hostOf(target)) && !AdultFilter.isAdultHost(pageHost)

    /** Where a jump comes from: the opener for a window that was just opened, else the page the tab is on. */
    private fun guardPageHost(tab: Tab): String {
        if (tab.openerHost.isNotEmpty() && tab.popupGuardUntil != 0L &&
            android.os.SystemClock.uptimeMillis() <= tab.popupGuardUntil
        ) return tab.openerHost
        return pageHostOf(tab)
    }

    // Sites the user trusts: the guard stays quiet there (popups, redirects, click-hijack removal).
    fun currentSiteHost(): String {
        val t = tabs.getOrNull(current) ?: return ""
        if (t.incognito) return ""
        return guard.registrable(guard.hostOf(t.url))
    }

    fun isSiteTrusted(host: String): Boolean = guard.registrable(host) in trustedSites

    fun setSiteTrusted(host: String, on: Boolean) {
        val r = guard.registrable(host)
        if (r.isEmpty()) return
        if (on) { if (r !in trustedSites) trustedSites.add(r) } else trustedSites.remove(r)
        guard.setUserTrusted(trustedSites)
        applySettings(); save()
        notify(if (on) "Popups and redirects allowed on $r · reload the page" else "Popup guard is active on $r again")
    }

    fun clearTrustedSites() {
        trustedSites.clear()
        guard.setUserTrusted(trustedSites)
        applySettings(); save()
    }

    /** Only the tab you are looking at may show a dialog, and not more than three in a row. */
    private fun dialogAllowed(view: WebView): Boolean {
        if (tabs.getOrNull(current)?.web !== view) return false
        if (jsDialog != null) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (now - dialogBurstAt > 6000) dialogBurst = 0
        dialogBurstAt = now
        dialogBurst++
        if (dialogBurst == 4) quietNotify("Blocked repeated page dialogs")
        return dialogBurst <= 3
    }


    private fun addMedia(
        tab: Tab,
        url: String,
        ref: String? = null,
        confirmed: Boolean = false,
        isHls: Boolean = false,
        isMasterHls: Boolean = false,
        durationSec: Int = 0,
        inlineHls: String? = null
    ) {
        if (url.length > 4096) return
        val isBlobInline = isHls && url.startsWith("blob:", true) && !inlineHls.isNullOrBlank()
        if (!isBlobInline && !url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        if (!isHls && isSegmentUrl(url)) return
        // Verified `#EXTM3U` HLS playlists may be disguised as `.webp`/`.png`/`.jpg`/`.txt`: never drop them on extension!
        if (!isHls && isUnwantedMediaUrl(url)) return
        if (isHls && !isMasterHls && durationSec in 1..8) return
        act.runOnUiThread {
            if (!mediaDetect) return@runOnUiThread
            if (confirmed) tab.videoSrcs.add(url)
            if (isHls) {
                tab.hlsUrls.add(url)
                if (durationSec > 0) tab.hlsDuration[url] = maxOf(tab.hlsDuration[url] ?: 0, durationSec)
                tab.hlsOrder[url] = ++tab.hlsSeq
                val maxHlsLen = if (PerfTier.low) 260_000 else 480_000
                val maxHlsEntries = if (PerfTier.low) 6 else 12
                if (!inlineHls.isNullOrBlank() && inlineHls.length <= maxHlsLen) {
                    synchronized(tab.hlsText) {
                        if (tab.hlsText.size >= maxHlsEntries && !tab.hlsText.containsKey(url)) {
                            tab.hlsText.keys.firstOrNull()?.let { tab.hlsText.remove(it) }
                        }
                        tab.hlsText[url] = inlineHls
                    }
                }
            }
            if (isMasterHls) tab.hlsMasterUrls.add(url)
            if (isHls) tab.hlsCatalogVersion++
            if (!ref.isNullOrBlank() && ref.startsWith("http", true) && ref != tab.mediaRef[url]) tab.mediaRef[url] = ref
            if (url !in tab.media) {
                if (isHls) {
                    if (tab.media.size >= 40) tab.media.removeAt(tab.media.lastIndex)
                    tab.media.add(0, url)
                } else if (tab.media.size < 40) {
                    tab.media.add(url)
                }
            }
        }
    }


    /**
     * A link with no file extension and no mime hint that the page loads like a video: the browser asks media
     * elements for it in ranges ("Range: bytes=0-"). Sites that serve their video from ".../get?token=..." were
     * never found before because only the address was looked at.
     */
    private fun looksLikeMediaFetch(request: WebResourceRequest): Boolean {
        if (!request.method.equals("GET", true)) return false
        val h = request.requestHeaders ?: return false
        val range = h["Range"] ?: h["range"] ?: return false
        if (!range.startsWith("bytes=", true)) return false
        val accept = (h["Accept"] ?: h["accept"]).orEmpty()
        if (accept.startsWith("image/", true) || accept.startsWith("text/", true)) return false
        val urlStr = request.url.toString()
        if (isSegmentUrl(urlStr)) return false
        val ext = request.url.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return ext !in SKIP_SNIFF_EXTS
    }

    private fun recordHistory(url: String, title: String) {
        history.removeAll { it.url == url }
        history.add(0, HistoryEntry(url, title, System.currentTimeMillis())); historyDirty = true
        while (history.size > 400) history.removeAt(history.lastIndex)
        if (history.size % 5 == 0) save()
    }

    /**
     * Answers [AdBlocker.NET_GUARD_JS]: should this request (sent from the page's JavaScript) be blocked?
     * Uses the same rules as the network layer, so a request is blocked here exactly when it would be
     * emptied there - but the page now sees a real failure instead of a successful empty reply.
     */
    private inner class AdGuardBridge(private val tab: Tab) {
        @JavascriptInterface
        fun blocked(url: String?, kind: Int): Boolean {
            if (!adblock || url.isNullOrEmpty() || url.length > 4096) return false
            return try {
                val uri = android.net.Uri.parse(url)
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return false
                val host = uri.host?.lowercase().orEmpty()
                val pageHost = pageHostOf(tab)
                if (host.isEmpty() || host.endsWith("googlevideo.com") || !isSiteAdblockOn(pageHost)) return false
                if (blocker.isGithubEssential(host, pageHost) || blocker.isYoutubeEssential(url, host, pageHost)) return false
                if (pageHost == "spotify.com" || pageHost.endsWith(".spotify.com")) {
                    if (host == "spotify.com" || host.endsWith(".spotify.com") ||
                        host == "scdn.co" || host.endsWith(".scdn.co") ||
                        host == "spotifycdn.com" || host.endsWith(".spotifycdn.com") ||
                        host == "spotifycdn.net" || host.endsWith(".spotifycdn.net") ||
                        host.endsWith(".akamaized.net")
                    ) return false
                }
                val hit = blocker.shouldBlockRequest(url, host, pageHost, kind)
                if (hit) recordBlocked(host, pageHost, blocker.classifyBlock(url, host), tab)
                hit
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun fpExempt(): Boolean {
            val h = pageHostOf(tab)
            return !fingerprintShield || isSocialOrAuthFpExemptHost(h) || !isSiteFingerprintOn(h)
        }

        @JavascriptInterface
        fun netExempt(): Boolean {
            val h = pageHostOf(tab)
            return !adblock || isHandsOffHost(h) || isNoCookieReplayHost(h) || !isSiteAdblockOn(h)
        }

        @JavascriptInterface
        fun notifPerm(): Int {
            val h = pageHostOf(tab)
            return if (h.isEmpty()) SitePerm.ASK else sitePrivacy.permissionOf(h, PermKind.NOTIFICATIONS)
        }

        @JavascriptInterface
        fun askNotif() {
            val h = pageHostOf(tab)
            if (h.isEmpty()) return
            act.runOnUiThread {
                if (sitePermissionPrompt != null) return@runOnUiThread
                sitePermissionPrompt = SitePermissionPrompt(
                    host = h,
                    kinds = listOf(PermKind.NOTIFICATIONS),
                    onDecision = { allow, rememberChoice ->
                        sitePermissionPrompt = null
                        if (rememberChoice) {
                            sitePrivacy.setPermission(h, PermKind.NOTIFICATIONS, if (allow) SitePerm.ALLOW else SitePerm.BLOCK)
                        }
                        notify(if (allow) "Notifications allowed for $h" else "Notifications blocked for $h")
                    }
                )
            }
        }

        /** Smart popup guard (AdBlocker.POPUP_GUARD_JS): may this window / link jump happen? true = block it. */
        @JavascriptInterface
        fun popup(url: String?, flags: Int): Boolean {
            if (!(popupBlock || adblock) || url == null || url.length > 4096) return false
            return try {
                val listHit = (adblock && blocker.shouldBlock(url)) || guard.knownPopNetwork(url)
                val v = guard.assessOpen(url, pageHostOf(tab), flags, listHit, guardStrict, adultJump(url, pageHostOf(tab)))
                if (v.block) {
                    countBlocked()
                    val h = guard.hostOf(url)
                    act.runOnUiThread {
                        popupsBlocked += 1
                        quietNotifyBlocked(if (h.isNotEmpty()) "Popup blocked · $h" else "Popup blocked", url)
                    }
                }
                v.block
            } catch (_: Throwable) {
                false
            }
        }

        /** A real tap landed on a link: the navigation it causes is then recognised as intended. */
        @JavascriptInterface
        fun clicked(href: String?) {
            if (!href.isNullOrEmpty() && href.length <= 4096) guard.click(tab.id, href)
        }

        /** A real tap landed on a visible button/control (used to distinguish user buttons from ad scripts). */
        @JavascriptInterface
        fun tappedInteractive() {
            guard.interactiveTap(tab.id)
        }

        /** The user trusts this site: the guard script stays out of it. */
        @JavascriptInterface
        fun exempt(): Boolean = guard.isUserTrusted(pageHostOf(tab))

        /** kind 2 = an invisible click-hijack layer was removed (kind 1, a blocked window, is counted in popup()). */
        @JavascriptInterface
        fun note(kind: Int) {
            if (kind == 2) {
                countBlocked()
                act.runOnUiThread { popupsBlocked += 1; quietNotify("Invisible ad layer removed") }
            }
        }
    }

    /** Answers [AdultFilter.SCAN_JS]: the page says it is adult content (label, rating or terms). */
    private inner class AdultBridge(private val tab: Tab) {
        @JavascriptInterface
        fun flag(reason: String?) {
            if (!blockAdult) return
            act.runOnUiThread {
                val live = runCatching { tab.web?.url }.getOrNull().orEmpty()
                val host = guard.hostOf(live)
                if (live.startsWith("http", true) && host.isNotEmpty() && !AdultFilter.skipsPageScan(host)) {
                    adultBlockedPage(tab, live)
                }
            }
        }
    }

    private inner class WebBridge(private val tab: Tab) {
        @JavascriptInterface
        fun blobBegin(url: String?, fileName: String?, mime: String?, totalBytes: Double, pageUrl: String?): Int {
            val safeUrl = url?.trim().orEmpty().ifBlank { "blob:${tab.url}" }
            val total = if (totalBytes.isFinite() && totalBytes >= 0.0) totalBytes.toLong() else -1L
            return downloads.beginBlobDownload(
                sourceUrl = safeUrl,
                suggestedName = fileName?.takeIf { it.isNotBlank() },
                contentDisposition = null,
                mime = mime?.takeIf { it.isNotBlank() },
                totalBytes = total,
                pageUrl = pageUrl?.takeIf { it.startsWith("http", true) } ?: tab.url,
                pageTitle = VideoPage.clean(tab.title).ifBlank { null }
            )
        }

        @JavascriptInterface
        fun blobChunk(id: Int, base64Chunk: String?): Boolean {
            if (id <= 0 || base64Chunk == null) return false
            return downloads.appendBlobChunk(id, base64Chunk)
        }

        @JavascriptInterface
        fun blobDone(id: Int) {
            if (id > 0) downloads.finishBlobDownload(id)
        }

        @JavascriptInterface
        fun blobFail(id: Int, reason: String?) {
            if (id > 0) downloads.failBlobDownload(id, reason)
        }

        @JavascriptInterface
        fun blobError(reason: String?) {
            act.runOnUiThread {
                Haptics.fire(null, Hx.ERROR)
                notify("This download cannot be saved")
            }
        }

        @JavascriptInterface
        fun found(url: String) {
            if (url.length > 2048 || (!url.startsWith("https://", true) && !url.startsWith("http://", true))) return
            addMedia(tab, url)
        }

        /** A <video> in any frame (SRC_JS) loaded this link: media, whatever its address looks like. [frame] = that frame's page. */
        @JavascriptInterface
        fun src(url: String?, frame: String?) {
            if (url.isNullOrBlank() || !url.startsWith("http", true)) return
            addMedia(tab, url, frame, confirmed = true)
        }

        /** A fetch() or XHR in any frame (main page or embed <iframe>) returned a real `#EXTM3U` HLS playlist! */
        @JavascriptInterface
        fun hls(url: String?, frame: String?, master: Boolean, durationSec: Int) {
            if (url.isNullOrBlank() || !url.startsWith("http", true)) return
            addMedia(tab, url, frame, confirmed = true, isHls = true, isMasterHls = master, durationSec = durationSec)
        }

        /** Verified `#EXTM3U` playlist with body (catches disguised `.txt`/`.png` URLs, one-time tokens & decrypted `blob:` HLS). */
        @JavascriptInterface
        fun hlsText(url: String?, frame: String?, master: Boolean, durationSec: Int, text: String?) {
            if (url.isNullOrBlank() || text.isNullOrBlank()) return
            if (!url.startsWith("http", true) && !url.startsWith("blob:", true)) return
            addMedia(tab, url, frame, confirmed = true, isHls = true, isMasterHls = master, durationSec = durationSec, inlineHls = text)
        }

        /** Delivers page-context fetched subtitle text (VTT/SRT/JSON3/XML) back to InlinePlayer. */
        @JavascriptInterface
        fun subData(reqId: String?, text: String?) {
            if (reqId.isNullOrBlank()) return
            val cb = subDataCallbacks.remove(reqId) ?: return
            val payload = text.orEmpty()
            act.runOnUiThread { cb(payload) }
        }

        /** Receives YouTube's live PO-token-signed `/api/timedtext` response directly from SRC_JS! */
        @JavascriptInterface
        fun ytSub(url: String?, text: String?) {
            if (url.isNullOrBlank() || text.isNullOrBlank() || text.length < 20) return
            val parsed = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return
            val rawLang = parsed.getQueryParameter("tlang")?.takeIf { it.isNotBlank() }
                ?: parsed.getQueryParameter("lang")?.takeIf { it.isNotBlank() }
                ?: return
            val baseLang = rawLang.replace('_', '-').substringBefore('-').lowercase(Locale.US)
            val isAuto = if (parsed.getQueryParameter("kind").equals("asr", ignoreCase = true)) 1 else 0
            val key = "$baseLang|$isAuto"
            synchronized(tab.ytSubPayloads) {
                if (tab.ytSubPayloads.size >= 16 && !tab.ytSubPayloads.containsKey(key)) {
                    tab.ytSubPayloads.keys.firstOrNull()?.let { tab.ytSubPayloads.remove(it) }
                }
                tab.ytSubPayloads[key] = text
            }
            act.runOnUiThread { tab.ytSubVersion++ }
        }

        @JavascriptInterface
        fun playing(
            url: String,
            title: String,
            width: Int,
            height: Int,
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            audible: Boolean,
            durSec: Int
        ) {
            act.runOnUiThread {
                val isAudio = width <= 0 || height <= 0
                if (durSec in 1..(if (isAudio) 3 else 2) && !YtDlpEngine.isQualitySite(tab.url)) return@runOnUiThread
                if (!acceptIncomingPlayback(tab, audible = audible, isAudioOnly = isAudio, width = width, height = height, durSec = durSec)) {
                    if (!audible) tab.videoActive = false
                    return@runOnUiThread
                }
                val wasAct = tab.videoActive
                tab.videoActive = true
                if (audible) tab.videoAudible = true
                if (!wasAct && !isAudio && !tab.incognito && saveOnlineVideoHistory) {
                    val snapUrl = tab.url
                    val snapGen = tab.navGen
                    act.window.decorView.postDelayed({
                        if (tab in tabs && tab.navGen == snapGen && tab.url == snapUrl && tab.hasVideo) {
                            snapshotInlineBrowserWatch(tab)
                        }
                    }, 1_600L)
                }
                if (durSec > 0) {
                    if (isAudio) tab.audioDurationSec = durSec else tab.videoDurationSec = durSec
                }
                if (url.length <= 2048 && (url.startsWith("https://", true) || url.startsWith("http://", true))) {
                    tab.activeMedia = url
                }
                if (title.isNotBlank() && tab.title.isBlank()) tab.title = title
                if (width > 0 && height > 0) {
                    tab.videoWidth = width
                    tab.videoHeight = height
                }
                if (right > left && bottom > top) {
                    tab.videoRectLeft = left.coerceIn(0f, 1f)
                    tab.videoRectTop = top.coerceIn(0f, 1f)
                    tab.videoRectRight = right.coerceIn(0f, 1f)
                    tab.videoRectBottom = bottom.coerceIn(0f, 1f)
                }
            }
        }

        @JavascriptInterface
        fun stopped() {
            act.runOnUiThread { tab.videoActive = false }
        }

        /** Called synchronously from EARLY_TOUCH_JS touchstart when the touched area should NOT trigger pull-to-refresh. */
        @JavascriptInterface
        fun ptrGuard(blocked: Boolean) {
            tab.ptrDomBlocked = blocked
        }

        /** Speculatively resolves DNS on finger touchstart over an external link (~100ms before click navigates!). */
        @JavascriptInterface
        fun prewarmHost(host: String?) {
            if (!host.isNullOrBlank() && host.length <= 253) {
                AurexDns.prewarm(host)
            }
        }

        /** The page asked for fullscreen while its video plays and PIP_JS already took the video over: show OUR player. */
        @JavascriptInterface
        fun fullscreen() {
            act.runOnUiThread {
                if (inlinePlayer || pipMode) return@runOnUiThread
                allowMediaResume()
                if (fullscreen != null) exitFullscreen()
                tab.pendingResumeVideoMs = -1L
                inlineReturnToHub = false
                inlineVideoReady = true
                inlineWantLandscape = autoLandscape && tab.videoWidth > 0 && tab.videoHeight > 0 && tab.videoWidth >= tab.videoHeight
                inlineWantPortrait = tab.videoWidth > 0 && tab.videoHeight > 0 && tab.videoHeight > tab.videoWidth
                inlinePlayer = true
            }
        }

        /** Called by the Environment Resume Engine the instant a Continue Watching video is playing & seeked. */
        @JavascriptInterface
        fun resumeReady(enteredPip: Boolean, gen: Long) {
            act.runOnUiThread {
                if (tab.pendingResumeGen == gen) {
                    tab.pendingResumeVideoMs = -1L
                    tab.pendingResumeUntilMs = 0L
                }
                val slowNow = networkAware && NetworkAdvisor.isSlowOrDataSaver(act)
                (tab.web as? AurexWebView)?.sniffEnabled = videoDownload && !slowNow && !isNoCookieReplayHost(tab.url)
                if (enteredPip) {
                    allowMediaResume()
                    if (fullscreen != null) exitFullscreen()
                    inlineVideoReady = true
                    act.window.decorView.postDelayed({
                        if (inlinePlayer && !pipMode && !pipEntering) {
                            (tab.web as? AurexWebView)?.reattachVideoSurface(forceVisibilityBounce = true)
                        }
                    }, 60L)
                    if (!pipMode && !inlinePlayer) {
                        inlineWantLandscape = autoLandscape && tab.videoWidth > 0 && tab.videoHeight > 0 && tab.videoWidth >= tab.videoHeight
                        inlineWantPortrait = tab.videoWidth > 0 && tab.videoHeight > 0 && tab.videoHeight > tab.videoWidth
                        inlinePlayer = true
                    }
                } else if (inlinePlayer) {
                    act.window.decorView.postDelayed({
                        if (inlinePlayer && !inlineVideoReady) {
                            pipCommand("enter(true)")
                            inlineVideoReady = true
                        }
                    }, 220L)
                }
            }
        }

        /** Called ONLY when a real Cloudflare/CAPTCHA human challenge blocks auto-playback: reveals page to solve it. */
        @JavascriptInterface
        fun resumeChallenge(gen: Long) {
            act.runOnUiThread {
                if (tab.pendingResumeGen != gen) return@runOnUiThread
                tab.pendingResumeVideoMs = -1L
                tab.pendingResumeUntilMs = 0L
                inlineVideoReady = true
                if (inlinePlayer) exitInlinePlayer(allowReturnToHub = false)
            }
        }

        @JavascriptInterface
        fun sbSkipped(label: String, durSec: Double, showToast: Boolean, backToSec: Double) {
            act.runOnUiThread {
                SponsorBlock.recordSkip(act, durSec)
                val clean = label.trim().ifBlank { "Sponsor" }
                if (inlinePlayer) {
                    inlineSkipEvent = InlineSkipEvent(
                        id = android.os.SystemClock.uptimeMillis(),
                        label = clean,
                        backToMs = (backToSec * 1000.0).toLong().coerceAtLeast(0L),
                        showToast = showToast
                    )
                } else if (showToast) {
                    notify("Skipped $clean")
                }
            }
        }

        /** state: 0 = no video, 1 = a video is playing, 2 = that video is paused. */
        @JavascriptInterface
        fun vstate(state: Int, width: Int, height: Int, audible: Boolean, durSec: Int) {
            act.runOnUiThread {
                if (isPureAudioSite(tab.url)) {
                    if (tab.videoPlaying) { tab.videoPlaying = false; tab.videoPaused = false }
                    return@runOnUiThread
                }
                val wasPlaying = tab.videoPlaying
                val now = System.currentTimeMillis()
                if (state == 0 && wasPlaying && now < pipTrustUntil) return@runOnUiThread
                val inAnyPip = pipMode || tab.id == miniPipTabId || OnlineVideoPip.ownsTab(tab.id)
                val isLive = (state == 1 || state == 3)
                if (isLive && durSec in 1..2 && !inAnyPip && !YtDlpEngine.isQualitySite(tab.url)) {
                    return@runOnUiThread
                }
                if (isLive && !acceptIncomingPlayback(tab, audible = audible, isAudioOnly = false, width = width, height = height, durSec = durSec)) {
                    if (wasPlaying && !inAnyPip) {
                        tab.videoPlaying = false
                        tab.videoAudible = false
                    }
                    return@runOnUiThread
                }
                tab.videoPlaying = isLive
                tab.videoPaused = state == 2
                tab.videoAudible = (isLive && audible)
                if (isLive) tab.videoDurationSec = durSec else if (state == 0) tab.videoDurationSec = 0
                if (OnlineVideoPip.ownsTab(tab.id)) {
                    OnlineVideoPip.syncVideoState(tab, state, width, height)
                }
                if (tab.id == miniPipTabId) {
                    val up = android.os.SystemClock.uptimeMillis()
                    when (state) {
                        3 -> {
                            miniPipBuffering = true
                            miniPipPlaying = true
                        }
                        1 -> {
                            miniPipBuffering = false
                            miniPipSkipUntil = 0L
                            miniPipPlaying = true
                        }
                        2 -> if (up >= miniPipLockUntil && up >= miniPipSkipUntil) {
                            miniPipBuffering = false
                            miniPipPlaying = false
                        }
                    }
                }
                if (isLive) {
                    if (inlinePlayer && !inlineVideoReady && tab.id == tabs.getOrNull(current)?.id) {
                        if (tab.pendingResumeVideoMs >= 0L) {
                            injectPendingResumeVideo(tab)
                        } else {
                            val curGen = tab.pendingResumeGen
                            runCatching {
                                tab.web?.evaluateJavascript(
                                    "(function(){try{var p=window.__lqPip;return !!(p&&p.enter&&p.enter(true));}catch(e){return false;}})()"
                                ) { res ->
                                    if (res == "true") {
                                        act.window.decorView.postDelayed({
                                            if (tab.pendingResumeGen == curGen) inlineVideoReady = true
                                        }, 50L)
                                    }
                                }
                            }
                        }
                    } else if (tab.pendingResumeVideoMs >= 0L && !inlinePlayer && !pipMode &&
                        android.os.SystemClock.uptimeMillis() <= tab.pendingResumeUntilMs
                    ) {
                        injectPendingResumeVideo(tab)
                    }
                    if (!wasPlaying) {
                        // Brief stop/start (buffering, seek, PiP hand-over) keeps the running clock;
                        // just after a PiP return the video is already trusted (not an ad).
                        tab.videoPlayingStableSince = when {
                            now < pipTrustUntil -> now - MainActivity.AUTO_PIP_STABLE_MS
                            tab.videoPlayingStableSince > 0L && now - tab.videoStoppedAt < 2_500L ->
                                tab.videoPlayingStableSince
                            else -> now
                        }
                    }

                    // Fix 5: keep the AurexWebView renderer alive and start the foreground service.
                    (tab.web as? AurexWebView)?.backgroundMediaActive = backgroundPlay
                    if (!wasPlaying || mediaTab !== tab || !MediaCoordinator.isOwner(MediaOwner.BROWSER, tab.id)) startMediaService(tab)
                    if (!wasPlaying && !tab.incognito && saveOnlineVideoHistory) {
                        val snapUrl = tab.url
                        val snapGen = tab.navGen
                        for (waitMs in longArrayOf(1_800L, 6_000L)) {
                            act.window.decorView.postDelayed({
                                if (tab in tabs && tab.navGen == snapGen && tab.url == snapUrl && (tab.videoPlaying || tab.videoPaused)) {
                                    snapshotInlineBrowserWatch(tab)
                                }
                            }, waitMs)
                        }
                    }
                } else {
                    // Video stopped or paused: remember when, the clock itself is only reused when
                    // playback resumes within 2.5 s (see above); a longer pause re-measures from zero.
                    if (wasPlaying) tab.videoStoppedAt = now
                    if (state == 0) tab.videoPlayingStableSince = 0L

                    // Fix 5: stop the foreground service when no video is playing.
                    // Not while the PiP window is open: a pause there is a button press, and
                    // dropping the renderer / service on every pause is what let the system
                    // throttle the page and flip play <-> pause repeatedly.
                    if (wasPlaying && !tab.incognito && saveOnlineVideoHistory) {
                        snapshotInlineBrowserWatch(tab)
                    }
                    if (wasPlaying && !inAnyPip) {
                        (tab.web as? AurexWebView)?.backgroundMediaActive = false
                        // A paused video keeps its player card (play button, progress); only a vanished one removes it.
                        if (state == 2) pauseMediaService(tab) else stopMediaService(tab)
                    } else if (state == 0 && !inAnyPip && now >= pipTrustUntil && mediaTab === tab) {
                        stopMediaService(tab)
                    } else if (state == 0 && tab.id == miniPipTabId && !miniPipAudioOnly && now >= pipTrustUntil) {
                        // Video vanished / navigated away inside Mini-PiP: close empty PiP window cleanly!
                        exitMiniPip(returnToTab = false, pauseVideo = false)
                    }
                }
                if (width > 0 && height > 0) {
                    tab.videoWidth = width
                    tab.videoHeight = height
                }
            }
        }

        /** Universal audio & MediaSession state (Spotify, SoundCloud, JioSaavn, YouTube Music, podcasts, <audio>). */
        @JavascriptInterface
        fun astate(state: Int, hasNext: Boolean, title: String, artist: String, artUrl: String, durSec: Int) {
            act.runOnUiThread {
                val now = System.currentTimeMillis()
                val wasAudio = tab.audioPlaying
                val cleanTitle = title.trim().take(120)
                val cleanArtist = artist.trim().take(80)
                val cleanArt = artUrl.trim().take(512).takeIf { isSafePublicHttpUrl(it) }.orEmpty()
                val metaChanged = (cleanTitle.isNotEmpty() && cleanTitle != tab.mediaTitle) ||
                    (cleanArtist.isNotEmpty() && cleanArtist != tab.mediaArtist) ||
                    (cleanArt.startsWith("http", true) && cleanArt != tab.mediaArtUrl)
                if (cleanTitle.isNotEmpty()) tab.mediaTitle = cleanTitle
                if (cleanArtist.isNotEmpty()) tab.mediaArtist = cleanArtist
                if (cleanArt.startsWith("http", true)) tab.mediaArtUrl = cleanArt
                tab.mediaHasNext = hasNext

                if (tab.id == miniPipTabId) {
                    miniPipHasNext = hasNext || tab.mediaHasNext || YtDlpEngine.isYoutubeUrl(tab.url) || isPureAudioSite(tab.url)
                    if (!miniPipHasVideo || miniPipAudioOnly) {
                        val up = android.os.SystemClock.uptimeMillis()
                        when (state) {
                            3 -> {
                                miniPipBuffering = true
                                miniPipPlaying = true
                            }
                            1 -> {
                                miniPipBuffering = false
                                miniPipSkipUntil = 0L
                                miniPipPlaying = true
                            }
                            2 -> if (up >= miniPipLockUntil && up >= miniPipSkipUntil) {
                                miniPipBuffering = false
                                miniPipPlaying = false
                            }
                        }
                    }
                    if (metaChanged) refreshMediaInfo(tab)
                }

                // If a real video is actively playing in this tab, video owns PiP & media service lifecycle.
                if (tab.videoPlaying) {
                    if (metaChanged) refreshMediaInfo(tab)
                    return@runOnUiThread
                }

                if (state == 0 && wasAudio && now < pipTrustUntil) return@runOnUiThread
                val inAnyPip = pipMode || tab.id == miniPipTabId
                val isAudioLive = (state == 1 || state == 3)
                tab.audioPlaying = isAudioLive
                tab.audioPaused = state == 2
                if (isAudioLive) {
                    if (durSec in 1..3 && !inAnyPip && !YtDlpEngine.isQualitySite(tab.url)) {
                        tab.audioPlaying = false
                        return@runOnUiThread
                    }
                    if (!acceptIncomingPlayback(tab, audible = true, isAudioOnly = true, durSec = durSec)) {
                        tab.audioPlaying = false
                        return@runOnUiThread
                    }
                    tab.audioDurationSec = durSec
                    if (!wasAudio) {
                        tab.audioPlayingStableSince = when {
                            now < pipTrustUntil -> now - 2_000L
                            tab.audioPlayingStableSince > 0L && now - tab.audioStoppedAt < 2_500L ->
                                tab.audioPlayingStableSince
                            else -> now
                        }
                    }
                    (tab.web as? AurexWebView)?.backgroundMediaActive = backgroundPlay
                    if (!wasAudio || metaChanged || mediaTab !== tab || !MediaCoordinator.isOwner(MediaOwner.BROWSER, tab.id)) startMediaService(tab)
                } else {
                    if (wasAudio) tab.audioStoppedAt = now
                    if (state == 0) tab.audioPlayingStableSince = 0L
                    if (wasAudio && !inAnyPip) {
                        (tab.web as? AurexWebView)?.backgroundMediaActive = false
                        if (state == 2) pauseMediaService(tab) else stopMediaService(tab)
                    } else if (state == 0 && !inAnyPip && now >= pipTrustUntil && mediaTab === tab) {
                        stopMediaService(tab)
                    }
                }
            }
        }
    }

    // ── Fix 3 + Fix 5: AurexMediaBridge ─────────────────────────────────────
    /**
     * JavaScript interface exposed as [window.AurexMediaBridge].
     *
     * Called from [AUREX_YT_VISIBILITY_JS] whenever a <video> element's play/pause
     * state changes. Bridges video-state events back to Kotlin for:
     *  - Starting / stopping [BrowserMediaService] (Fix 5).
     *  - Keeping [AurexWebView.backgroundMediaActive] in sync (Fix 1).
     *
     * Tab-level state (videoPlaying, videoWidth, videoHeight) continues to be
     * managed by [WebBridge.vstate] via PIP_JS, so there is no duplication.
     */
    private inner class AurexMediaBridge(private val tab: Tab) {
        /**
         * Called from JS with the current playing state and intrinsic video dimensions.
         *
         * @param isPlaying true if the video element is actively playing.
         * @param videoWidth  intrinsic pixel width  of the video track (0 if unknown).
         * @param videoHeight intrinsic pixel height of the video track (0 if unknown).
         */
        @JavascriptInterface
        fun onVideoStateChange(isPlaying: Boolean, videoWidth: Int, videoHeight: Int, audible: Boolean) {
            act.runOnUiThread {
                if (isPureAudioSite(tab.url) || isYoutubeMusicUrl(tab.url)) return@runOnUiThread
                if (pipMode || tab.id == miniPipTabId) return@runOnUiThread
                val wasActive = tab.videoPlaying
                if (isPlaying) {
                    if (!acceptIncomingPlayback(tab, audible = audible, isAudioOnly = false, width = videoWidth, height = videoHeight)) {
                        if (wasActive) {
                            tab.videoPlaying = false
                            tab.videoAudible = false
                        }
                        return@runOnUiThread
                    }
                    tab.videoAudible = audible
                    if (!wasActive) {
                        val now = System.currentTimeMillis()
                        tab.videoPlaying = true
                        tab.videoPlayingStableSince = when {
                            now < pipTrustUntil -> now - MainActivity.AUTO_PIP_STABLE_MS
                            tab.videoPlayingStableSince > 0L && now - tab.videoStoppedAt < 2_500L ->
                                tab.videoPlayingStableSince
                            else -> now
                        }
                    }
                    if (videoWidth > 0 && videoHeight > 0) {
                        tab.videoWidth  = videoWidth
                        tab.videoHeight = videoHeight
                    }
                    (tab.web as? AurexWebView)?.backgroundMediaActive = backgroundPlay
                    if (!wasActive || mediaTab !== tab || !MediaCoordinator.isOwner(MediaOwner.BROWSER, tab.id)) startMediaService(tab)
                } else {
                    if (wasActive) {
                        if (System.currentTimeMillis() < pipTrustUntil) return@runOnUiThread
                        tab.videoPlaying           = false
                        tab.videoStoppedAt         = System.currentTimeMillis()
                        (tab.web as? AurexWebView)?.backgroundMediaActive = false
                        pauseMediaService(tab)
                    }
                }
            }
        }
    }

    // ── Fix 5: foreground media service lifecycle ────────────────────────────

    private fun mediaIntent(tab: Tab?, playing: Boolean): Intent =
        Intent(act, BrowserMediaService::class.java)
            .putExtra(BrowserMediaService.EXTRA_PLAYING, playing)
            // A private tab keeps its title and address out of the notification (lock screen).
            .putExtra(BrowserMediaService.EXTRA_TITLE, if (tab?.incognito == true) "Private media" else tab?.mediaTitle?.ifBlank { tab.title }.orEmpty())
            .putExtra(BrowserMediaService.EXTRA_HOST, if (tab?.incognito == true) "" else tab?.mediaArtist?.ifBlank { hostOf(tab.url) }.orEmpty())
            .putExtra(BrowserMediaService.EXTRA_URL, if (tab?.incognito == true) "" else tab?.url.orEmpty())
            .putExtra(BrowserMediaService.EXTRA_ART_URL, if (tab?.incognito == true) "" else tab?.mediaArtUrl.orEmpty())
            .putExtra(BrowserMediaService.EXTRA_ACCENT, effectiveAccent)

    /** The tab whose video the player card controls (the one that last started playing). */
    internal var mediaTab: Tab? = null

    /** Tap on the player card: close what covers the page and show the tab whose video plays. */
    fun showMediaPage() {
        val t = mediaTab?.takeIf { it in tabs }
            ?: miniPipTab?.takeIf { it in tabs }
            ?: tabs.firstOrNull { it.audioPlaying || it.videoPlaying }
            ?: tabs.getOrNull(current)
            ?: return
        openPanelRequest = null
        closePanelsTick++
        if (t.id == miniPipTabId) {
            exitMiniPip(returnToTab = true, pauseVideo = false)
            return
        }
        if (tabs.indexOf(t) != current) selectTab(t)
    }

    /** The page the notification's buttons talk to. */
    fun mediaWeb(): AurexWebView? =
        ((mediaTab?.takeIf { it in tabs } ?: tabs.getOrNull(current))?.web) as? AurexWebView

    /** Video paused: keep the card ONLY if [tab] is still the active media owner (prevents old paused tabs overwriting Dynamic Island!). */
    fun pauseMediaService(tab: Tab? = null) {
        val target = tab ?: mediaTab ?: return
        if (target !== mediaTab) return
        if (!MediaCoordinator.isOwner(MediaOwner.BROWSER, target.id)) return
        runCatching {
            act.startService(
                mediaIntent(target, true)
                    .putExtra(BrowserMediaService.EXTRA_PAUSED, true)
            )
        }
    }

    /** The page title/URL arrived or changed while its video plays: refresh Dynamic Island ONLY for the active media tab! */
    fun refreshMediaInfo(tab: Tab) {
        if (!tab.videoPlaying && !tab.audioPlaying) return
        if (tab !== mediaTab) return
        if (!MediaCoordinator.isOwner(MediaOwner.BROWSER, tab.id)) return
        runCatching { act.startService(mediaIntent(tab, true)) }
    }

    fun startMediaService(tab: Tab? = null, force: Boolean = false) {
        val target = tab ?: tabs.getOrNull(current) ?: return
        if (!force && !backgroundPlay && !pipMode && !pipEntering && target.id != miniPipTabId) return
        // Atomically claim unified media ownership (silences PlayerActivity, LocalVideoPip, AudioEngine, and other tabs!)
        MediaCoordinator.claim(MediaOwner.BROWSER, act.applicationContext, browserTabId = target.id)
        pauseOtherMediaTabs(target.id)
        runCatching {
            mediaTab = target
            MediaNotif.start(act.applicationContext) { mediaWeb() }
            val intent = mediaIntent(target, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                intent.putExtra(BrowserMediaService.EXTRA_EXPECT_FGS, true)
                act.startForegroundService(intent)
            } else {
                act.startService(intent)
            }
        }
    }

    /** After the PiP window closes: if the video ended up paused, release the keep-alive locks. */
    fun releaseMediaIfIdle() {
        val tab = tabs.getOrNull(current) ?: return
        if (tab.videoPlaying || tab.audioPlaying) return
        (tab.web as? AurexWebView)?.backgroundMediaActive = false
        stopMediaService(tab)
    }

    /**
     * The page's video is gone. Between two videos (autoplay / Next) the page briefly has none: the card stays
     * and is simply updated when the next one starts, instead of vanishing and popping back. If nothing follows
     * within a few seconds the service removes it.
     */
    internal fun stopMediaService(tab: Tab? = null, force: Boolean = false) {
        if (!force) {
            if (tab != null && tab !== mediaTab) return
            if (!MediaCoordinator.isOwner(MediaOwner.BROWSER, tab?.id ?: -1)) return
        }
        runCatching {
            act.startService(
                Intent(act, BrowserMediaService::class.java)
                    .putExtra(BrowserMediaService.EXTRA_PLAYING, !force)
                    .putExtra(BrowserMediaService.EXTRA_HOLD, !force)
            )
        }
    }

    // ── Fix 4: PiP CSS injection ─────────────────────────────────────────────

    /**
     * Called from [MainActivity.onPictureInPictureModeChanged].
     *
     * When [isInPipMode] is true, injects a <style> that:
     *  - Hides every element on the page (body * { visibility: hidden }).
     *  - Forces the <video>, YouTube player container, and #player-container-id
     *    to be visible and to fill the entire viewport so only the video shows
     *    inside the small PiP window.
     *
     * When [isInPipMode] is false, removes that style so the page returns to its
     * normal layout (the existing PIP_JS / __lqPip.exit() CSS is separate and
     * managed by the in-page helper; this CSS is an extra safety layer for the
     * system PiP transition flash).
     */
    fun togglePipVideoFullscreenCss(isInPipMode: Boolean) {
        val w = tabs.getOrNull(current)?.web ?: return
        // Layout is handled entirely by PIP_JS now. This only cleans up the old stylesheet if a
        // page still carries it, so nothing can fight the helper for the player's size.
        if (!isInPipMode) {
            w.evaluateJavascript(
                "(function(){var s=document.getElementById('__aurexPipCss');if(s)s.remove();})()",
                null
            )
        }
    }
}
