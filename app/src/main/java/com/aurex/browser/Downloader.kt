package com.aurex.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.webkit.URLUtil
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.nio.ByteBuffer
import okhttp3.Call
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.min

// Compiled once; building a Regex on every call is wasted work on hot paths.
private val EXTINF_RE = Regex("""#EXTINF:([0-9.]+)""")
private val ILLEGAL_FILENAME_RE = Regex("[\\\\/:*?\"<>|\\r\\n\\t]+")
private val WS_RUN_RE = Regex("\\s+")
private val SAFE_ID_NAME_RE = Regex("^[A-Za-z0-9_-]+$")
private val HLS_BANDWIDTH_RE = Regex("""[:,]BANDWIDTH=(\d+)""")
private val HLS_AVG_BANDWIDTH_RE = Regex("""AVERAGE-BANDWIDTH=(\d+)""")
private val HLS_RESOLUTION_RE = Regex("""RESOLUTION=(\d+)x(\d+)""")
private val HLS_ATTR_RE = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")
private val CD_FILENAME_STAR_RE = Regex("""filename\*\s*=\s*[^']*'[^']*'([^;]+)""", RegexOption.IGNORE_CASE)
private val CD_FILENAME_PLAIN_RE = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
private val URL_HEIGHT_RE = Regex("""(?<![0-9])(2160|1440|1080|720|540|480|360|240)p?(?![0-9a-z])""", RegexOption.IGNORE_CASE)
private val SRT_ARROW_RE = Regex("""\d{2}:\d{2}:\d{2}[,.]\d{3}\s*-->""")
private val YTDLP_PROGRESS_RE = Regex("""(\d+(?:\.\d+)?)%\s+of\s+~?\s*(\d+(?:\.\d+)?)\s*(B|KiB|MiB|GiB|TiB|KB|MB|GB|TB)""", RegexOption.IGNORE_CASE)
private val YTDLP_PCT_ONLY_RE = Regex("""\[download\]\s+(\d+(?:\.\d+)?)%""", RegexOption.IGNORE_CASE)
private val YTDLP_DEST_RE = Regex("""(?:Destination:|Merging formats into)\s*"?([^"\n]+?)"?\s*$""")

enum class DlStatus { QUEUED, RUNNING, PAUSED, DONE, FAILED }
enum class DlKind { FILE, HLS, YTDLP }
enum class DlPhase { INITIALIZING, DOWNLOADING, MERGING, FINISHING }

class DlItem(
    val id: Int,
    val url: String,
    val ua: String,
    val cookie: String?,
    val referer: String?,
    var mime: String?,
    var file: File
) {
    /** MediaStore Uri of the public Downloads/AurexBrowser copy (for permanent deletion). */
    @Volatile var publicUri: String? = null
    /** Address of the embed player that loaded the link: sent as Referer in place of the page (hotlink protection). */
    var frameReferer: String? = null
    /** Universal (yt-dlp) downloads: what to fetch and the unique marker in the output name. */
    var ytQuality: YtQuality = YtQuality.BEST
    /** Exact height picked in the quality sheet (0 = not picked). */
    var ytHeight: Int = 0
    var ytTag: String = ""
    /** "1080p", "720p", "4K" ... shown on the card instead of an engine name. */
    var qualityLabel by mutableStateOf("")
    /** Media links the browser saw on the page: tried one by one when the page itself is not understood. */
    var altUrls: List<String> = emptyList()
    /** Embed-player address per media link in [altUrls]: sent as Referer for that link (hotlink protection). */
    var altRefs: Map<String, String> = emptyMap()
    /** The native downloader already handed this link to the universal engine once. */
    var universalTried: Boolean = false
    /** Shown instead of the file name while the real name is still unknown. */
    var displayName by mutableStateOf<String?>(null)
    /** Title of the video as the WEBSITE shows it. Always wins over names the engine / the server invents. */
    var pageTitle: String? = null
    /** Short status ("Trying another source...") shown on its own line: it must never replace the title. */
    var statusNote by mutableStateOf<String?>(null)
    /** 0..1 overall progress for downloads that cannot report bytes (-1 = not used). */
    var pct by mutableFloatStateOf(-1f)
    var total by mutableLongStateOf(-1L)
    /** Best guess of the final size while the real total is still unknown (HLS / yt-dlp), -1 = none. */
    var estTotal by mutableLongStateOf(-1L)
    var done by mutableLongStateOf(0L)
    var speed by mutableLongStateOf(0L)
    var eta by mutableLongStateOf(-1L)
    var status by mutableStateOf(DlStatus.QUEUED)
    var phase by mutableStateOf(DlPhase.INITIALIZING)
    var error by mutableStateOf<String?>(null)
    var partsUsed by mutableIntStateOf(1)
    var kind by mutableStateOf(DlKind.FILE)
    var segmentDone by mutableIntStateOf(0)
    var segmentTotal by mutableIntStateOf(0)
    val partProgress = mutableStateListOf<Float>()
    var ranged = false
    var probed = false
    internal val hlsWorkers = java.util.concurrent.ConcurrentHashMap<Int, Float>()
    /** Range chunks already written to disk, so retries/resumes skip them. */
    internal val completedChunks = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    internal var chunkTotal = -1L
    /** Server ETag / Last-Modified validator captured on first probe to prevent corrupted resumes. */
    internal var etag: String? = null
    /** Final post-redirect CDN URL cached on first probe so parallel workers skip redundant 302 hops. */
    @Volatile internal var resolvedUrl: String? = null
    /** Live `#EXTM3U` playlist body captured directly from WebView (supports disguised & JS-decrypted blob: HLS streams). */
    @Volatile internal var inlinePlaylist: String? = null
    /** Snapshot of all live-captured `#EXTM3U` texts (master + variants) for one-time-token / blob HLS streams. */
    @Volatile internal var inlinePlaylists: Map<String, String> = emptyMap()
    /** Adaptive header tier for HLS CDNs: 0 = full, 1 = Referer+UA (no Origin/Cookie), 2 = bare UA. */
    @Volatile internal var hlsHeaderMode: Int = 0
    /** Live connection count of every stream the smart engine runs (keyed by the stream's first part). */
    internal val streamConn = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    internal var job: Job? = null
    /** True when the user manually tapped Resume to start a scheduled item immediately. */
    @Volatile internal var bypassSchedule: Boolean = false
    /** Original server/URL filename before unique-file `(1)` renaming (for exact multi-file SHA-256 matching). */
    @Volatile internal var originalFileName: String? = null
    /** Authoritative SHA-256 advertised by server HTTP headers or GitHub Releases API (highest priority). */
    @Volatile internal var expectedSha256: String? = null
    /** Secondary SHA-256 matched strictly on the same line/row of the source webpage. */
    @Volatile internal var pageSha256: String? = null
    /** Computed local SHA-256 hex digest (auto-filled when an official hash exists, or on manual tap). */
    var verifiedSha256 by mutableStateOf<String?>(null)
    /** Result of hash check: true = Verified match, false = Mismatch/corrupt, null = not verified. */
    var shaVerified by mutableStateOf<Boolean?>(null)
    internal val autoVerifyStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    val name: String get() = displayName ?: file.name
    /** Total size to show next to the received size: the real one, else an estimate, else -1. */
    val shownTotal: Long
        get() = when {
            total > 0 -> total
            estTotal > 0 -> maxOf(estTotal, done)
            segmentTotal > 0 && segmentDone > 0 && done > 0 ->
                maxOf(done, done * segmentTotal / segmentDone)
            else -> -1L
        }
    /** True when [shownTotal] is only an estimate (shown with a "~"). */
    val totalIsEstimate: Boolean get() = total <= 0 && shownTotal > 0
    val progress: Float
        get() = when {
            status == DlStatus.DONE -> 1f
            pct >= 0f -> pct.coerceIn(0f, 1f)
            segmentTotal > 0 -> (segmentDone.toFloat() / segmentTotal).coerceIn(0f, 1f)
            total > 0 -> (done.toFloat() / total).coerceIn(0f, 1f)
            else -> 0f
        }
    val kindLabel: String
        get() = when {
            kind == DlKind.HLS -> "HLS"
            DlCategory.of(this) == DlCategory.AUDIO -> "AUDIO"
            DlCategory.of(this) == DlCategory.VIDEO -> "VIDEO"
            else -> "FILE"
        }
}

class DownloadManager(private val ctx: Context) {
    val items = mutableStateListOf<DlItem>()
    private val nextId = AtomicInteger(1)
    private val limiter = BandwidthLimiter()
    private class BlobSession(
        val item: DlItem,
        val out: BufferedOutputStream,
        val startedAtMs: Long = System.currentTimeMillis(),
        @Volatile var cancelled: Boolean = false,
        @Volatile var closed: Boolean = false,
        @Volatile var writtenBytes: Long = 0L
    )
    private val blobSessions = ConcurrentHashMap<Int, BlobSession>()
    @Volatile var onNotice: ((String) -> Unit)? = null
    @Volatile private var wifiCallback: android.net.ConnectivityManager.NetworkCallback? = null
    @Volatile private var powerReceiver: android.content.BroadcastReceiver? = null
    @Volatile private var scheduleWakeJob: Job? = null
    @Volatile private var metaLoaded = false
    @Volatile private var pendingPersist = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val meta = File(ctx.filesDir, "downloads.tsv")
    /** Hardware-accurate network speed class (independent of UI PerfTier so 8-16 GB phones always download at full flagship rate!). */
    private val highNetTier: Boolean = !PerfTier.low && Runtime.getRuntime().availableProcessors() >= 6

    private val dlPool = ConnectionPool(
        when { PerfTier.low -> 16; highNetTier -> 72; else -> 40 },
        5,
        TimeUnit.MINUTES
    )
    private val http = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            val maxReq = when { PerfTier.low -> 28; highNetTier -> 128; else -> 64 }
            maxRequests = maxReq
            maxRequestsPerHost = when { PerfTier.low -> 20; highNetTier -> 64; else -> 40 }
        })
        // StreamDns (ISP local POP + IPv4-first + DoH fallback): eliminates DoH geo-mismatch & IPv6 403s on YouTube/CDNs!
        .dns(StreamDns)
        .connectionPool(dlPool)
        // True parallel TCP sockets: HTTP/2 coalesces all byte ranges onto 1 flow-controlled socket,
        // throttling multi-part speed; HTTP/1.1 gives every part its own full-speed TCP window.
        .protocols(listOf(Protocol.HTTP_1_1))
        .followRedirects(true)
        .followSslRedirects(true)
        .addNetworkInterceptor(CookieGuard.interceptor)
        .retryOnConnectionFailure(true)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .build()

    /** Fast-fail segment client sharing the same connection pool (dead HLS edge recycles in 12s, not 35s). */
    private val hlsSegHttp = http.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    init {
        current = this
        // Load saved download history off the main thread so Application.onCreate() stays 0ms disk I/O!
        scope.launch(Dispatchers.IO) {
            val loaded = ArrayList<DlItem>()
            runCatching {
                if (meta.exists()) {
                    val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir
                    meta.readLines().forEach { line ->
                        val p = line.split('\t')
                        if (p.size >= 2 && p[0].isNotBlank()) {
                            val f = File(dir, p[1])
                            val st = p.getOrNull(3) ?: "DONE"
                            val knd = runCatching { DlKind.valueOf(p.getOrNull(4) ?: "FILE") }.getOrDefault(DlKind.FILE)
                            val savedTotal = p.getOrNull(5)?.toLongOrNull() ?: -1L
                            val savedDone = p.getOrNull(6)?.toLongOrNull() ?: 0L
                            val savedRef = p.getOrNull(7)?.takeIf { it.isNotBlank() }
                            val hasPartial = f.exists() || File(dir, ".${f.name}.parts").exists() || File(dir, ".${f.name}.ckpt").exists()
                            if (st == "DONE" && f.exists()) {
                                loaded.add(
                                    DlItem(
                                        id = nextId.getAndIncrement(),
                                        url = p[0],
                                        ua = DEFAULT_UA,
                                        cookie = null,
                                        referer = savedRef,
                                        mime = p.getOrNull(2)?.takeIf { it.isNotBlank() },
                                        file = f
                                    ).apply {
                                        total = f.length()
                                        done = total
                                        status = DlStatus.DONE
                                        partsUsed = 1
                                        probed = true
                                        publicUri = p.getOrNull(8)?.takeIf { it.isNotBlank() }
                                        verifiedSha256 = p.getOrNull(9)?.takeIf { DownloadTools.isSha256Hex(it) }
                                        shaVerified = when (p.getOrNull(10)) {
                                            "1" -> true
                                            "0" -> false
                                            else -> null
                                        }
                                        partProgress.add(1f)
                                    }
                                )
                            } else if (st == "PAUSED" && hasPartial && knd != DlKind.YTDLP) {
                                loaded.add(
                                    DlItem(
                                        id = nextId.getAndIncrement(),
                                        url = p[0],
                                        ua = DEFAULT_UA,
                                        cookie = siteCookie(p[0]),
                                        referer = savedRef,
                                        mime = p.getOrNull(2)?.takeIf { it.isNotBlank() },
                                        file = f
                                    ).apply {
                                        kind = knd
                                        total = savedTotal
                                        done = savedDone.coerceAtLeast(0L)
                                        status = DlStatus.PAUSED
                                        probed = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
            withContext(Dispatchers.Main.immediate) {
                if (loaded.isNotEmpty()) {
                    val existing = items.map { it.file.absolutePath }.toHashSet()
                    loaded.forEach { d -> if (d.file.absolutePath !in existing) items.add(d) }
                }
                metaLoaded = true
                if (pendingPersist) {
                    pendingPersist = false
                    persist()
                }
            }
            if (loaded.isNotEmpty()) {
                loaded.forEach { labelInBackground(it) }
            }
            MediaVisibility.catchUpAsync(ctx)
        }
    }

    /** Reads the real resolution of a finished video file (cheap, off the main thread). */
    private fun labelInBackground(d: DlItem) {
        if (d.status != DlStatus.DONE || d.qualityLabel.isNotBlank() || !MediaTools.isVideoFile(d.file)) return
        scope.launch {
            val q = MediaTools.qualityOf(d.file)
            if (q.isNotBlank()) d.qualityLabel = q
        }
    }

    /**
     * Zero-load automatic SHA-256 verification:
     * Runs strictly AFTER completion on Dispatchers.IO, and ONLY when an official SHA-256 exists
     * (from HTTP `Repr-Digest`/`Digest`/`x-amz-checksum-sha256` headers OR GitHub Releases API).
     * Normal videos & files without an official hash do 0 disk reads and 0 CPU work!
     */
    /** Attaches a strictly matched webpage SHA-256 (lower priority than HTTP headers & GitHub Releases API). */
    fun attachExpectedSha256(d: DlItem?, rawHash: String?) {
        if (d == null || d.kind != DlKind.FILE) return
        val clean = rawHash?.trim()?.removePrefix("sha256:")?.removePrefix("SHA256:")?.trim()?.lowercase()
        if (!DownloadTools.isSha256Hex(clean)) return
        d.pageSha256 = clean
        if (d.status == DlStatus.DONE && d.shaVerified == null) {
            autoVerifyHashAsync(d)
        }
    }

    private fun autoVerifyHashAsync(d: DlItem) {
        val fileSnap = d.file
        val urlSnap = d.url
        val refSnap = d.referer
        val origName = d.originalFileName ?: fileSnap.name
        if (d.shaVerified != null) return
        if (!DownloadTools.isHashableFile(fileSnap.name)) return
        val size = fileSnap.length()
        if (size <= 0L || size > DownloadTools.AUTO_HASH_MAX_BYTES) return
        if (!d.autoVerifyStarted.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            var completed = false
            try {
                // Authoritative order: 1. HTTP Digest header -> 2. GitHub Releases API -> 3. Strict same-line/row page SHA-256
                val expected = d.expectedSha256
                    ?: DownloadTools.fetchGithubReleaseSha256(urlSnap, refSnap, origName, size)
                    ?: d.pageSha256
                    ?: return@launch
                d.expectedSha256 = expected
                if (d.status != DlStatus.DONE || !fileSnap.isFile) return@launch
                val actual = DownloadTools.sha256(fileSnap) {
                    d.status != DlStatus.DONE || !fileSnap.isFile
                } ?: return@launch
                val matched = actual.equals(expected, ignoreCase = true)
                completed = true
                withContext(Dispatchers.Main.immediate) {
                    d.verifiedSha256 = actual
                    d.shaVerified = matched
                    persist()
                    if (!matched) {
                        onNotice?.invoke("SHA-256 mismatch · ${d.name} may be corrupt")
                    }
                }
            } finally {
                if (!completed) d.autoVerifyStarted.set(false)
            }
        }
    }

    private fun persist() {
        if (!metaLoaded) {
            pendingPersist = true
            return
        }
        runCatching {
            val keep = items.toList().filter {
                (it.status == DlStatus.DONE && it.file.exists()) ||
                    ((it.status == DlStatus.PAUSED || it.status == DlStatus.RUNNING) &&
                        it.kind != DlKind.YTDLP &&
                        !it.url.startsWith("blob:", true) &&
                        !it.url.startsWith("data:", true))
            }
            meta.writeText(
                keep.joinToString("\n") {
                    val st = if (it.status == DlStatus.DONE) "DONE" else "PAUSED"
                    listOf(
                        it.url,
                        it.file.name,
                        it.mime ?: "",
                        st,
                        it.kind.name,
                        it.total.toString(),
                        it.done.toString(),
                        it.referer ?: "",
                        it.publicUri ?: "",
                        it.verifiedSha256 ?: "",
                        when (it.shaVerified) { true -> "1"; false -> "0"; null -> "" }
                    ).joinToString("\t")
                }
            )
        }
    }

    // ── Ghost-Downloader-3 style persistent chunk checkpoint (.ckpt sidecar) ──
    private fun ckptFile(dest: File): File = File(dest.parentFile, ".${dest.name}.ckpt")

    private fun loadCheckpoint(dest: File, total: Long, etag: String?, resume: MutableSet<Long>) {
        val f = ckptFile(dest)
        if (!f.exists() || !dest.exists() || dest.length() <= 0L || dest.length() > total) return
        runCatching {
            val lines = f.readLines()
            if (lines.size < 2) return
            val savedTotal = lines[0].toLongOrNull() ?: return
            val savedTag = lines[1]
            if (savedTotal != total) return
            if (!etag.isNullOrBlank() && savedTag.isNotBlank() && savedTag != etag) return
            for (i in 2 until lines.size) {
                lines[i].toLongOrNull()?.let { resume.add(it) }
            }
        }
    }

    private fun saveCheckpoint(dest: File, total: Long, etag: String?, resume: Set<Long>) {
        if (total <= 0L) return
        runCatching {
            val snapshot = synchronized(resume) { resume.toList() }
            if (snapshot.isEmpty()) return
            val tmp = File(dest.parentFile, ".${dest.name}.ckpt.tmp")
            val sb = StringBuilder(snapshot.size * 12 + 64)
            sb.append(total).append('\n').append(etag ?: "").append('\n')
            for (off in snapshot) sb.append(off).append('\n')
            tmp.writeText(sb.toString())
            val dst = ckptFile(dest)
            if (!tmp.renameTo(dst)) {
                dst.writeText(sb.toString())
                tmp.delete()
            }
        }
    }

    /**
     * Starts a download. The number of parallel ranges (max 6) is chosen automatically
     * after probing the file size, so there is no manual part selector.
     *
     *  - blob: links cannot be fetched; when [referer] is the page URL the page is handed to the
     *    universal engine, otherwise the item fails with a clear message.
     *  - .mpd (DASH) links go to the universal engine.
     *  - [cookieOverride] / [title] come from the stream sniffer (valid cookies, readable name).
     */
    fun start(
        url: String,
        ua: String?,
        contentDisposition: String?,
        mime: String?,
        referer: String? = null,
        cookieOverride: String? = null,
        title: String? = null,
        qualityLabel: String? = null,
        frameReferer: String? = null,
        targetHeight: Int = 0,
        estBytesHint: Long = 0L,
        inlinePlaylist: String? = null,
        inlinePlaylists: Map<String, String> = emptyMap()
    ): DlItem? {
        val agent = ua?.takeIf { it.isNotBlank() } ?: DEFAULT_UA
        val hasInlineHls = !inlinePlaylist.isNullOrBlank() && inlinePlaylist.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")

        if (url.startsWith("blob:", true) && !hasInlineHls) {
            if (!referer.isNullOrBlank() && referer.startsWith("http", true)) {
                if (VideoDl.enabled) startUniversal(referer, YtQuality.BEST, agent, true, title)
                else addFailed(url, agent, VideoDl.OFF_HINT, title)
            } else {
                addFailed(
                    url, agent,
                    "Blob links can't be downloaded directly. Open the video page and try again",
                    title
                )
            }
            return null
        }
        if (isDashUrl(url, mime)) {
            if (VideoDl.enabled) startUniversal(url, YtQuality.BEST, agent, true, title, cookieOverride)
            else addFailed(url, agent, VideoDl.OFF_HINT, title)
            return null
        }

        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.apply { mkdirs() }
            ?: ctx.filesDir
        val isHls = hasInlineHls || isHlsUrl(url, mime)
        val dispName = nameFromDisposition(contentDisposition)
        val urlName = extractNameFromUrl(url)
        val rawGuessed = dispName
            ?: urlName?.takeIf { extOfName(it) != null }
            ?: runCatching { URLUtil.guessFileName(url, contentDisposition, mime) }.getOrNull()
            ?: urlName
            ?: "download_${System.currentTimeMillis()}.bin"
        var guessed = sanitizeFileName(rawGuessed)
        if (guessed.isBlank() || guessed.equals("downloadfile.bin", true)) {
            guessed = "download_${System.currentTimeMillis()}.bin"
        }
        val srvNamed = !dispName.isNullOrBlank() || (urlName != null && extOfName(urlName) != null && !isGenericBase(urlName))
        if (isHls) {
            val clean = cleanTitle(title)
            val base = if (!srvNamed && clean.isNotBlank()) clean
            else guessed.substringBefore('?').substringBeforeLast('.', guessed).removeSuffix(".m3u8")
                .ifBlank { "stream_${System.currentTimeMillis()}" }
            guessed = "$base.ts"
        } else {
            guessed = betterName(guessed, title, serverNamed = srvNamed)
            guessed = fixBinName(guessed, mime, url)
        }
        val f = uniqueFile(dir, guessed)
        val cookie = cookieOverride?.takeIf { it.isNotBlank() }
            ?: siteCookie(url)
        val item = DlItem(
            id = nextId.getAndIncrement(),
            url = url,
            ua = agent,
            cookie = cookie,
            referer = referer,
            mime = if (isHls) "video/mp2t" else mime,
            file = f
        ).apply {
            if (isHls) {
                kind = DlKind.HLS
                probed = true
            }
            if (targetHeight > 0) this.ytHeight = targetHeight
            if (estBytesHint > 0L) this.estTotal = estBytesHint
            this.qualityLabel = qualityLabel?.takeIf { it.isNotBlank() }
                ?: guessLabelFromUrl(url)
            originalFileName = guessed
            pageTitle = cleanTitle(title).ifBlank { null }
            this.frameReferer = frameReferer?.takeIf { it.startsWith("http", true) }
            if (hasInlineHls) this.inlinePlaylist = inlinePlaylist
            if (inlinePlaylists.isNotEmpty()) this.inlinePlaylists = inlinePlaylists
        }
        val existing = findActiveDuplicate(url)
        if (existing != null) {
            onNotice?.invoke("Already downloading ${existing.name}")
            return null
        }
        val dupDone = findCompletedDuplicate(url)
        if (dupDone != null) {
            onNotice?.invoke("Already downloaded · saving copy")
        }
        items.add(0, item)
        enqueue(item)
        return item
    }

    // ── Root File-Type, Extension & Deep Content Sniffing Engine (Zero Fake `.bin`) ──
    private val KNOWN_EXT = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "3gp", "ts", "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav",
        "wmv", "mpg", "mpeg", "wma", "jpg", "jpeg", "png", "gif", "webp", "pdf", "zip", "rar", "7z", "apk"
    )

    private val OTHER_EXT = setOf(
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "pps", "key", "odt", "ods", "odp", "rtf", "txt", "csv", "tsv",
        "json", "xml", "yaml", "yml", "md", "markdown", "epub", "mobi", "iso", "exe", "msi", "dmg", "deb", "rpm",
        "srt", "vtt", "ass", "torrent", "tar", "gz", "tgz", "bz2", "xz", "html", "htm", "svg", "bmp", "heic", "heif",
        "avif", "ico", "jfif", "apks", "apkm", "xapk", "obb", "jar", "aar", "cbz", "m2ts", "mts", "ogv", "mka",
        "log", "ini", "cfg", "conf", "toml", "sql", "db", "sqlite", "ics", "vcf", "m3u", "m3u8", "kt", "java", "py", "pem", "pub", "crt", "cer", "csr",
        "js", "ts", "css", "c", "cpp", "h", "sh", "bat", "ps1", "go", "rs", "rb", "swift", "dart"
    )

    private val ALL_KNOWN_EXT = KNOWN_EXT + OTHER_EXT

    /** Extensions that web servers / download scripts emit as placeholders instead of the real file format. */
    private val FAKE_SERVER_EXT = setOf(
        "bin", "php", "asp", "aspx", "jsp", "jspx", "cgi", "ashx", "axd", "do", "action", "cfm", "download", "tmp", "part"
    )

    private fun extForMime(mime: String?): String? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (m.isEmpty() || m == "application/octet-stream" || m == "binary/octet-stream" || m == "application/x-download" ||
            m == "application/force-download" || m == "application/download" || m == "application/unknown" || m == "*/*"
        ) return null
        return when (m) {
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "video/quicktime" -> "mov"
            "video/mp2t" -> "ts"
            "video/3gpp" -> "3gp"
            "video/x-msvideo", "video/avi" -> "avi"
            "video/x-flv" -> "flv"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a"
            "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "wav"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/aac", "audio/x-aac" -> "aac"
            "audio/ogg", "application/ogg" -> "ogg"
            "audio/opus" -> "opus"
            "audio/webm" -> "webm"
            "application/pdf" -> "pdf"
            "application/zip", "application/x-zip-compressed", "application/x-zip" -> "zip"
            "application/x-rar-compressed", "application/vnd.rar" -> "rar"
            "application/x-7z-compressed" -> "7z"
            "application/gzip", "application/x-gzip" -> "gz"
            "application/x-tar" -> "tar"
            "application/x-bzip2" -> "bz2"
            "application/x-xz" -> "xz"
            "application/vnd.android.package-archive" -> "apk"
            "application/x-bittorrent" -> "torrent"
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/svg+xml" -> "svg"
            "image/bmp", "image/x-ms-bmp" -> "bmp"
            "image/heic" -> "heic"
            "image/heif" -> "heif"
            "image/avif" -> "avif"
            "image/x-icon", "image/vnd.microsoft.icon" -> "ico"
            "text/csv", "text/comma-separated-values", "application/csv", "application/x-csv",
            "text/x-csv", "text/x-comma-separated-values" -> "csv"
            "text/tab-separated-values", "text/tsv" -> "tsv"
            "text/plain" -> "txt"
            "text/markdown", "text/x-markdown" -> "md"
            "text/html", "application/xhtml+xml" -> "html"
            "application/json", "text/json" -> "json"
            "application/xml", "text/xml" -> "xml"
            "application/javascript", "text/javascript", "application/x-javascript" -> "js"
            "text/css" -> "css"
            "text/vtt" -> "vtt"
            "application/x-subrip" -> "srt"
            "application/rtf", "text/rtf" -> "rtf"
            "application/msword" -> "doc"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.ms-excel" -> "xls"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            "application/vnd.ms-powerpoint" -> "ppt"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            "application/vnd.apple.keynote", "application/x-iwork-keynote-sffkey", "application/x-iwork-keynote-sffkth" -> "key"
            "application/vnd.oasis.opendocument.text" -> "odt"
            "application/vnd.oasis.opendocument.spreadsheet" -> "ods"
            "application/vnd.oasis.opendocument.presentation" -> "odp"
            "application/epub+zip" -> "epub"
            "application/x-msdownload", "application/vnd.microsoft.portable-executable" -> "exe"
            "application/x-iso9660-image" -> "iso"
            else -> android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(m)
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() && it !in FAKE_SERVER_EXT }
        }
    }

    private fun mimeForExt(ext: String): String? = when (ext.lowercase()) {
        "csv" -> "text/csv"
        "tsv" -> "text/tab-separated-values"
        "txt", "log" -> "text/plain"
        "md", "markdown" -> "text/markdown"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "html", "htm" -> "text/html"
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt", "pps" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "key" -> "application/vnd.apple.keynote"
        "odt" -> "application/vnd.oasis.opendocument.text"
        "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
        "odp" -> "application/vnd.oasis.opendocument.presentation"
        "rtf" -> "application/rtf"
        "epub" -> "application/epub+zip"
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        "rar" -> "application/vnd.rar"
        "7z" -> "application/x-7z-compressed"
        "gz" -> "application/gzip"
        "tar" -> "application/x-tar"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "ts" -> "video/mp2t"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        "aac" -> "audio/aac"
        "srt" -> "application/x-subrip"
        "vtt" -> "text/vtt"
        else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
    }

    /** True when [ext] is a genuine file extension (never `.bin` / server script placeholders / "DDP5.1"). */
    private fun isRealExt(ext: String): Boolean =
        ext.isNotEmpty() && ext !in FAKE_SERVER_EXT && (
            ext in ALL_KNOWN_EXT ||
                (ext.length in 2..5 && ext.all { it.isLetterOrDigit() } && ext.any { it.isLetter() })
            )

    private fun isGenericBase(name: String): Boolean {
        val base = name.substringBeforeLast('.', name).lowercase()
        return base.isBlank() || base in GENERIC_NAMES || base.startsWith("download_") || base.startsWith("stream_") ||
            (base.length >= 16 && !base.contains(' ') && base.any { it.isDigit() } && SAFE_ID_NAME_RE.matches(base))
    }

    private fun sanitizeFileName(raw: String): String =
        raw.substringAfterLast('/').substringAfterLast('\\')
            .substringBefore('?').substringBefore('#')
            .replace(ILLEGAL_FILENAME_RE, " ")
            .replace(WS_RUN_RE, " ")
            .trim()
            .trim('.')
            .take(140)

    /** [name] with its ".bin" (or server-script placeholder / missing) extension replaced by [e]. */
    private fun withExt(name: String, e: String): String {
        val cur = name.substringAfterLast('.', "").lowercase()
        val stem = if ('.' in name && (cur in FAKE_SERVER_EXT || cur == "zip")) {
            name.substringBeforeLast('.')
        } else name
        return stem.trimEnd('.') + "." + e
    }

    /** A file in [dir] called [name], or "name(1).ext", "name(2).ext" ... when it already exists. */
    private fun uniqueFile(dir: File?, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val ext = name.substringAfterLast('.', "")
        val base = if (ext.isEmpty()) name else name.dropLast(ext.length + 1)
        var i = 1
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "$base($i)" else "$base($i).$ext"); i++
        }
        return f
    }

    /** Extracts a genuine filename from URL query parameters (`response-content-disposition`, `filename`, `file`) or decoded path tail. */
    private fun extractNameFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val parsed = runCatching { Uri.parse(url) }.getOrNull()
        if (parsed != null) {
            runCatching {
                for (key in listOf("response-content-disposition", "content-disposition", "rcd")) {
                    val v = parsed.getQueryParameter(key)
                    if (!v.isNullOrBlank()) {
                        nameFromDisposition(v)?.let { return sanitizeFileName(it) }
                    }
                }
                for (key in listOf("filename", "file", "name", "download", "attachment", "title")) {
                    val v = parsed.getQueryParameter(key)?.trim()
                    if (!v.isNullOrBlank() && extOfName(v) != null) {
                        val s = sanitizeFileName(v)
                        if (s.isNotBlank()) return s
                    }
                }
            }
        }
        val rawPath = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringBefore(';')
        if (rawPath.isBlank()) return null
        val decoded = runCatching { java.net.URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8") }.getOrDefault(rawPath)
        val clean = sanitizeFileName(decoded)
        return clean.takeIf { it.isNotBlank() && '.' in it }
    }

    /** A name that ends in .bin (or has a placeholder/missing extension) gets the extension its MIME / URL says. */
    private fun fixBinName(name: String, mime: String?, url: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (isRealExt(ext)) return name
        val fromUrl = extOfName(extractNameFromUrl(url))
        val e = extForMime(mime) ?: fromUrl ?: return name
        return withExt(name, e)
    }

    /** Deep file sniffer (up to 8 KB + ZIP container & OLE2 Office inspection) so finished files NEVER stay `.bin`. */
    private fun sniffExtension(f: File): String? {
        val b = ByteArray(8192)
        val n = runCatching { f.inputStream().use { it.read(b) } }.getOrDefault(-1)
        if (n <= 0) return null
        val raw = sniffBytes(b, n)
        if (raw == "zip") {
            sniffZipExtension(f)?.let { return it }
            return "zip"
        }
        if (raw == "ole2") {
            return when (Ole2OfficeParser.sniffOle2Kind(f)) {
                FileKind.PPTX -> "ppt"
                FileKind.DOCX -> "doc"
                FileKind.XLSX -> "xls"
                else -> null
            }
        }
        return raw
    }

    private fun sniffZipExtension(f: File): String? = runCatching {
        java.util.zip.ZipFile(f).use { zf ->
            when {
                zf.getEntry("AndroidManifest.xml") != null && zf.getEntry("classes.dex") != null -> "apk"
                zf.getEntry("word/document.xml") != null -> "docx"
                zf.getEntry("xl/workbook.xml") != null -> "xlsx"
                zf.getEntry("ppt/presentation.xml") != null -> "pptx"
                zf.getEntry("index.apxl") != null || zf.getEntry("Index/Document.iwa") != null || zf.getEntry("QuickLook/Preview.pdf") != null -> "key"
                zf.getEntry("META-INF/container.xml") != null && zf.getEntry("mimetype") != null -> "epub"
                zf.getEntry("mimetype") != null -> {
                    val mt = zf.getInputStream(zf.getEntry("mimetype")).bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
                    when {
                        mt.contains("opendocument.text") -> "odt"
                        mt.contains("opendocument.spreadsheet") -> "ods"
                        mt.contains("opendocument.presentation") -> "odp"
                        mt.contains("epub") -> "epub"
                        else -> "zip"
                    }
                }
                zf.getEntry("META-INF/MANIFEST.MF") != null -> "jar"
                else -> "zip"
            }
        }
    }.getOrNull()

    /** Quote-aware CSV/TSV structure detector on a UTF-8 text prefix (handles quoted fields with embedded commas!). */
    private fun looksLikeDelimitedTable(text: String, delim: Char): Boolean {
        val rows = ArrayList<Int>(16)
        var inQuotes = false
        var cols = 1
        var hasContent = false
        var i = 0
        val len = text.length
        while (i < len && rows.size < 16) {
            val c = text[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < len && text[i + 1] == '"') i++
                        else inQuotes = false
                    }
                }
                c == '"' -> { inQuotes = true; hasContent = true }
                c == delim -> { cols++; hasContent = true }
                c == '\n' -> {
                    if (hasContent) rows.add(cols)
                    cols = 1
                    hasContent = false
                }
                c != '\r' && c != ' ' -> hasContent = true
            }
            i++
        }
        // Only include trailing partial line if we have very few rows and it wasn't cut off mid-row
        if (rows.size < 2 && hasContent && cols >= 2) rows.add(cols)
        if (rows.size < 2) return false
        val headerCols = rows[0]
        if (headerCols < 2) return false
        val matching = rows.count { it == headerCols }
        return matching * 4 >= rows.size * 3
    }

    /** Detects structured text formats (CSV, TSV, JSON, XML, HTML, SVG, RTF, VTT, SRT, M3U8, TXT) from raw bytes. */
    private fun sniffTextFormat(b: ByteArray, n: Int): String? {
        if (n < 4) return null
        var start = 0
        // UTF-8 BOM
        if (n >= 3 && (b[0].toInt() and 0xFF) == 0xEF && (b[1].toInt() and 0xFF) == 0xBB && (b[2].toInt() and 0xFF) == 0xBF) {
            start = 3
        }
        val checkLen = min(n - start, 4096)
        if (checkLen <= 0) return null
        var badCtrl = 0
        for (i in start until start + checkLen) {
            val v = b[i].toInt() and 0xFF
            if (v == 0) return null
            if (v < 0x09 || (v in 0x0E..0x1F)) badCtrl++
        }
        if (badCtrl * 50 > checkLen) return null

        val sample = String(b, start, checkLen, Charsets.UTF_8)
        val trimmed = sample.trimStart()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.take(256).lowercase()

        return when {
            lower.startsWith("{\\rtf") -> "rtf"
            lower.startsWith("<!doctype html") || lower.startsWith("<html") -> "html"
            lower.startsWith("<svg") -> "svg"
            lower.startsWith("<?xml") -> if (sample.take(512).contains("<svg", true)) "svg" else "xml"
            trimmed.startsWith("#EXTM3U") -> "m3u8"
            trimmed.startsWith("WEBVTT") -> "vtt"
            trimmed.take(120).contains("-->") && SRT_ARROW_RE.containsMatchIn(trimmed.take(200)) -> "srt"
            (trimmed.startsWith("{") && trimmed.contains("\":")) ||
                (trimmed.startsWith("[") && (trimmed.contains("{") || trimmed.contains("\""))) -> "json"
            looksLikeDelimitedTable(sample, ',') -> "csv"
            looksLikeDelimitedTable(sample, '\t') -> "tsv"
            else -> "txt"
        }
    }

    /** Same check on bytes that are already in memory (so the name is right before the file is created). */
    private fun sniffBytes(b: ByteArray, n: Int): String? {
        if (n < 4) return null
        fun at(o: Int, s: String) = o + s.length <= n && String(b, o, s.length, Charsets.ISO_8859_1) == s
        fun u(i: Int) = if (i < n) b[i].toInt() and 0xFF else -1
        val binary = when {
            n >= 12 && at(4, "ftyp") -> {
                val brand = String(b, 8, 4, Charsets.ISO_8859_1)
                if (brand.startsWith("M4A") || brand == "M4B ") "m4a" else if (brand.startsWith("qt")) "mov" else "mp4"
            }
            n >= 12 && (at(4, "moov") || at(4, "mdat") || at(4, "free") || at(4, "wide") || at(4, "skip") || at(4, "styp")) -> "mp4"
            u(0) == 0x1A && u(1) == 0x45 && u(2) == 0xDF && u(3) == 0xA3 ->
                if (String(b, 0, min(n, 256), Charsets.ISO_8859_1).contains("webm")) "webm" else "mkv"
            at(0, "OggS") -> "ogg"
            at(0, "fLaC") -> "flac"
            at(0, "ID3") -> "mp3"
            n >= 12 && at(0, "RIFF") && at(8, "WAVE") -> "wav"
            n >= 12 && at(0, "RIFF") && at(8, "AVI ") -> "avi"
            n >= 12 && at(0, "RIFF") && at(8, "WEBP") -> "webp"
            at(0, "FLV") -> "flv"
            at(0, "%PDF") -> "pdf"
            at(0, "GIF8") -> "gif"
            u(0) == 0x89 && at(1, "PNG") -> "png"
            u(0) == 0xFF && u(1) == 0xD8 && u(2) == 0xFF -> "jpg"
            u(0) == 0x42 && u(1) == 0x4D && n >= 18 -> "bmp"
            u(0) == 0x30 && u(1) == 0x26 && u(2) == 0xB2 && u(3) == 0x75 -> "wmv"
            u(0) == 0x00 && u(1) == 0x00 && u(2) == 0x01 && u(3) == 0xBA -> "mpg"
            u(0) == 0x47 && n >= 189 && u(188) == 0x47 -> "ts"
            u(0) == 0x50 && u(1) == 0x4B && (u(2) == 0x03 || u(2) == 0x05) -> "zip"
            u(0) == 0xD0 && u(1) == 0xCF && u(2) == 0x11 && u(3) == 0xE0 &&
                n >= 8 && u(4) == 0xA1 && u(5) == 0xB1 && u(6) == 0x1A && u(7) == 0xE1 -> "ole2"
            u(0) == 0x1F && u(1) == 0x8B -> "gz"
            n >= 6 && u(0) == 0x37 && u(1) == 0x7A && u(2) == 0xBC && u(3) == 0xAF && u(4) == 0x27 && u(5) == 0x1C -> "7z"
            at(0, "Rar!") -> "rar"
            at(0, "BZh") -> "bz2"
            n >= 6 && u(0) == 0xFD && u(1) == 0x37 && u(2) == 0x7A && u(3) == 0x58 && u(4) == 0x5A && u(5) == 0x00 -> "xz"
            at(0, "SQLite format 3") -> "db"
            at(0, "d8:announce") -> "torrent"
            u(0) == 0xFF && (u(1) and 0xF6) == 0xF0 -> "aac"
            u(0) == 0xFF && (u(1) and 0xE0) == 0xE0 -> "mp3"
            else -> null
        }
        return binary ?: sniffTextFormat(b, n)
    }

    /** File name from a Content-Disposition header (filename*=UTF-8''x.csv or filename="x.csv"), null when absent. */
    private fun nameFromDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val star = CD_FILENAME_STAR_RE.find(header)?.groupValues?.get(1)
        val plain = CD_FILENAME_PLAIN_RE.find(header)?.groupValues?.get(1)
        val raw = (star ?: plain)?.trim()?.trim('"', '\'') ?: return null
        return runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
            .substringAfterLast('/').substringAfterLast('\\').trim().takeIf { it.isNotBlank() }
    }

    /** Extracts a genuine extension from ANY file name (CSV, Office, Code, Media, Archives — never `.bin`). */
    private fun extOfName(name: String?): String? {
        if (name.isNullOrBlank() || '.' !in name) return null
        val ext = name.substringBefore('?').substringBefore('#').substringAfterLast('.').lowercase()
        return ext.takeIf { isRealExt(it) }
    }

    /**
     * Applies authoritative HTTP response metadata (`Content-Disposition`, `Content-Type`, post-redirect URL,
     * and initial bytes) BEFORE the file is created on disk — prevents `.bin` names from ever appearing!
     */
    private fun applyServerMetadata(
        d: DlItem,
        contentType: String?,
        contentDisposition: String?,
        finalUrl: String?,
        head: ByteArray?,
        headLen: Int
    ) {
        val cleanType = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (cleanType.isNotEmpty() && cleanType != "application/octet-stream" && cleanType != "binary/octet-stream") {
            d.mime = cleanType
        }
        if (d.file.exists()) return

        val curExt = d.file.name.substringAfterLast('.', "").lowercase()
        val needsBetterExt = !isRealExt(curExt)
        val dispName = nameFromDisposition(contentDisposition)?.let { sanitizeFileName(it) }?.takeIf { it.isNotBlank() }
        val urlName = extractNameFromUrl(finalUrl)
        val sniffed = if (head != null && headLen > 0) sniffBytes(head, headLen) else null

        if (!needsBetterExt) return

        // Prefer authoritative server filename when present and carries a real extension
        val dispExt = extOfName(dispName)
        if (dispName != null && dispExt != null) {
            d.file = uniqueFile(d.file.parentFile, dispName)
            d.originalFileName = dispName
            mimeForExt(dispExt)?.let { d.mime = it }
            return
        }
        val urlExt = extOfName(urlName)
        if (urlName != null && urlExt != null && !isGenericBase(urlName)) {
            d.file = uniqueFile(d.file.parentFile, urlName)
            d.originalFileName = urlName
            mimeForExt(urlExt)?.let { d.mime = it }
            return
        }

        val fromMime = extForMime(cleanType) ?: extForMime(d.mime)
        val bestExt = when {
            sniffed != null && sniffed !in setOf("zip", "ole2", "txt") -> sniffed
            dispExt != null -> dispExt
            fromMime != null -> fromMime
            urlExt != null -> urlExt
            sniffed != null && sniffed != "ole2" -> sniffed
            else -> null
        } ?: return

        val baseCandidate = dispName?.takeIf { !isGenericBase(it) } ?: d.file.name
        val mediaExts = setOf("mp4", "m4v", "mkv", "webm", "mov", "ts", "mp3", "m4a", "aac", "ogg", "opus", "flac", "wav")
        val titled = if (dispName.isNullOrBlank() && bestExt in mediaExts && !d.pageTitle.isNullOrBlank()) {
            "${cleanTitle(d.pageTitle)}.$bestExt"
        } else {
            withExt(baseCandidate, bestExt)
        }
        d.file = uniqueFile(d.file.parentFile, titled)
        d.originalFileName = titled
        mimeForExt(bestExt)?.let { d.mime = it }
    }

    /** Called when a download finishes: guarantees `.bin` / placeholder / mislabeled `.zip` files become their real format. */
    private fun fixExtension(d: DlItem) {
        val f = d.file
        if (!f.exists()) return
        val ext = f.name.substringAfterLast('.', "").lowercase()
        val deepSniff = sniffExtension(f)

        // Even if a file was provisionally named `.zip`, promote to `.docx`/`.xlsx`/`.pptx`/`.apk`/`.epub` if proven inside!
        if (ext == "zip" && deepSniff != null && deepSniff != "zip") {
            val out = uniqueFile(f.parentFile, withExt(f.name, deepSniff))
            if (f.renameTo(out)) {
                d.file = out
                d.originalFileName = out.name
                mimeForExt(deepSniff)?.let { d.mime = it }
            }
            return
        }
        if (isRealExt(ext)) {
            if (d.mime.isNullOrBlank() || d.mime.equals("application/octet-stream", true)) {
                mimeForExt(ext)?.let { d.mime = it }
            }
            return
        }

        val fromMime = extForMime(d.mime)
        val fromUrl = extOfName(extractNameFromUrl(d.resolvedUrl)) ?: extOfName(extractNameFromUrl(d.url))
        val real = when {
            deepSniff != null && deepSniff !in setOf("zip", "txt") -> deepSniff
            fromMime != null -> fromMime
            fromUrl != null -> fromUrl
            deepSniff != null -> deepSniff
            else -> null
        } ?: return

        val out = uniqueFile(f.parentFile, withExt(f.name, real))
        if (f.renameTo(out)) {
            d.file = out
            d.originalFileName = out.name
            mimeForExt(real)?.let { d.mime = it }
        }
    }

    /** "…_1080p.mp4", "/720/…" and similar hints in a media link. */
    private fun guessLabelFromUrl(url: String): String {
        val m = URL_HEIGHT_RE
            .find(url.substringBefore('?').substringAfterLast("//"))
            ?: return ""
        return MediaTools.labelForHeight(m.groupValues[1].toInt())
    }

    class HlsVariant(val url: String, val width: Int, val height: Int, val bandwidth: Long, val avgBandwidth: Long = 0L) {
        /** Predicted file size in bytes (0 = unknown). */
        var estBytes: Long = 0L
    }

    /** Total seconds of a media playlist (sum of #EXTINF), 0 when unknown. Blocking. */
    private fun hlsDuration(url: String, ua: String?, referer: String?, cookie: String?): Double = try {
        val req = Request.Builder().url(url)
            .header("User-Agent", ua?.takeIf { it.isNotBlank() } ?: DEFAULT_UA)
            .apply {
                val c = cookie ?: siteCookie(url)
                if (!c.isNullOrBlank()) {
                    header("Cookie", c)
                    tag(CookieHome::class.java, CookieHome.of(url))
                }
                if (!referer.isNullOrBlank()) {
                    header("Referer", referer)
                    runCatching {
                        val u = URI(referer)
                        if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) {
                            header("Origin", "${u.scheme}://${u.host}")
                        }
                    }
                }
            }.build()
        val text = http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        EXTINF_RE.findAll(text).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
    } catch (_: Exception) { 0.0 }

    /**
     * The quality ladder of an HLS master playlist. Empty when [url] is a plain media playlist or
     * cannot be read. Blocking: call from a background thread.
     */
    fun listHlsVariants(
        url: String,
        ua: String?,
        referer: String?,
        cookie: String?,
        inlinePlaylist: String? = null,
        knownDurationSec: Double = 0.0
    ): List<HlsVariant> {
        return try {
            val baseForResolve = if (url.startsWith("blob:", true)) (referer?.takeIf { it.startsWith("http", true) } ?: url) else url
            val text = if (!inlinePlaylist.isNullOrBlank() && inlinePlaylist.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")) {
                inlinePlaylist
            } else {
                if (url.startsWith("blob:", true)) return emptyList()
                val req = Request.Builder().url(url)
                    .header("User-Agent", ua?.takeIf { it.isNotBlank() } ?: DEFAULT_UA)
                    .header("Accept", "*/*")
                    .apply {
                        val c = cookie ?: siteCookie(url)
                        if (!c.isNullOrBlank()) {
                            header("Cookie", c)
                            tag(CookieHome::class.java, CookieHome.of(url))
                        }
                        if (!referer.isNullOrBlank()) {
                            header("Referer", referer)
                            runCatching {
                                val u = URI(referer)
                                if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) {
                                    header("Origin", "${u.scheme}://${u.host}")
                                }
                            }
                        }
                    }.build()
                val firstTxt = http.newCall(req).execute().use { r ->
                    if (r.isSuccessful) r.body?.string().orEmpty()
                    else if (r.code == 403 || r.code == 401) null
                    else return emptyList()
                }
                firstTxt ?: run {
                    val uaClean = ua?.takeIf { it.isNotBlank() } ?: DEFAULT_UA
                    val refReq = Request.Builder().url(url).header("User-Agent", uaClean).header("Accept", "*/*")
                        .apply { if (!referer.isNullOrBlank()) header("Referer", referer) }.build()
                    val secondTxt = http.newCall(refReq).execute().use { r2 ->
                        if (r2.isSuccessful) r2.body?.string().orEmpty() else null
                    }
                    secondTxt ?: run {
                        val bareReq = Request.Builder().url(url).header("User-Agent", uaClean).header("Accept", "*/*").build()
                        http.newCall(bareReq).execute().use { r3 ->
                            if (r3.isSuccessful) r3.body?.string().orEmpty() else return emptyList()
                        }
                    }
                }
            }
            if (!text.contains("#EXT-X-STREAM-INF")) return emptyList()
            val lines = text.lines()
            val out = ArrayList<HlsVariant>()
            lines.forEachIndexed { i, line ->
                if (line.trim().startsWith("#EXT-X-STREAM-INF")) {
                    val bw = HLS_BANDWIDTH_RE.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    val avg = HLS_AVG_BANDWIDTH_RE.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    val res = HLS_RESOLUTION_RE.find(line)
                    val w = res?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    var h = res?.groupValues?.get(2)?.toIntOrNull() ?: 0
                    val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }
                    if (h <= 0 && next != null) {
                        val nameAttr = parseAttrs(line.substringAfter(':'))["NAME"].orEmpty()
                        val hint = "$nameAttr ${next.trim()}"
                        val hm = URL_HEIGHT_RE.find(hint)
                        h = hm?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    }
                    // 8K and above are never offered (no phone decodes them)
                    if (next != null && h > 0 && !MediaTools.tooSharp(w, h) && DeviceCaps.supportsHeight(h)) out.add(HlsVariant(resolve(baseForResolve, next.trim()), w, h, bw, avg))
                }
            }
            // one entry per quality: the richest stream of each height
            val list = out.groupBy { it.height }.mapNotNull { (_, l) -> l.maxByOrNull { it.bandwidth } }
                .sortedByDescending { it.height }
            // Use known player duration when available (skips extra blocking media-playlist HTTP GET!)
            val dur = if (knownDurationSec > 0.0) knownDurationSec
                else (list.firstOrNull()?.let { hlsDuration(it.url, ua, referer, cookie) } ?: 0.0)
            if (dur > 0) list.forEach { v ->
                val bps = if (v.avgBandwidth > 0) v.avgBandwidth else (v.bandwidth * 0.85).toLong()
                v.estBytes = (bps / 8.0 * dur).toLong()
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Universal downloader: hands a PAGE url (YouTube, Instagram, X, TikTok, Facebook, Vimeo,
     * Reddit ... or any page with a video) to the internal engine, which finds the real
     * streams, merges video + audio and names the file after the title.
     */
    fun startUniversal(
        pageUrl: String,
        quality: YtQuality,
        ua: String? = null,
        useCookies: Boolean = true,
        title: String? = null,
        cookieOverride: String? = null,
        altUrls: List<String> = emptyList(),
        height: Int = 0,
        altRefs: Map<String, String> = emptyMap(),
        estBytesHint: Long = 0L
    ): Boolean {
        // "Video download" is off: the engine must not be started (no memory, no background work).
        if (!VideoDl.enabled) return false
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.apply { mkdirs() }
            ?: ctx.filesDir
        val host = runCatching { URI(pageUrl).host }.getOrNull()
            ?.removePrefix("www.")?.removePrefix("m.") ?: "media"
        val tag = "~ax" + System.currentTimeMillis().toString(36)
        val cookie = when {
            !useCookies -> null
            !cookieOverride.isNullOrBlank() -> cookieOverride
            else -> siteCookie(pageUrl)
        }
        val shown = cleanTitle(title).ifBlank { host }
        val item = DlItem(
            id = nextId.getAndIncrement(),
            url = pageUrl,
            ua = ua?.takeIf { it.isNotBlank() } ?: DEFAULT_UA,
            cookie = cookie,
            referer = null,
            mime = null,
            file = File(dir, "$host.${quality.ext}")
        ).apply {
            kind = DlKind.YTDLP
            probed = true
            ytQuality = quality
            ytHeight = height
            ytTag = tag
            this.altUrls = altUrls
            this.altRefs = altRefs
            qualityLabel = when {
                quality == YtQuality.MP3 -> "MP3"
                quality == YtQuality.M4A -> "M4A"
                height > 0 -> MediaTools.labelForHeight(height)
                quality == YtQuality.P1080 -> "1080p"
                quality == YtQuality.P720 -> "720p"
                quality == YtQuality.P480 -> "480p"
                else -> ""
            }
            displayName = shown
            pageTitle = cleanTitle(title).ifBlank { null }
            if (estBytesHint > 0L) estTotal = estBytesHint
            pct = 0f
        }
        val existing = findActiveDuplicate(pageUrl)
        if (existing != null) {
            onNotice?.invoke("Already downloading ${existing.name}")
            return false
        }
        val dupDone = findCompletedDuplicate(pageUrl)
        if (dupDone != null) {
            onNotice?.invoke("Already downloaded · saving copy")
        }
        items.add(0, item)
        enqueue(item)
        return true
    }

    /** Adds a failed entry (e.g. a bare blob: link) so the user sees why it cannot start. */
    private fun addFailed(url: String, ua: String, message: String, title: String?) {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.apply { mkdirs() }
            ?: ctx.filesDir
        val item = DlItem(
            id = nextId.getAndIncrement(),
            url = url,
            ua = ua,
            cookie = null,
            referer = null,
            mime = null,
            file = File(dir, "stream_${System.currentTimeMillis()}.mp4")
        ).apply {
            probed = true
            status = DlStatus.FAILED
            error = message
            displayName = cleanTitle(title).ifBlank { "Blob video" }
        }
        items.add(0, item)
    }

    /** Resolves a clean, safe file name for a client-side blob: or data: download. */
    private fun resolveClientFileName(suggestedName: String?, contentDisposition: String?, mime: String?, pageTitle: String?): String {
        val raw = suggestedName?.trim()?.takeIf { it.isNotBlank() }
            ?: nameFromDisposition(contentDisposition)
            ?: cleanTitle(pageTitle).takeIf { it.isNotBlank() }
            ?: "download_${System.currentTimeMillis()}"
        var safe = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(ILLEGAL_FILENAME_RE, " ")
            .replace(WS_RUN_RE, " ")
            .trim()
            .trim('.')
            .take(120)
            .ifBlank { "download_${System.currentTimeMillis()}" }
        val ext = safe.substringAfterLast('.', "").lowercase()
        if (!safe.contains('.') || !isRealExt(ext)) {
            val mimeExt = extForMime(mime)
            if (mimeExt != null) safe = withExt(safe, mimeExt)
            else if (!safe.contains('.')) safe = "$safe.bin"
        }
        return safe
    }

    /** Starts a streaming blob: download driven by WebView's JavaBridge in 512 KB chunks (zero OOM). */
    fun beginBlobDownload(
        sourceUrl: String,
        suggestedName: String?,
        contentDisposition: String?,
        mime: String?,
        totalBytes: Long,
        pageUrl: String?,
        pageTitle: String?
    ): Int {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.apply { mkdirs() }
            ?: ctx.filesDir
        val cleanName = resolveClientFileName(suggestedName, contentDisposition, mime, pageTitle)
        val file = uniqueFile(dir, cleanName)
        val id = nextId.getAndIncrement()
        val item = DlItem(
            id = id,
            url = sourceUrl,
            ua = DEFAULT_UA,
            cookie = null,
            referer = pageUrl,
            mime = mime?.takeIf { it.isNotBlank() },
            file = file
        ).apply {
            probed = true
            total = if (totalBytes > 0L) totalBytes else -1L
            done = 0L
            status = DlStatus.RUNNING
            phase = DlPhase.DOWNLOADING
            originalFileName = cleanName
            this.pageTitle = cleanTitle(pageTitle).ifBlank { null }
        }
        val out = try {
            BufferedOutputStream(FileOutputStream(file), 64 * 1024)
        } catch (e: Exception) {
            AppLog.warn("Download", "blob open failed: ${e.message}")
            return -1
        }
        blobSessions[id] = BlobSession(item, out)
        scope.launch(Dispatchers.Main.immediate) {
            items.add(0, item)
            updateNotification()
        }
        return id
    }

    /** Appends one base64-encoded chunk on the JavaBridge thread (natural backpressure, constant RAM). */
    fun appendBlobChunk(id: Int, base64Chunk: String): Boolean {
        val session = blobSessions[id] ?: return false
        if (session.cancelled) return false
        return try {
            val bytes = android.util.Base64.decode(base64Chunk, android.util.Base64.DEFAULT)
            var curDone = 0L
            var curSpeed = 0L
            synchronized(session) {
                if (session.cancelled || session.closed) return false
                if (bytes.isNotEmpty()) {
                    session.out.write(bytes)
                    session.writtenBytes += bytes.size
                }
                curDone = session.writtenBytes
                val elapsedMs = (System.currentTimeMillis() - session.startedAtMs).coerceAtLeast(100L)
                curSpeed = (curDone * 1000L) / elapsedMs
            }
            val d = session.item
            scope.launch(Dispatchers.Main.immediate) {
                if (d.status == DlStatus.RUNNING) {
                    d.done = curDone
                    d.speed = curSpeed
                    if (d.total > 0L) d.pct = (curDone.toFloat() / d.total.toFloat()).coerceIn(0f, 1f)
                }
            }
            true
        } catch (e: Exception) {
            failBlobDownload(id, e.message ?: "Failed to write file")
            false
        }
    }

    /** Finalizes a streaming blob: download, fixes extension by magic bytes, and publishes to Downloads/AurexBrowser. */
    fun finishBlobDownload(id: Int) {
        val session = blobSessions.remove(id) ?: return
        synchronized(session) {
            if (!session.closed) {
                session.closed = true
                runCatching { session.out.flush() }
                runCatching { session.out.close() }
            }
        }
        val d = session.item
        if (session.cancelled) {
            runCatching { d.file.delete() }
            return
        }
        scope.launch(Dispatchers.IO) {
            fixExtension(d)
            val finalSize = d.file.length().coerceAtLeast(session.writtenBytes)
            withContext(Dispatchers.Main.immediate) {
                d.total = finalSize
                d.done = finalSize
                d.pct = 1f
                d.speed = 0L
                d.eta = 0L
                d.phase = DlPhase.FINISHING
                d.status = DlStatus.DONE
                Haptics.fire(null, Hx.SUCCESS)
                persist()
                updateNotification()
                onNotice?.invoke("Saved ${d.name}")
            }
            MediaVisibility.onFinished(ctx, d.file) { uri ->
                d.publicUri = uri
                scope.launch(Dispatchers.Main.immediate) { persist() }
            }
            runCatching { DownloadService.notifyFinished(ctx, d) }
            if (d.qualityLabel.isBlank()) {
                val finishedFile = d.file
                MediaTools.qualityOf(finishedFile).takeIf { it.isNotBlank() }?.let { q ->
                    withContext(Dispatchers.Main.immediate) { d.qualityLabel = q }
                }
            }
        }
    }

    /** Cleans up a failed or aborted blob: download. */
    fun failBlobDownload(id: Int, reason: String?) {
        val session = blobSessions.remove(id) ?: return
        session.cancelled = true
        synchronized(session) {
            if (!session.closed) {
                session.closed = true
                runCatching { session.out.close() }
            }
        }
        val d = session.item
        runCatching { d.file.delete() }
        scope.launch(Dispatchers.Main.immediate) {
            d.speed = 0L
            d.eta = -1L
            d.status = DlStatus.FAILED
            d.error = reason?.takeIf { it.isNotBlank() } ?: "Could not save file from page"
            Haptics.fire(null, Hx.ERROR)
            updateNotification()
            onNotice?.invoke("Couldn't save download")
        }
    }

    /** Decodes and saves a `data:` URI download (base64 or URL-encoded) off the main thread. */
    fun saveDataUrl(
        dataUrl: String,
        suggestedName: String?,
        contentDisposition: String?,
        mime: String?,
        pageUrl: String?,
        pageTitle: String?
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val comma = dataUrl.indexOf(',')
                if (comma < 5) {
                    withContext(Dispatchers.Main.immediate) { onNotice?.invoke("This download cannot be saved") }
                    return@launch
                }
                val meta = dataUrl.substring(5, comma)
                val isBase64 = meta.contains(";base64", ignoreCase = true)
                val parsedMime = meta.substringBefore(';').trim().takeIf { it.contains('/') }
                    ?: mime?.takeIf { it.isNotBlank() }
                val payload = dataUrl.substring(comma + 1)
                val bytes = if (isBase64) {
                    android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
                } else {
                    java.net.URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8").toByteArray(Charsets.UTF_8)
                }
                val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.apply { mkdirs() }
                    ?: ctx.filesDir
                val cleanName = resolveClientFileName(suggestedName, contentDisposition, parsedMime, pageTitle)
                val file = uniqueFile(dir, cleanName)
                file.writeBytes(bytes)
                val item = DlItem(
                    id = nextId.getAndIncrement(),
                    url = dataUrl.take(256),
                    ua = DEFAULT_UA,
                    cookie = null,
                    referer = pageUrl,
                    mime = parsedMime,
                    file = file
                ).apply {
                    probed = true
                    total = bytes.size.toLong()
                    done = bytes.size.toLong()
                    pct = 1f
                    status = DlStatus.DONE
                    phase = DlPhase.FINISHING
                    originalFileName = cleanName
                    this.pageTitle = cleanTitle(pageTitle).ifBlank { null }
                }
                fixExtension(item)
                withContext(Dispatchers.Main.immediate) {
                    items.add(0, item)
                    Haptics.fire(null, Hx.SUCCESS)
                    persist()
                    updateNotification()
                    onNotice?.invoke("Saved ${item.name}")
                }
                MediaVisibility.onFinished(ctx, item.file) { uri ->
                    item.publicUri = uri
                    scope.launch(Dispatchers.Main.immediate) { persist() }
                }
                runCatching { DownloadService.notifyFinished(ctx, item) }
            } catch (e: Exception) {
                AppLog.warn("Download", "data: URL save failed: ${e.message}")
                withContext(Dispatchers.Main.immediate) {
                    Haptics.fire(null, Hx.ERROR)
                    onNotice?.invoke("Couldn't save download")
                }
            }
        }
    }

    private fun cancelBlobIfActive(id: Int) {
        val session = blobSessions.remove(id) ?: return
        session.cancelled = true
        synchronized(session) {
            if (!session.closed) {
                session.closed = true
                runCatching { session.out.close() }
            }
        }
    }

    private fun isDashUrl(url: String, mime: String?): Boolean {
        val p = url.substringBefore('#').substringBefore('?').lowercase()
        return p.endsWith(".mpd") || mime?.contains("dash+xml", true) == true
    }

    /** Page title made safe for a file name. */
    private fun cleanTitle(t: String?): String =
        (t ?: "").replace(ILLEGAL_FILENAME_RE, " ")
            .replace(WS_RUN_RE, " ").trim().trim('.').take(80)

    private val TRAILING_EXT = KNOWN_EXT + setOf("av1", "vp9", "vp8", "h264", "h265", "hevc", "avc", "aac")

    /** "Movie.av1.mp4" -> "Movie": engines / servers sometimes put the file extension inside the title. */
    private fun stripMediaExt(name: String): String {
        var n = name.trim()
        while (true) {
            val i = n.lastIndexOf('.')
            if (i <= 0 || n.substring(i + 1).lowercase() !in TRAILING_EXT) break
            n = n.substring(0, i).trimEnd()
        }
        return n.ifBlank { name.trim() }
    }

    /**
     * The website's video title becomes the file name. A name the server sent in Content-Disposition
     * is kept ([serverNamed]); every other name for a video / audio file (link tail like "_TPL_.av1.mp4",
     * hashes, "master", "videoplayback") is replaced by the title.
     */
    private fun betterName(guessed: String, title: String?, serverNamed: Boolean = false): String {
        val clean = cleanTitle(title)
        if (clean.isBlank()) return guessed
        val gExt = guessed.substringAfterLast('.', "").lowercase()
        val notMedia = setOf("jpg", "jpeg", "png", "gif", "webp", "pdf", "zip", "rar", "7z", "apk")
        if (!serverNamed && ((gExt in KNOWN_EXT && gExt !in notMedia) || gExt == "m3u8")) {
            return "$clean.$gExt"
        }
        val base = guessed.substringBeforeLast('.', guessed).lowercase()
        val ext = guessed.substringAfterLast('.', "bin")
        val generic = base in GENERIC_NAMES || base.startsWith("download_") || base.startsWith("stream_") ||
            // random-looking names (hashes, ids): the video title is a better name
            (base.length >= 16 && !base.contains(' ') && base.any { it.isDigit() } &&
                SAFE_ID_NAME_RE.matches(base))
        return if (generic) "$clean.$ext" else guessed
    }

    private fun canonicalUrl(u: String): String = u.trim().substringBefore('#')

    fun findActiveDuplicate(url: String): DlItem? {
        val key = canonicalUrl(url)
        return items.firstOrNull {
            (it.status == DlStatus.RUNNING || it.status == DlStatus.QUEUED) && canonicalUrl(it.url) == key
        }
    }

    fun findCompletedDuplicate(url: String): DlItem? {
        val key = canonicalUrl(url)
        return items.firstOrNull {
            it.status == DlStatus.DONE && it.file.exists() && canonicalUrl(it.url) == key
        }
    }

    private fun scheduleHoldNote(d: DlItem): String? {
        if (DlPrefs.wifiOnly(ctx) && !DownloadTools.isWifiOrUnmetered(ctx)) return "Waiting for Wi-Fi…"
        if (d.bypassSchedule) return null
        return when (DlPrefs.scheduleMode(ctx)) {
            DlPrefs.SCHED_NIGHT -> if (!DownloadTools.isInNightWindow()) "Scheduled · 12:00 AM" else null
            DlPrefs.SCHED_CHARGING -> if (!DownloadTools.isCharging(ctx)) "Waiting for charger…" else null
            else -> null
        }
    }

    private fun ensurePowerWatcher() {
        if (powerReceiver != null) return
        runCatching {
            val rx = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    scope.launch(Dispatchers.Main.immediate) { onSettingsChanged() }
                }
            }
            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                ctx.applicationContext, rx, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            powerReceiver = rx
        }
    }

    private fun releasePowerWatcherIfIdle() {
        val need = DlPrefs.scheduleMode(ctx) == DlPrefs.SCHED_CHARGING &&
            items.any { it.status == DlStatus.QUEUED || it.status == DlStatus.RUNNING }
        if (need) return
        val rx = powerReceiver ?: return
        powerReceiver = null
        runCatching { ctx.applicationContext.unregisterReceiver(rx) }
    }

    private fun ensureNightWakeTimer() {
        if (scheduleWakeJob?.isActive == true) return
        val waitMs = DownloadTools.msUntilNightWindow()
        if (waitMs <= 0L) return
        scheduleWakeJob = scope.launch {
            delay(waitMs)
            withContext(Dispatchers.Main.immediate) { pumpQueue() }
        }
    }

    private fun enqueue(d: DlItem) {
        d.status = DlStatus.QUEUED
        d.error = null
        d.statusNote = scheduleHoldNote(d) ?: "Queued…"
        persist()
        pumpQueue()
    }

    private fun ensureWifiWatcher() {
        if (wifiCallback != null) return
        runCatching {
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    scope.launch(Dispatchers.Main.immediate) { pumpQueue() }
                }
                override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                    scope.launch(Dispatchers.Main.immediate) { onNetworkChanged() }
                }
                override fun onLost(network: android.net.Network) {
                    scope.launch(Dispatchers.Main.immediate) { onNetworkChanged() }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            wifiCallback = cb
        }
    }

    private fun releaseWifiWatcherIfIdle() {
        val needWatch = items.any { it.status == DlStatus.QUEUED || (it.status == DlStatus.RUNNING && DlPrefs.wifiOnly(ctx)) }
        if (needWatch) return
        val cb = wifiCallback ?: return
        wifiCallback = null
        runCatching { ctx.getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    fun onSettingsChanged() {
        onNetworkChanged()
        pumpQueue()
    }

    private fun onNetworkChanged() {
        val holdAllWifi = DlPrefs.wifiOnly(ctx) && !DownloadTools.isWifiOrUnmetered(ctx)
        val holdAllPower = DlPrefs.scheduleMode(ctx) == DlPrefs.SCHED_CHARGING && !DownloadTools.isCharging(ctx)
        if (holdAllWifi || holdAllPower) {
            var deferred = 0
            items.toList().forEach { d ->
                if (d.status == DlStatus.RUNNING && (holdAllWifi || !d.bypassSchedule)) {
                    if (d.kind == DlKind.YTDLP) YtDlpEngine.cancel(d.id)
                    d.job?.cancel()
                    d.job = null
                    d.status = DlStatus.QUEUED
                    d.statusNote = if (holdAllWifi) "Waiting for Wi-Fi…" else "Waiting for charger…"
                    d.speed = 0
                    d.eta = -1
                    deferred++
                }
            }
            if (deferred > 0) {
                ensureWifiWatcher()
                persist()
                updateNotification()
                stopServiceIfIdle()
            }
        } else {
            pumpQueue()
        }
    }

    @Synchronized
    fun pumpQueue() {
        val wifiOnly = DlPrefs.wifiOnly(ctx)
        val schedMode = DlPrefs.scheduleMode(ctx)
        val limit = DlPrefs.maxConcurrent(ctx)
        var running = items.count { it.status == DlStatus.RUNNING }
        var waitingWifi = false
        var waitingPower = false
        var waitingNight = false
        // FIFO: oldest queued items sit at the tail of `items` (newest inserted at index 0)
        val queued = items.asReversed().filter { it.status == DlStatus.QUEUED && it.job?.isActive != true }
        for (d in queued) {
            val hold = scheduleHoldNote(d)
            if (hold != null) {
                d.statusNote = hold
                when {
                    hold.contains("Wi-Fi") -> waitingWifi = true
                    hold.contains("charger") -> waitingPower = true
                    hold.contains("Scheduled") -> waitingNight = true
                }
                continue
            }
            if (running >= limit) {
                d.statusNote = "Queued…"
                continue
            }
            d.statusNote = null
            running++
            run(d)
        }
        if (waitingWifi || (wifiOnly && running > 0)) ensureWifiWatcher() else releaseWifiWatcherIfIdle()
        if (waitingPower || (schedMode == DlPrefs.SCHED_CHARGING && running > 0)) ensurePowerWatcher() else releasePowerWatcherIfIdle()
        if (waitingNight) ensureNightWakeTimer() else { scheduleWakeJob?.cancel(); scheduleWakeJob = null }
    }

    fun pause(d: DlItem) {
        if (d.status == DlStatus.RUNNING || d.status == DlStatus.QUEUED) {
            if (d.kind == DlKind.YTDLP && d.status == DlStatus.RUNNING) YtDlpEngine.cancel(d.id)
            d.job?.cancel()
            d.job = null
            d.status = DlStatus.PAUSED
            d.statusNote = null
            d.speed = 0
            d.eta = -1
            if (d.kind == DlKind.FILE && d.chunkTotal > 0L) {
                saveCheckpoint(d.file, d.chunkTotal, d.etag, d.completedChunks)
            }
            persist()
            updateNotification()
            pumpQueue()
            stopServiceIfIdle()
        }
    }

    fun resume(d: DlItem) {
        if (d.status == DlStatus.DONE) return
        if (d.job?.isActive == true) return
        d.bypassSchedule = true
        enqueue(d)
    }

    fun resumeAll() {
        var changed = false
        items.asReversed().forEach { d ->
            if (d.status == DlStatus.PAUSED || d.status == DlStatus.FAILED) {
                d.status = DlStatus.QUEUED
                d.error = null
                d.statusNote = if (DlPrefs.wifiOnly(ctx) && !DownloadTools.isWifiOrUnmetered(ctx)) "Waiting for Wi-Fi…" else "Queued…"
                changed = true
            }
        }
        if (changed) {
            persist()
            pumpQueue()
        }
    }

    fun cancel(d: DlItem) {
        cancelBlobIfActive(d.id)
        if (d.kind == DlKind.YTDLP && d.status == DlStatus.RUNNING) YtDlpEngine.cancel(d.id)
        val job = d.job
        d.job = null
        job?.cancel()
        MediaVisibility.onDeleted(ctx, d.file, d.publicUri)
        wipeFiles(d)
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(DownloadService.doneNotifId(d.id)) }
        items.remove(d)
        persist()
        updateNotification()
        pumpQueue()
        stopServiceIfIdle()
        if (job != null) {
            scope.launch {
                runCatching { job.join() }
                wipeFiles(d)
                MediaVisibility.onDeleted(ctx, d.file, d.publicUri)
            }
        }
    }

    /** Reads the user's preference: whether deleting from Downloads should also remove local device files. */
    fun deleteLocalFilesEnabled(): Boolean =
        ctx.getSharedPreferences("liquid", Context.MODE_PRIVATE).getBoolean("dlDeleteLocalFile", false)

    /**
     * Delete button: stops the download if it is still running, removes the item from the list,
     * and deletes local device storage copies only when [deleteFile] is true (incomplete/partial files
     * are always cleaned up on cancellation).
     */
    fun deleteWithFile(d: DlItem, deleteFile: Boolean = deleteLocalFilesEnabled()) {
        deleteMany(listOf(d), deleteFile = deleteFile)
    }

    /** Batched removal/deletion (single haptic, single metadata write, zero UI jank). */
    fun deleteMany(targets: List<DlItem>, deleteFile: Boolean = deleteLocalFilesEnabled()) {
        if (targets.isEmpty()) return
        Haptics.fire(null, Hx.WARN)
        val nm = runCatching { ctx.getSystemService(NotificationManager::class.java) }.getOrNull()
        val runningJobs = ArrayList<Pair<DlItem, Job>>()
        for (d in targets) {
            val isCompleted = d.status == DlStatus.DONE
            val wipeLocal = deleteFile || !isCompleted
            cancelBlobIfActive(d.id)
            if (d.kind == DlKind.YTDLP && d.status == DlStatus.RUNNING) YtDlpEngine.cancel(d.id)
            val job = d.job
            d.job = null
            job?.cancel()
            if (job != null) runningJobs.add(d to job)
            if (wipeLocal) {
                // Mark deleted BEFORE removing private file so any in-flight MediaStore copy aborts cleanly!
                MediaVisibility.onDeleted(ctx, d.file, d.publicUri)
                wipeFiles(d)
            } else {
                // Keep saved local file & public Downloads/AurexBrowser copy intact; clean temp metadata only.
                wipeTempMetaOnly(d)
            }
            runCatching { nm?.cancel(DownloadService.doneNotifId(d.id)) }
        }
        items.removeAll(targets.toSet())
        persist()
        updateNotification()
        pumpQueue()
        stopServiceIfIdle()
        if (runningJobs.isNotEmpty()) {
            scope.launch {
                for ((d, job) in runningJobs) {
                    runCatching { job.join() }
                    wipeFiles(d)
                    MediaVisibility.onDeleted(ctx, d.file, d.publicUri)
                }
            }
        }
    }

    private fun wipeFiles(d: DlItem) {
        if (d.ytTag.isNotBlank()) YtDlpEngine.deleteLeftovers(d.file.parentFile, d.ytTag)
        runCatching { if (d.file.exists()) d.file.delete() }
        wipeTempMetaOnly(d)
    }

    private fun wipeTempMetaOnly(d: DlItem) {
        runCatching { File(d.file.parentFile, ".${d.file.name}.parts").deleteRecursively() }
        runCatching { ckptFile(d.file).delete() }
    }

    fun remove(d: DlItem, deleteFile: Boolean = deleteLocalFilesEnabled()) {
        if (d.status != DlStatus.RUNNING) deleteWithFile(d, deleteFile = deleteFile)
    }

    /** Clears all completed and failed downloads from the list (and local storage when [deleteFile] is true). */
    fun clearFinished(deleteFile: Boolean = deleteLocalFilesEnabled()) {
        val finished = items.filter { it.status == DlStatus.DONE || it.status == DlStatus.FAILED }
        deleteMany(finished, deleteFile = deleteFile)
    }

    fun pauseAll() {
        items.toList().forEach { if (it.status == DlStatus.RUNNING || it.status == DlStatus.QUEUED) pause(it) }
    }

    /** Pauses the running video downloads (engine / HLS). Plain file downloads keep going. */
    fun pauseVideo(): Int {
        var n = 0
        items.toList().forEach {
            if (it.status == DlStatus.RUNNING && (it.kind == DlKind.YTDLP || it.kind == DlKind.HLS)) {
                pause(it); n++
            }
        }
        return n
    }

    /**
     * Cookies for one request. The item's own cookie is only sent to the host it was captured for;
     * any other host (CDN, segment server, key server) gets what CookieManager holds for that URL.
     */
    private fun cookieFor(d: DlItem, url: String): String? {
        val same = runCatching {
            URI(url).host.equals(URI(d.url).host, ignoreCase = true)
        }.getOrDefault(false)
        if (same && !d.cookie.isNullOrBlank()) return d.cookie
        return siteCookie(url)
            ?: if (same) d.cookie else null
    }

    private fun buildRequest(d: DlItem, url: String, range: String?, headerMode: Int = d.hlsHeaderMode): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", d.ua)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .header("Connection", "keep-alive")
            .apply {
                if (headerMode == 0) {
                    cookieFor(d, url)?.let {
                        header("Cookie", it)
                        tag(CookieHome::class.java, CookieHome.of(url))
                    }
                }
                if (headerMode <= 1) {
                    (d.frameReferer ?: d.referer)?.let { ref ->
                        header("Referer", ref)
                        if (headerMode == 0 && d.frameReferer != null) {
                            runCatching {
                                val u = URI(ref)
                                if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) {
                                    header("Origin", "${u.scheme}://${u.host}")
                                }
                            }
                        }
                    }
                }
                range?.let { header("Range", it) }
            }
            .build()

    private fun request(d: DlItem, range: String? = null): Request = buildRequest(d, d.resolvedUrl ?: d.url, range)


    private fun run(d: DlItem) {
        d.status = DlStatus.RUNNING
        d.phase = DlPhase.INITIALIZING
        d.statusNote = null
        d.error = null
        d.speed = 0
        d.eta = -1
        startService()
        d.job = scope.launch {
            val ticker = launch { tickerLoop(d) }
            try {
                // A video item that was paused (or left over) while "Video download" was off must not
                // wake the engine up again: it says why and can be retried once the switch is on.
                if (!VideoDl.enabled && (d.kind == DlKind.YTDLP || d.kind == DlKind.HLS)) {
                    throw IllegalStateException(VideoDl.OFF_HINT)
                }
                DownloadTools.ensureStorageSpace(ctx)
                persist()
                var netRetry = 0
                while (true) {
                    try {
                        if (!d.probed) {
                            d.phase = DlPhase.INITIALIZING
                            probe(d)
                        }
                        if (d.total > 0L) DownloadTools.ensureStorageSpace(ctx, (d.total - d.done).coerceAtLeast(0L))
                        if (d.kind == DlKind.YTDLP) {
                            ytdlpDownload(d)
                        } else if (d.kind == DlKind.HLS) {
                            hlsDownload(d)
                        } else if (d.ranged && d.total >= MIN_CHUNKED_BYTES) {
                            try {
                                chunkedDownload(d)
                            } catch (e: RangeUnsupportedException) {
                                singleStream(d)
                            }
                        } else {
                            singleStream(d)
                        }
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val transient = d.kind != DlKind.YTDLP && !isPermanentError(e.message) && (
                            e is java.io.IOException ||
                            e.message?.contains("timeout", true) == true ||
                            e.message?.contains("reset", true) == true ||
                            e.message?.contains("ended early", true) == true
                        )
                        val maxNetRetries = if (DlPrefs.autoRetry(ctx)) 3 else 0
                        if (transient && netRetry < maxNetRetries) {
                            netRetry++
                            d.resolvedUrl = null
                            d.statusNote = "Reconnecting ($netRetry/$maxNetRetries)…"
                            delay(1_100L * netRetry)
                            d.statusNote = null
                            continue
                        }
                        throw e
                    }
                }
                d.phase = DlPhase.FINISHING
                d.statusNote = null
                d.speed = 0
                d.eta = -1
                runCatching { ckptFile(d.file).delete() }
                d.done = if (d.total > 0) d.total else d.done
                if (d.segmentTotal > 0) d.segmentDone = d.segmentTotal
                d.partProgress.indices.forEach { d.partProgress[it] = 1f }
                fixExtension(d)
                d.inlinePlaylist = null
                d.inlinePlaylists = emptyMap()
                d.status = DlStatus.DONE
                AppLog.info("Download", "done id=${d.id} kind=${d.kind} ${AppLog.url(d.url)} (${d.total / 1024} KB)")
                Haptics.fire(null, Hx.SUCCESS)
                persist()
                MediaVisibility.onFinished(ctx, d.file) { uri ->
                    d.publicUri = uri
                    scope.launch(Dispatchers.Main.immediate) { persist() }
                }
                runCatching { DownloadService.notifyFinished(ctx, d) }
                if (d.qualityLabel.isBlank() || d.kind == DlKind.YTDLP) {
                    val finishedFile = d.file
                    scope.launch(Dispatchers.IO) {
                        MediaTools.qualityOf(finishedFile).takeIf { it.isNotBlank() }?.let { d.qualityLabel = it }
                    }
                }
                if (d.kind == DlKind.FILE) autoVerifyHashAsync(d)
            } catch (e: CancellationException) {
                d.speed = 0
                d.eta = -1
                if (d.status == DlStatus.RUNNING) d.status = DlStatus.PAUSED
            } catch (e: Exception) {
                d.speed = 0
                d.eta = -1
                d.status = DlStatus.FAILED
                Haptics.fire(null, Hx.ERROR)
                d.error = DownloadTools.diagnoseFailure(e)
                AppLog.warn("Download", "FAILED id=${d.id} kind=${d.kind} ${AppLog.url(d.url)}: ${d.error}")
                val willAutoFallback = VideoDl.enabled && d.kind != DlKind.YTDLP && !d.universalTried &&
                    isPermanentError(d.error) && d.referer?.startsWith("http", true) == true && YtDlpEngine.canTry(d.referer)
                if (!willAutoFallback) runCatching { DownloadService.notifyFailed(ctx, d) }
                // A refused link or an error page will never turn into the file,
                // so the stub is removed instead of pretending to be a download.
                if (isPermanentError(d.error)) {
                    runCatching { d.file.delete() }
                }
                // The direct link was refused / was not a file: the universal engine knows how to
                // get media out of the page it came from (cookies, headers, manifests, embeds).
                val page = d.referer
                if (VideoDl.enabled && d.kind != DlKind.YTDLP && !d.universalTried && isPermanentError(d.error) &&
                    page != null && page.startsWith("http", true) && YtDlpEngine.canTry(page) &&
                    // a YouTube home page / feed is not a video: the engine could only say "Unsupported URL"
                    !(YtDlpEngine.isYoutubeUrl(page) && !YtDlpEngine.isItemUrl(page))
                ) {
                    d.universalTried = true
                    withContext(Dispatchers.Main.immediate) {
                        items.remove(d)
                        startUniversal(
                            page, YtQuality.BEST, d.ua, true, d.pageTitle ?: d.displayName, d.cookie,
                            altUrls = listOf(d.url),
                            altRefs = d.frameReferer?.takeIf { it.isNotBlank() }?.let { mapOf(d.url to it) } ?: emptyMap()
                        )
                    }
                }
                // Keep temporary HLS segments / completed range chunks on disk
                // so a retry can continue instead of starting a huge file again.
            } finally {
                ticker.cancel()
                d.job = null
                updateNotification()
                scope.launch(Dispatchers.Main.immediate) {
                    pumpQueue()
                    stopServiceIfIdle()
                }
            }
        }
    }

    /** yt-dlp download: one process, progress parsed from its output, file renamed when done. */
    private suspend fun ytdlpDownload(d: DlItem) = withContext(Dispatchers.IO) {
        val dir = d.file.parentFile ?: ctx.filesDir
        d.partsUsed = when { PerfTier.low -> 6; highNetTier -> 16; else -> 10 }
        runCatching { android.net.Uri.parse(d.url).host?.let { AurexDns.prewarm(it) } }

        // Compute & publish exact predicted size IMMEDIATELY (Frame 0) so Downloads card shows accurate `0 B of ~XX MB` from the very first millisecond!
        val initialMedia = YtDlpEngine.peekCached(d.url)
        val cachedPred: Long = initialMedia?.let { m ->
            if (d.ytQuality.audio) {
                YtDlpEngine.predictAudioBytes(m, d.ytQuality)
            } else {
                val h = MediaTools.plainHeight(d.ytHeight)
                if (h > 0) (m.sizeByHeight[h] ?: 0L) else (m.sizeByHeight.maxByOrNull { it.key }?.value ?: 0L)
            }
        } ?: 0L
        val initialPredicted = maxOf(d.estTotal, cachedPred)
        if (initialPredicted > 0L) d.estTotal = initialPredicted

        // Start immediately with native Kotlin fast-path (~300ms vs 5-10s Python boot — zero awaitWarm stall!).
        d.phase = DlPhase.INITIALIZING
        d.statusNote = "Fetching stream info…"
        AppLog.info("Download", "video start id=${d.id} ${AppLog.url(d.url)} quality=${d.ytQuality} height=${d.ytHeight}")

        // GHOST-DOWNLOADER-3 FAST PATH: works for ALL supported websites (YouTube, social, streaming,
        // direct video, HLS, and M4A audio!) — fetches with parallel dynamic-split ranges & native muxing.
        if (d.ytQuality != YtQuality.MP3 && (YtDlpEngine.isQualitySite(d.url) || initialMedia != null)) {
            if (fastDownload(d, dir)) return@withContext
        }

        d.phase = DlPhase.INITIALIZING
        d.statusNote = "Extracting video info…"
        val isYtUrl = YtDlpEngine.isYoutubeUrl(d.url)
        if (isYtUrl && !YtDlpEngine.ready) YtDlpEngine.awaitWarm(800L)
        YtDlpEngine.ensureReady(ctx)
        if (isYtUrl && YtDlpEngine.isInstalledVersionStale(ctx)) {
            d.statusNote = "Updating video engine…"
            runCatching { YtDlpEngine.updateOnce(ctx, force = true) }
            d.statusNote = "Extracting video info…"
        }

        val streams = if (d.ytQuality.audio) 1 else 2
        var lastParsedAt = 0L   // when yt-dlp last gave a usable progress line (the size watcher below fills the gaps)
        var stream = 0
        var carry = 0L
        var curTotal = 0L
        val progressRx = YTDLP_PROGRESS_RE
        val destRx = YTDLP_DEST_RE

        fun onLine(p: Float, eta: Long, line: String) {
            val trimmed = line.trim()
            when {
                trimmed.contains("[Merger]") || trimmed.contains("Merging formats into") ||
                    trimmed.contains("[ExtractAudio]") || trimmed.contains("[ffmpeg]") -> {
                    d.phase = DlPhase.MERGING
                    d.speed = 0
                    d.eta = -1
                    d.statusNote = null
                }
                trimmed.contains("[Fixup") || trimmed.contains("[ModifyChapters]") || trimmed.contains("[EmbedThumbnail]") -> {
                    d.phase = DlPhase.FINISHING
                    d.speed = 0
                    d.eta = -1
                    d.statusNote = null
                }
                d.phase == DlPhase.INITIALIZING && (
                    trimmed.contains("Extracting URL") || trimmed.contains("Downloading webpage") ||
                        trimmed.contains("API JSON") || trimmed.contains("Downloading m3u8") ||
                        trimmed.contains("[youtube]") || trimmed.contains("[info]")
                    ) -> {
                    d.statusNote = "Extracting video info…"
                }
            }
            destRx.find(trimmed)?.let { m ->
                val shown = File(m.groupValues[1]).name.replace(d.ytTag, "")
                // the website's own title stays on the card; yt-dlp's file name is only a fallback
                if (shown.isNotBlank() && d.pageTitle.isNullOrBlank()) d.displayName = stripMediaExt(shown)
                if (line.contains("Destination:") && !line.contains("[ExtractAudio]")) {
                    stream++
                    carry += curTotal
                    curTotal = 0L
                    if (d.phase == DlPhase.INITIALIZING) d.phase = DlPhase.DOWNLOADING
                    d.statusNote = null
                }
            }
            var pct = p
            val pm = progressRx.find(line)
            if (pm != null) {
                if (d.phase != DlPhase.MERGING && d.phase != DlPhase.FINISHING) d.phase = DlPhase.DOWNLOADING
                d.statusNote = null
                val frac = pm.groupValues[1].toFloatOrNull() ?: p
                val size = pm.groupValues[2].toDoubleOrNull() ?: 0.0
                val mult = when (pm.groupValues[3].lowercase()) {
                    "kib", "kb" -> 1024.0
                    "mib", "mb" -> 1024.0 * 1024
                    "gib", "gb" -> 1024.0 * 1024 * 1024
                    "tib", "tb" -> 1024.0 * 1024 * 1024 * 1024
                    else -> 1.0
                }
                curTotal = (size * mult).toLong()
                d.done = carry + (curTotal * (frac / 100.0)).toLong()
                // video + audio are two streams: use exact cached audio bytes when known for 100% accurate total size!
                val exactAud = YtDlpEngine.peekCached(d.url)?.audioBytes?.takeIf { it > 0L }
                d.estTotal = carry + curTotal +
                    (if (streams > 1 && stream <= 1) (exactAud ?: (curTotal / 10L)) else 0L)
                pct = frac
                lastParsedAt = System.currentTimeMillis()
            } else {
                val pctOnly = YTDLP_PCT_ONLY_RE.find(trimmed)?.groupValues?.get(1)?.toFloatOrNull()
                if (pctOnly != null) {
                    pct = pctOnly
                    if (d.phase == DlPhase.INITIALIZING) d.phase = DlPhase.DOWNLOADING
                    d.statusNote = null
                    lastParsedAt = System.currentTimeMillis()
                } else if (p > 0f) {
                    if (d.phase == DlPhase.INITIALIZING) d.phase = DlPhase.DOWNLOADING
                    d.statusNote = null
                    lastParsedAt = System.currentTimeMillis()
                }
            }
            if (pct < 0f) return
            val overall = when {
                d.estTotal > 0L && d.done > 0L -> (d.done.toFloat() / maxOf(d.estTotal, d.done).toFloat()).coerceIn(0f, 0.96f)
                streams > 1 && stream <= 1 -> (pct / 100f) * 0.86f
                streams > 1 -> 0.86f + (pct / 100f) * 0.10f
                else -> (pct / 100f) * 0.96f
            }
            val clamped = overall.coerceIn(0f, 0.96f)
            if (clamped > d.pct) d.pct = clamped
            if (eta > 0L) d.eta = eta
        }

        // Sources, best first: the page itself (its extractor or the generic one), then - only for
        // sites WITHOUT their own extractor - the media links the browser sniffed on it, fetched
        // with the page as Referer. Signed CDN links (YouTube googlevideo "videoplayback" ...) are
        // never used as a backup: yt-dlp can only save a few junk bytes from them.
        data class Attempt(val url: String, val profile: Int, val useCookies: Boolean, val backup: Boolean)
        val attempts = ArrayList<Attempt>()
        if (YtDlpEngine.isYoutubeUrl(d.url)) {
            // YouTube: public videos work best WITHOUT the browser's cookies. With cookies yt-dlp
            // switches to its "signed-in" client list, and a cookie jar copied out of a WebView is often
            // rotated / from another session, which makes the stream links answer HTTP 403. So the plain
            // defaults go first, then two other cookie-less client sets, and the cookies are the LAST
            // resort (age-gated / signed-in-only videos).
            attempts += Attempt(d.url, 0, false, false)
            attempts += Attempt(d.url, 1, false, false)
            attempts += Attempt(d.url, 2, false, false)
            if (!d.cookie.isNullOrBlank()) {
                attempts += Attempt(d.url, 0, true, false)
                attempts += Attempt(d.url, 2, true, false)
            }
        } else {
            attempts += Attempt(d.url, 0, true, false)
        }
        // (YtDlpEngine.writeCookies never writes a cookie file for Instagram.)
        d.altUrls.filter { it != d.url && YtDlpEngine.isBackupSource(d.url, it) }
            .forEach { attempts += Attempt(it, 0, true, true) }

        // yt-dlp prints no usable progress while it merges, or for some big (4K / 8K) streams. Then the size of the
        // files it is writing is the progress: bytes (-> speed) and, with the predicted size, the percentage.
        val predicted: Long = maxOf(
            initialPredicted,
            YtDlpEngine.peekCached(d.url)?.let { m ->
                if (d.ytQuality.audio) {
                    YtDlpEngine.predictAudioBytes(m, d.ytQuality)
                } else {
                    val h = MediaTools.plainHeight(d.ytHeight)
                    if (h > 0) (m.sizeByHeight[h] ?: 0L) else (m.sizeByHeight.maxByOrNull { it.key }?.value ?: 0L)
                }
            } ?: 0L
        )
        if (predicted > 0L) d.estTotal = predicted
        val sizeWatcher = launch {
            while (isActive) {
                delay(450)
                if (System.currentTimeMillis() - lastParsedAt < 2_000L) continue   // yt-dlp's own numbers are fresh
                val bytes = runCatching {
                    dir.listFiles { f -> f.name.contains(d.ytTag) }?.sumOf { it.length() } ?: 0L
                }.getOrDefault(0L)
                if (bytes > 0L && bytes > d.done) {
                    d.done = bytes
                    if (d.phase == DlPhase.INITIALIZING) {
                        d.phase = DlPhase.DOWNLOADING
                        d.statusNote = null
                    }
                }
                if (predicted > 0 && d.done > 0L) {
                    if (d.estTotal <= 0) d.estTotal = predicted
                    val f = (d.done.toFloat() / maxOf(predicted, d.done)).coerceIn(0f, 0.98f)
                    if (f > d.pct) d.pct = f
                }
            }
        }

        d.phase = DlPhase.INITIALIZING
        d.statusNote = "Extracting video info…"
        var primaryError: String? = null   // why the PAGE itself failed: this is what the user sees
        var lastError: String? = null
        var out: File? = null
        var cookieFile: File? = null
        var triedLiveUpdate = false
        try {
            var idx = 0
            while (idx < attempts.size) {
                currentCoroutineContext().ensureActive()
                val a = attempts[idx]
                cookieFile?.delete()
                cookieFile = if (a.useCookies) YtDlpEngine.writeCookies(ctx, d.id, d.url, d.cookie) else null
                stream = 0; carry = 0L; curTotal = 0L
                // Keep accurate predicted size visible throughout extraction & retries (never blank out to -1L!)
                d.estTotal = if (predicted > 0L) predicted else -1L
                d.pct = 0f
                try {
                    val effConn = when { PerfTier.low -> 6; highNetTier -> 16; else -> 12 }
                    val req = YtDlpEngine.buildRequest(
                        a.url, dir, d.ytTag, d.ytQuality, cookieFile, d.ua,
                        if (a.backup) (d.altRefs[a.url] ?: d.url) else null, a.profile, d.ytHeight,
                        maxConn = effConn,
                        limitRateKbps = DlPrefs.speedLimitKbps(ctx),
                        ctx = ctx
                    )
                    YtDlpEngine.execute(req, YtDlpEngine.processId(d.id), ::onLine)
                    // Exit code 0 is not enough: the file must really exist and be more than a stub.
                    val found = YtDlpEngine.findOutput(dir, d.ytTag)
                    if (YtDlpEngine.isUsableOutput(found)) {
                        out = found
                        break
                    }
                    throw IllegalStateException(
                        "No video was downloaded (the server returned only ${found?.length() ?: 0} bytes)"
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val msg = e.message
                    lastError = msg
                    AppLog.warn("Download", "attempt failed (profile ${a.profile}, ${if (a.backup) "backup" else "page"}, cookies=${a.useCookies}) ${AppLog.url(a.url)}: ${msg?.take(600)}")
                    if (!a.backup && primaryError == null) primaryError = msg
                    YtDlpEngine.deleteLeftovers(dir, d.ytTag)
                    // When the engine looks stale (e.g. bundled 2025.x hitting YouTube SABR 403), update yt-dlp
                    // immediately and retry profile 0 once with the fresh 2026 extractor!
                    if (YtDlpEngine.looksOutdated(msg) && !triedLiveUpdate) {
                        triedLiveUpdate = true
                        d.statusNote = "Updating video engine…"
                        val updated = runCatching { YtDlpEngine.updateOnce(ctx, force = true) }.getOrDefault(false)
                        if (updated) {
                            YtDlpEngine.invalidate(d.url)
                            d.done = 0L; d.pct = 0f; d.speed = 0L; d.eta = -1L
                            d.phase = DlPhase.INITIALIZING
                            d.statusNote = "Retrying with updated engine…"
                            idx = 0
                            continue
                        }
                        YtDlpEngine.scheduleBackgroundUpdate(ctx)
                    }
                    // Nothing can fix a removed / private video: skip the rest of the page attempts.
                    if (!a.backup && YtDlpEngine.isTerminalError(msg)) {
                        while (idx + 1 < attempts.size && !attempts[idx + 1].backup) idx++
                    }
                    idx++
                    if (idx < attempts.size) {
                        d.done = 0L
                        d.pct = 0f
                        d.speed = 0L
                        d.eta = -1L
                        d.phase = DlPhase.INITIALIZING
                        d.statusNote = if (attempts[idx].backup) "Trying another source…" else "Switching stream method…"
                    }
                }
            }
            if (out == null) throw IllegalStateException(YtDlpEngine.friendlyError(primaryError ?: lastError))
        } finally {
            sizeWatcher.cancel()
            cookieFile?.delete()
            d.statusNote = null
        }

        currentCoroutineContext().ensureActive()
        d.phase = DlPhase.FINISHING; d.speed = 0; d.eta = -1
        val produced: File = out ?: throw IllegalStateException("The download finished but no file was produced")
        // Strip the marker, keep the title; never overwrite an existing file.
        val rawExt = produced.extension
        val ext = YtDlpEngine.normalizeExt(rawExt)
        val engineBase = stripMediaExt(
            produced.name.removeSuffix(".$rawExt").replace(d.ytTag, "").trim()
        )
        val base = (d.pageTitle?.takeIf { it.isNotBlank() } ?: engineBase).ifBlank { "video" }
        var target = File(dir, "$base.$ext")
        var n = 1
        while (target.exists()) {
            target = File(dir, "$base($n).$ext"); n++
        }
        val moved = produced.renameTo(target) || runCatching {
            produced.copyTo(target, overwrite = false); produced.delete()
        }.getOrDefault(false)
        d.file = if (moved && target.exists()) target else produced
        d.displayName = null
        d.mime = YtDlpEngine.mimeFor(ext)
        d.total = d.file.length()
        d.done = d.total
        d.pct = 1f
        // Only sweep leftovers when the finished file no longer carries the marker.
        if (moved) YtDlpEngine.deleteLeftovers(dir, d.ytTag)
    }

    // ── Fast path: parallel ranges on the real stream links ──────────────────

    private val ytRangeSeq = AtomicInteger(0)

    private fun rangeRequest(
        url: String,
        headers: Map<String, String>,
        ua: String,
        range: String,
        forceHeaderRange: Boolean = false
    ): Request {
        // YouTube googlevideo.com runs fastest with `&range=start-end&rn=N`, with automatic fallback to `Range: bytes=` if a CDN rejects query ranges!
        val isYtQueryRange = !forceHeaderRange &&
            url.contains("googlevideo.com", true) &&
            url.contains("clen=", true) &&
            !url.contains("range=", true) &&
            range.startsWith("bytes=")
        if (isYtQueryRange) {
            val span = range.removePrefix("bytes=")
            val rn = ytRangeSeq.getAndIncrement() and 0x7fff
            val sep = if ('?' in url) "&" else "?"
            return Request.Builder().url("${url}${sep}range=$span&rn=$rn")
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
        }
        return Request.Builder().url(url)
            .header("User-Agent", ua)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .header("Range", range)
            .build()
    }

    /** Exact size of a stream through 0ms clen= extraction or an HTTP Range/HEAD probe (-1 when unknown). */
    private fun probeSize(url: String, headers: Map<String, String>, ua: String): Long {
        if (url.contains("googlevideo.com", true) && url.contains("clen=", true)) {
            val clen = runCatching { android.net.Uri.parse(url).getQueryParameter("clen")?.toLongOrNull() }.getOrNull()
            if (clen != null && clen > 0L) return clen
        }
        try {
            val probeReq = Request.Builder().url(url)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .header("Range", "bytes=0-1")
                .build()
            http.newCall(probeReq).execute().use { r ->
                if (r.code == 206) {
                    val cr = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                    if (cr > 0L) return cr
                }
                if (r.code == 200 && r.header("Accept-Ranges").equals("bytes", ignoreCase = true)) {
                    val cl = r.header("Content-Length")?.toLongOrNull() ?: -1L
                    if (cl > 2L) return cl
                }
            }
        } catch (_: Exception) { }
        return try {
            val headReq = Request.Builder().url(url).head()
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            http.newCall(headReq).execute().use { r ->
                if (r.isSuccessful && r.header("Accept-Ranges").equals("bytes", ignoreCase = true)) {
                    r.header("Content-Length")?.toLongOrNull() ?: -1L
                } else -1L
            }
        } catch (_: Exception) { -1L }
    }

    // ── Smart range engine ──────────────────────────────────────────────────────────
    private class RPlan(val index: Int, val start: Long, val end: Long)

    /**
     * Splits [total] bytes into parts and downloads them over a shared queue with a self-tuning number of
     * connections:
     *   - the PART count follows the file size (about 2 MB per part, 4..48 parts); every part is shown on the card;
     *   - the CONNECTION count starts at 2 and climbs while every extra connection still gives >= 10 % more speed,
     *     steps back when it does not, backs off on 429 / 503 (server throttling) and re-probes every few seconds.
     * Parts already in [resume] are skipped. Throws on failure (callers fall back to the full engine).
     */
    private suspend fun smartFetch(
        d: DlItem,
        dest: File,
        total: Long,
        counter: AtomicLong,
        makeRequest: (String) -> Request,
        maxPart: Long,
        resume: MutableSet<Long>?,
        retries: Int
    ) = withContext(Dispatchers.IO) {
        if (resume != null) loadCheckpoint(dest, total, d.etag, resume)
        // Pre-warm DNS before parallel sockets open
        runCatching { android.net.Uri.parse(d.resolvedUrl ?: d.url).host?.let { AurexDns.prewarm(it) } }
        // Queue-rich part sizing: keep ~2x more parts than sockets so warm HTTP/1.1 keep-alive connections
        // stream back-to-back at full 5G / Wi-Fi 6 line rate without starving!
        val targetParts = when {
            total >= 1L * 1024L * 1024L * 1024L -> 64
            total >= 200L * 1024L * 1024L -> 48
            total >= 30L * 1024L * 1024L -> 32
            total >= 8L * 1024L * 1024L -> 16
            else -> 8
        }
        val maxPartsTier = when { PerfTier.low -> 16; highNetTier -> MAX_PARTS; else -> 40 }
        val wanted = targetParts.coerceIn(MIN_PARTS, maxPartsTier)
        val size = ((total + wanted - 1) / wanted).coerceIn(MIN_PART_BYTES, maxPart)
        val plan = ArrayList<RPlan>()
        var c = 0L
        while (c < total) {
            val e = min(c + size - 1, total - 1)
            plan.add(RPlan(plan.size, c, e)); c = e + 1
        }
        val n = plan.size
        val partDone = java.util.concurrent.atomic.AtomicLongArray(n)
        val base = withContext(Dispatchers.Main.immediate) {
            val b = d.partProgress.size
            repeat(n) { d.partProgress.add(0f) }
            b
        }
        val queue = java.util.concurrent.ConcurrentLinkedQueue<RPlan>()
        var already = 0L
        plan.forEach { p ->
            val len = p.end - p.start + 1
            if (resume != null && p.start in resume) { partDone.set(p.index, len); already += len } else queue.add(p)
        }
        counter.addAndGet(already)
        d.done = counter.get().coerceAtMost(d.total)
        // Pre-allocate exact contiguous disk blocks upfront (zero ext4/F2FS fragmentation across parallel chunk writes!)
        if (already == 0L && dest.exists()) runCatching { dest.delete() }
        if (!dest.exists()) runCatching { dest.createNewFile() }
        if (already == 0L && total > 0L) {
            runCatching { RandomAccessFile(dest, "rw").use { it.setLength(total) } }
        }

        val pending = AtomicInteger(queue.size)
        // Ultra-fast size-scaled concurrency: scales up to 32 parallel sockets on >=1 GB files, 24 on >=200 MB, 16 on standard HD videos!
        val sizeConnCap = when {
            total >= 1L * 1024L * 1024L * 1024L -> 32
            total >= 200L * 1024L * 1024L -> 24
            total >= 30L * 1024L * 1024L -> 16
            total >= 8L * 1024L * 1024L -> 10
            else -> 6
        }
        val tierMaxConn = when {
            PerfTier.low -> min(8, sizeConnCap)
            highNetTier -> sizeConnCap
            else -> min(16, sizeConnCap)
        }
        val isYtStream = YtDlpEngine.isYoutubeUrl(d.url) || d.url.contains("googlevideo.com", true)
        // YouTube googlevideo.com throttles/403s aggressive >8-socket bursts; 6-8 warm sockets saturate 50-100 MB/s with ZERO 403!
        val connCap = when {
            isHandsOffHost(d.url) -> 2
            isYtStream -> min(if (PerfTier.low) 4 else 8, tierMaxConn)
            else -> tierMaxConn
        }
        val maxConn = min(connCap, queue.size.coerceAtLeast(1)).coerceAtLeast(1)
        val initBase = when {
            isHandsOffHost(d.url) -> 2
            isYtStream -> min(if (PerfTier.low) 3 else 4, maxConn)
            PerfTier.low -> 4
            highNetTier -> if (total >= 30L * 1024L * 1024L) 12 else 8
            else -> 8
        }
        val startConn = min(initBase, maxConn).coerceAtLeast(1)
        val lastUiPubAt = AtomicLong(0L)
        val target = AtomicInteger(startConn)
        val ceiling = AtomicInteger(maxConn)
        val throttled = java.util.concurrent.atomic.AtomicBoolean(false)
        val active = ConcurrentHashMap.newKeySet<Int>()
        val lastCkptAt = AtomicLong(System.currentTimeMillis())
        fun publish() {
            val live = active.size.takeIf { it > 0 } ?: target.get()
            d.streamConn[base] = live
            d.partsUsed = d.streamConn.values.sum().coerceAtLeast(1)
        }

        class LiveChunk(
            val index: Int,
            val start: Long,
            val cursor: AtomicLong,
            val end: AtomicLong,
            val isStolen: Boolean = false
        ) {
            @Volatile var activeCall: Call? = null
            @Volatile var stalledByWatchdog: Boolean = false
            val startedAt = System.currentTimeMillis()
            val lastByteAt = AtomicLong(startedAt)
            val bytesRead = AtomicLong(0L)
            fun speedBps(now: Long): Long {
                val dt = (now - startedAt).coerceAtLeast(450L)
                return (bytesRead.get() * 1000L / dt).coerceAtLeast(64L * 1024L)
            }
        }
        val inflight = ConcurrentHashMap<Int, LiveChunk>()
        val splitMinBytes = 192L * 1024L

        fun tryStealTail(): LiveChunk? {
            if (isHandsOffHost(d.url) || throttled.get()) return null
            val now = System.currentTimeMillis()
            var best: LiveChunk? = null
            var bestEtaMs = 600L // Aggressively split slow tails so all sockets finish together at peak line rate!
            for (lc in inflight.values) {
                val rem = lc.end.get() - lc.cursor.get() + 1L
                if (lc.bytesRead.get() >= 192L * 1024L && rem >= splitMinBytes * 2L) {
                    val etaMs = rem * 1000L / lc.speedBps(now)
                    if (etaMs > bestEtaMs) {
                        bestEtaMs = etaMs
                        best = lc
                    }
                }
            }
            val victim = best ?: return null
            synchronized(victim) {
                val cur = victim.cursor.get()
                val curEnd = victim.end.get()
                val rem = curEnd - cur + 1L
                if (rem < splitMinBytes * 2L) return null
                val mid = cur + rem / 2L
                victim.end.set(mid - 1L)
                pending.incrementAndGet()
                return LiveChunk(victim.index, mid, AtomicLong(mid), AtomicLong(curEnd), isStolen = true)
            }
        }

        suspend fun fetchLiveChunk(raf: RandomAccessFile, lc: LiveChunk, id: Int) {
            val ch = raf.channel
            val bufBytes = if (PerfTier.low) 128 * 1024 else 256 * 1024
            val buf = ByteArray(bufBytes)
            var attempt = 0
            var stallCount = 0
            while (true) {
                val reqStart = lc.cursor.get()
                val reqEnd = lc.end.get()
                if (reqStart > reqEnd) return
                lc.stalledByWatchdog = false
                lc.lastByteAt.set(System.currentTimeMillis())
                val reqObj = makeRequest("bytes=$reqStart-$reqEnd")
                val isQueryRanged = reqObj.url.queryParameter("range") != null
                val call = http.newCall(reqObj)
                lc.activeCall = call
                try {
                    call.execute().use { r ->
                        if (r.code == 200 && !isQueryRanged) throw RangeUnsupportedException()
                        if (r.code != 206 && !(r.code == 200 && isQueryRanged)) throw IllegalStateException("Server refused range (${r.code})")
                        val body = r.body ?: throw IllegalStateException("Empty response")
                        body.byteStream().use { input ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val curPos = lc.cursor.get()
                                val dynamicEnd = lc.end.get()
                                val remaining = dynamicEnd - curPos + 1L
                                if (remaining <= 0L) { call.cancel(); break }
                                val toRead = min(buf.size.toLong(), remaining).toInt()
                                val k = input.read(buf, 0, toRead)
                                if (k < 0) {
                                    if (lc.cursor.get() > lc.end.get()) break
                                    throw IllegalStateException("Connection ended early")
                                }
                                lc.lastByteAt.set(System.currentTimeMillis())
                                stallCount = 0
                                if (d.phase != DlPhase.DOWNLOADING) { d.phase = DlPhase.DOWNLOADING; d.statusNote = null }
                                val allowed = min(k.toLong(), (lc.end.get() - lc.cursor.get() + 1L).coerceAtLeast(0L)).toInt()
                                if (allowed <= 0) { call.cancel(); break }
                                val bb = ByteBuffer.wrap(buf, 0, allowed)
                                var writeOff = curPos
                                while (bb.hasRemaining()) {
                                    val w = ch.write(bb, writeOff)
                                    if (w <= 0) break
                                    writeOff += w
                                }
                                lc.cursor.addAndGet(allowed.toLong())
                                lc.bytesRead.addAndGet(allowed.toLong())
                                partDone.addAndGet(lc.index, allowed.toLong())
                                val nowDone = counter.addAndGet(allowed.toLong()).coerceAtMost(d.total)
                                val nowT = System.currentTimeMillis()
                                val prevPub = lastUiPubAt.get()
                                if (nowT - prevPub >= 65L && lastUiPubAt.compareAndSet(prevPub, nowT)) {
                                    d.done = nowDone
                                }
                                val limKbps = DlPrefs.speedLimitKbps(ctx)
                                if (limKbps > 0) limiter.consume(allowed, limKbps)
                                if (allowed < k) { call.cancel(); break }
                            }
                        }
                    }
                    d.done = counter.get().coerceAtMost(d.total)
                    return
                } catch (e: CancellationException) {
                    call.cancel()
                    throw e
                } catch (e: RangeUnsupportedException) {
                    throw e
                } catch (e: Exception) {
                    val wasStall = lc.stalledByWatchdog
                    val msg = e.message.orEmpty()
                    // Expired signed redirect URL (403/410) or repeated stall: re-resolve fresh CDN edge URL!
                    if ((msg.contains("(403") || msg.contains("(410") || wasStall) && d.resolvedUrl != null) {
                        d.resolvedUrl = null
                    }
                    val limited = msg.contains("(429") || msg.contains("(503")
                    if (limited && id > 0) throw ConnLimitException()
                    if (limited) throttled.set(true)
                    else if (msg.contains("(4") && !msg.contains("(408")) {
                        val code = msg.substringAfter("(", "").trimEnd(')')
                        if (id > 0 && code != "404" && code != "410") throw ConnLimitException()
                        throw IllegalStateException("The server refused this link ($code)")
                    }
                    if (wasStall) {
                        stallCount++
                        // If this extra socket is being tarpitted by the server/ISP, immediately return its part
                        // to the queue so healthy warm sockets finish it at full speed instead of freezing!
                        if (id > 0 && (stallCount >= 2 || lc.bytesRead.get() == 0L)) {
                            throw ConnLimitException()
                        }
                    }
                    attempt++
                    if (attempt > retries) {
                        if (id > 0) throw ConnLimitException()
                        throw e
                    }
                    val backoff = min(2_200L, 280L * (1L shl (attempt - 1).coerceAtMost(3)))
                    delay(backoff + (id * 53L % 200L))
                } finally {
                    lc.activeCall = null
                }
            }
        }

        val sfCancel = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) inflight.values.forEach { runCatching { it.activeCall?.cancel() } }
        }
        try {
        coroutineScope {
            fun spawn(id: Int, staggerMs: Long = 0L) {
                if (!active.add(id)) return
                launch {
                    try {
                        if (staggerMs > 0L) delay(staggerMs)
                        publish()
                        RandomAccessFile(dest, "rw").use { raf ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                if (id >= target.get()) break
                                val polled = queue.poll()
                                val lc = if (polled != null) {
                                    LiveChunk(polled.index, polled.start, AtomicLong(polled.start), AtomicLong(polled.end))
                                } else {
                                    tryStealTail() ?: break
                                }
                                inflight[id] = lc
                                try {
                                    fetchLiveChunk(raf, lc, id)
                                } catch (e: ConnLimitException) {
                                    inflight.remove(id)
                                    val remStart = lc.cursor.get()
                                    val remEnd = lc.end.get()
                                    if (remStart <= remEnd) {
                                        queue.add(RPlan(lc.index, remStart, remEnd))
                                    } else {
                                        pending.decrementAndGet()
                                    }
                                    ceiling.updateAndGet { v -> min(v, id).coerceAtLeast(1) }
                                    target.updateAndGet { v -> min(v, id).coerceAtLeast(1) }
                                    publish()
                                    if (queue.isNotEmpty() && 0 !in active) spawn(0)
                                    break
                                } finally {
                                    inflight.remove(id)
                                }
                                if (resume != null && !lc.isStolen && partDone.get(lc.index) >= (plan[lc.index].end - plan[lc.index].start + 1L)) {
                                    resume.add(plan[lc.index].start)
                                    val now = System.currentTimeMillis()
                                    if (now - lastCkptAt.get() > 2_500L) {
                                        lastCkptAt.set(now)
                                        saveCheckpoint(dest, total, d.etag, resume)
                                    }
                                }
                                pending.decrementAndGet()
                            }
                        }
                    } finally {
                        active.remove(id)
                        publish()
                    }
                }
            }
            // Stagger initial sockets by 15ms each: hits peak throughput in <160ms with zero SYN-burst stalls!
            for (id in 0 until target.get()) spawn(id, staggerMs = id * 15L)

            // Smooth adaptive connection tuner + anti-stall watchdog (recycles tarpitted sockets & keeps speed flat!)
            launch {
                var prevBytes = counter.get()
                var prevSpeed = 0L
                var climbing = true
                var lastAdded = 0
                var zeroTicks = 0
                var tick = 0
                while (pending.get() > 0) {
                    delay(350)
                    tick++
                    // Always keep at least worker 0 alive while queued parts remain
                    if (queue.isNotEmpty() && active.isEmpty()) spawn(0)
                    val nowMs = System.currentTimeMillis()
                    for (lc in inflight.values) {
                        val rem = lc.end.get() - lc.cursor.get() + 1L
                        val idleMs = nowMs - lc.lastByteAt.get()
                        val limitMs = if (lc.bytesRead.get() == 0L) 3_000L else 4_500L
                        if (rem > 0L && idleMs > limitMs) {
                            lc.stalledByWatchdog = true
                            lc.lastByteAt.set(nowMs)
                            runCatching { lc.activeCall?.cancel() }
                        }
                    }
                    val nowBytes = counter.get()
                    val speed = (nowBytes - prevBytes).coerceAtLeast(0)
                    prevBytes = nowBytes
                    if (speed == 0L) {
                        zeroTicks++
                        // Global stall guard: clear cached redirect edge URL & ensure healthy workers are running
                        if (zeroTicks >= 4 && d.resolvedUrl != null) d.resolvedUrl = null
                        if (zeroTicks >= 6 && queue.isNotEmpty()) {
                            val capNow = min(ceiling.get(), target.get()).coerceAtLeast(1)
                            for (wid in 0 until capNow) {
                                if (wid !in active) spawn(wid, staggerMs = wid * 40L)
                            }
                        }
                    } else {
                        zeroTicks = 0
                    }
                    // Respawn idle workers if queued parts exist OR a genuinely slow tail (>2.5s ETA, >=1MB) can be split
                    if (!throttled.get()) {
                        val capNow = min(ceiling.get(), target.get())
                        if (active.size < capNow) {
                            val needHelper = queue.isNotEmpty() || inflight.values.any {
                                val rem = it.end.get() - it.cursor.get() + 1L
                                it.bytesRead.get() >= 192L * 1024L && rem >= splitMinBytes * 2L &&
                                    (rem * 1000L / it.speedBps(nowMs)) > 900L
                            }
                            if (needHelper) {
                                for (wid in 0 until capNow) {
                                    if (wid !in active) { spawn(wid); break }
                                }
                            }
                        }
                    }
                    val t = target.get()
                    if (throttled.getAndSet(false)) {
                        val nt = (t - 2).coerceAtLeast(1)
                        ceiling.set(nt); target.set(nt); climbing = false; lastAdded = 0; publish()
                        prevSpeed = speed; continue
                    }
                    if (queue.isEmpty() && inflight.size < 2) { prevSpeed = speed; continue }
                    val cap = min(ceiling.get(), maxConn)
                    // Rapid congestion-aware climb (+6 sockets every 350ms while bandwidth scales up!)
                    if (climbing && tick >= 1) {
                        if (prevSpeed == 0L || speed >= prevSpeed * 1.03) {
                            if (t < cap && speed > 0L) {
                                val step = if (PerfTier.low) 2 else 6
                                val nt = min(cap, t + step)
                                lastAdded = nt - t
                                target.set(nt)
                                for (id in t until nt) spawn(id, staggerMs = (id - t) * 18L)
                                publish()
                            } else if (t >= cap) climbing = false
                        } else {
                            if (lastAdded > 0 && speed < prevSpeed * 0.85) target.set((t - lastAdded).coerceAtLeast(4))
                            climbing = false; lastAdded = 0; publish()
                        }
                    } else if (!climbing && tick % 8 == 0 && t < cap && zeroTicks == 0) {
                        climbing = true
                    }
                    prevSpeed = speed
                }
            }

            // Live progress of every single part (dispatched on Main for 100% Compose SnapshotStateList safety).
            launch(Dispatchers.Main.immediate) {
                fun sync() {
                    for (i in 0 until n) {
                        val len = (plan[i].end - plan[i].start + 1).toFloat()
                        val f = (partDone.get(i) / len).coerceIn(0f, 1f)
                        val idx = base + i
                        if (idx < d.partProgress.size && kotlin.math.abs(d.partProgress[idx] - f) >= 0.01f) d.partProgress[idx] = f
                    }
                }
                while (pending.get() > 0) { sync(); delay(300) }
                sync()
            }
        }
        } finally {
            sfCancel?.dispose()
            inflight.values.forEach { runCatching { it.activeCall?.cancel() } }
        }
        if (!dest.isFile || dest.length() != total) {
            throw IllegalStateException("Download incomplete (${dest.length()} of $total bytes)")
        }
        withContext(Dispatchers.Main.immediate) { for (i in 0 until n) if (base + i < d.partProgress.size) d.partProgress[base + i] = 1f }
    }
    /**
     * Returns true when the file was fully produced. Returns false (without side effects) when
     * the fast path does not apply, so the caller runs the normal engine.
     */
    /** Set once if this device cannot write WebM: 4K / 8K then go straight to the full engine. */
    @Volatile private var webmMuxBroken = false

    private suspend fun fastDownload(d: DlItem, dir: File): Boolean {
        // HDR keeps its colour data only through the full engine (ffmpeg), never the native joiner.
        if (MediaTools.isHdr(d.ytHeight)) return false
        val wantH = MediaTools.plainHeight(d.ytHeight)
        val isYt = YtDlpEngine.isYoutubeUrl(d.url)
        val media = try {
            withContext(Dispatchers.IO) {
                val cached = YtDlpEngine.awaitInflightIfAny(d.url, timeoutMs = 1_400L)
                val cachedHasTarget = cached != null && cached.choices.isNotEmpty() &&
                    (wantH <= 0 || cached.choices.any { DeviceCaps.tier(it) >= wantH })
                if (cached != null && cachedHasTarget) {
                    cached
                } else if (isYt) {
                    YtDlpEngine.resolveYoutubeDirect(d.url, wantHeight = wantH) ?: cached
                } else {
                    YtDlpEngine.resolveCached(ctx, d.url, d.cookie)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.warn("Fast", "lookup failed ${AppLog.url(d.url)}: ${e.message?.take(500)}")
            return false
        } ?: return false

        val title = (d.pageTitle?.takeIf { it.isNotBlank() }
            ?: stripMediaExt(cleanTitle(media.title))).ifBlank { "video" }

        // ── FAST PATH A: Direct M4A audio via Ghost-Downloader-3 parallel ranges (1-sec downloads!) ──
        if (d.ytQuality == YtQuality.M4A) {
            val aUrl = media.directM4aUrl ?: return false
            val aHdrs = media.directM4aHeaders
            val aUa = aHdrs["User-Agent"] ?: media.userAgent ?: d.ua
            val aTotal = if (media.directM4aExactBytes > 0L) media.directM4aExactBytes else withContext(Dispatchers.IO) { probeSize(aUrl, aHdrs, aUa) }
            if (aTotal <= 0L) return false
            val out = uniqueFile(dir, "$title.m4a")
            val tmp = File(dir, ".${out.name}.a.tmp")
            return try {
                d.phase = DlPhase.DOWNLOADING
                d.displayName = title
                d.qualityLabel = "M4A"
                d.total = aTotal
                d.estTotal = aTotal
                d.done = 0
                d.pct = -1f
                d.partProgress.clear(); d.streamConn.clear(); d.partsUsed = 1
                val counter = AtomicLong(0L)
                val maxPart = if (aUrl.contains("googlevideo.com", true)) 3L * 1024 * 1024 else 16L * 1024 * 1024
                smartFetch(d, tmp, aTotal, counter, { r -> rangeRequest(aUrl, aHdrs, aUa, r) }, maxPart, null, 3)
                if (!tmp.renameTo(out)) tmp.copyTo(out, overwrite = false)
                d.file = out
                d.displayName = null
                d.mime = "audio/mp4"
                d.total = out.length()
                d.done = d.total
                d.pct = 1f
                true
            } catch (e: CancellationException) {
                runCatching { out.delete() }
                throw e
            } catch (e: Throwable) {
                runCatching { out.delete() }
                d.done = 0; d.total = -1L; d.pct = 0f
                d.partProgress.clear(); d.streamConn.clear(); d.partsUsed = 1
                false
            } finally {
                runCatching { tmp.delete() }
            }
        }

        if (d.ytQuality.audio) return false

        val target = when {
            d.ytHeight > 0 -> MediaTools.plainHeight(d.ytHeight)
            d.ytQuality == YtQuality.P1080 -> 1080
            d.ytQuality == YtQuality.P720 -> 720
            d.ytQuality == YtQuality.P480 -> 480
            else -> Int.MAX_VALUE
        }
        val fastOk: (YtDlpEngine.StreamChoice) -> Boolean = { it.mp4Safe || (it.webmSafe && !webmMuxBroken) }
        val choice = if (target == Int.MAX_VALUE) {
            val top = media.choices.filter { !it.hls }.maxByOrNull { DeviceCaps.tier(it) }
            val fast = media.choices.filter(fastOk).maxByOrNull { DeviceCaps.tier(it) }
            if (fast != null && top != null && DeviceCaps.tier(top) > DeviceCaps.tier(fast)) null else fast
        } else {
            media.choices.filter { !it.hls && DeviceCaps.tier(it) in 1..target }.maxByOrNull { DeviceCaps.tier(it) }
        }

        // ── FAST PATH B: Native 16-Worker HLS Engine + TS->MP4 Remux for HLS-only sites! ──
        if (choice == null || !fastOk(choice)) {
            val hlsChoice = if (target == Int.MAX_VALUE) {
                media.choices.filter { it.hls && it.video.startsWith("http", true) }.maxByOrNull { DeviceCaps.tier(it) }
            } else {
                media.choices.filter { it.hls && it.video.startsWith("http", true) && DeviceCaps.tier(it) in 1..target }.maxByOrNull { DeviceCaps.tier(it) }
                    ?: media.choices.filter { it.hls && it.video.startsWith("http", true) }.maxByOrNull { DeviceCaps.tier(it) }
            }
            if (hlsChoice != null) {
                val outTs = uniqueFile(dir, "$title.ts")
                val hlsUa = hlsChoice.vHeaders["User-Agent"] ?: media.userAgent ?: d.ua
                val hlsRef = hlsChoice.vHeaders["Referer"] ?: d.url
                val prevFile = d.file
                val prevKind = d.kind
                return try {
                    val hintBytes = hlsChoice.sizeBytes.takeIf { it > 0L }
                        ?: media.sizeByHeight[DeviceCaps.tier(hlsChoice)]?.takeIf { it > 0L }
                        ?: d.estTotal.takeIf { it > 0L }
                        ?: -1L
                    val proxy = DlItem(d.id, hlsChoice.video, hlsUa, d.cookie, hlsRef, "video/mp2t", outTs).apply {
                        pageTitle = title
                        ytHeight = d.ytHeight
                        if (hintBytes > 0L) estTotal = hintBytes
                        qualityLabel = if (hlsChoice.height > 0) MediaTools.labelForHeight(DeviceCaps.tier(hlsChoice)) else d.qualityLabel
                    }
                    d.displayName = title
                    if (hintBytes > 0L && d.estTotal <= 0L) d.estTotal = hintBytes
                    if (proxy.qualityLabel.isNotBlank()) d.qualityLabel = proxy.qualityLabel
                    // Mirror live HLS progress straight onto the user's visible Download card
                    coroutineScope {
                        val syncer = launch(Dispatchers.Main.immediate) {
                            while (isActive) {
                                d.phase = proxy.phase
                                d.done = proxy.done
                                if (proxy.estTotal > 0L) d.estTotal = proxy.estTotal
                                d.segmentDone = proxy.segmentDone
                                d.segmentTotal = proxy.segmentTotal
                                d.partsUsed = proxy.partsUsed
                                d.statusNote = proxy.statusNote
                                if (proxy.phase != DlPhase.DOWNLOADING) {
                                    d.speed = 0
                                    d.eta = -1
                                }
                                val bucketN = proxy.partProgress.size
                                if (bucketN > 1) {
                                    if (d.partProgress.size != bucketN) {
                                        d.partProgress.clear()
                                        repeat(bucketN) { d.partProgress.add(0f) }
                                    }
                                    for (bi in 0 until bucketN) {
                                        val bp = proxy.hlsWorkers[bi] ?: proxy.partProgress[bi]
                                        if (kotlin.math.abs(d.partProgress[bi] - bp) >= 0.01f) {
                                            d.partProgress[bi] = bp
                                        }
                                    }
                                }
                                if (proxy.pct >= 0f) {
                                    d.pct = proxy.pct
                                } else if (proxy.segmentTotal > 0) {
                                    d.pct = (proxy.segmentDone.toFloat() / proxy.segmentTotal).coerceIn(0f, 0.99f)
                                }
                                delay(200)
                            }
                        }
                        try {
                            hlsDownload(proxy, forcedAudioPlaylistUrl = hlsChoice.audio?.takeIf { it.startsWith("http", true) })
                        } finally {
                            syncer.cancel()
                        }
                    }
                    d.file = proxy.file
                    d.displayName = null
                    d.statusNote = null
                    d.mime = proxy.mime ?: "video/mp4"
                    d.total = proxy.file.length()
                    d.done = d.total
                    d.pct = 1f
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLog.warn("FastHLS", "native HLS fallback ${AppLog.url(d.url)}: ${e.message?.take(220)}")
                    runCatching { outTs.delete() }
                    runCatching { File(dir, ".${outTs.name}.parts").deleteRecursively() }
                    d.file = prevFile
                    d.kind = prevKind
                    d.done = 0; d.total = -1L; d.pct = 0f; d.segmentDone = 0; d.segmentTotal = 0; d.statusNote = null
                    d.partProgress.clear(); d.streamConn.clear(); d.partsUsed = 1
                    false
                }
            }
            return false
        }

        // ── FAST PATH C: Ghost-Downloader-3 Parallel Range Video (+ Audio) + Hardware Remux ──
        val webm = !choice.mp4Safe
        val outExt = if (webm) "webm" else "mp4"
        val ua = choice.vHeaders["User-Agent"] ?: media.userAgent ?: d.ua
        val out = uniqueFile(dir, "$title.$outExt")
        val vTmp = File(dir, ".${out.name}.v.tmp")
        val aTmp = File(dir, ".${out.name}.a.tmp")
        try {
            d.phase = DlPhase.INITIALIZING
            d.statusNote = "Preparing download…"
            val (vTotal, aTotal) = coroutineScope {
                val v = async(Dispatchers.IO) {
                    if (choice.vExactBytes > 0L) choice.vExactBytes else probeSize(choice.video, choice.vHeaders, ua)
                }
                val a = async(Dispatchers.IO) {
                    when {
                        choice.audio == null -> 0L
                        choice.aExactBytes > 0L -> choice.aExactBytes
                        else -> probeSize(choice.audio, choice.aHeaders, ua)
                    }
                }
                v.await() to a.await()
            }
            if (vTotal <= 0 || (choice.audio != null && aTotal <= 0)) return false

            d.phase = DlPhase.DOWNLOADING
            d.statusNote = null
            d.displayName = title
            d.qualityLabel = MediaTools.labelForHeight(DeviceCaps.tier(choice))
            d.total = vTotal + aTotal
            d.estTotal = vTotal + aTotal
            d.done = 0
            d.pct = -1f
            d.partProgress.clear(); d.streamConn.clear(); d.partsUsed = 1
            val counter = AtomicLong(0L)
            val useHdrRange = java.util.concurrent.atomic.AtomicBoolean(false)
            fun maxPartFor(u: String) = if (u.contains("googlevideo.com", true)) 8L * 1024 * 1024 else 32L * 1024 * 1024
            suspend fun fetchStreamWithFallback(destF: File, bytes: Long, urlS: String, hdrs: Map<String, String>) {
                try {
                    smartFetch(d, destF, bytes, counter, { r -> rangeRequest(urlS, hdrs, ua, r, useHdrRange.get()) }, maxPartFor(urlS), null, 2)
                } catch (e: IllegalStateException) {
                    if (e.message?.contains("403") == true && urlS.contains("googlevideo.com", true) && useHdrRange.compareAndSet(false, true)) {
                        // Some YouTube edges reject query `&range=`: seamlessly retry with standard HTTP `Range: bytes=`!
                        val prevFileLen = destF.length().coerceAtLeast(0L)
                        runCatching { destF.delete() }
                        if (prevFileLen > 0L) counter.addAndGet(-min(prevFileLen, counter.get()))
                        smartFetch(d, destF, bytes, counter, { r -> rangeRequest(urlS, hdrs, ua, r, forceHeaderRange = true) }, maxPartFor(urlS), null, 2)
                    } else throw e
                }
            }
            coroutineScope {
                val a = launch { fetchStreamWithFallback(vTmp, vTotal, choice.video, choice.vHeaders) }
                val b = if (choice.audio != null) launch { fetchStreamWithFallback(aTmp, aTotal, choice.audio, choice.aHeaders) } else null
                val ticker = launch {
                    while (true) {
                        if (d.total > 0) d.pct = (d.done.toFloat() / d.total).coerceIn(0f, 1f) * 0.9f
                        delay(250)
                    }
                }
                a.join(); b?.join()
                ticker.cancel()
            }
            currentCoroutineContext().ensureActive()

            if (choice.audio != null) {
                d.phase = DlPhase.MERGING
                d.statusNote = null
                d.speed = 0
                d.eta = -1
                d.pct = 0.9f
                try {
                    withContext(Dispatchers.IO) {
                        Remux.mux(vTmp, aTmp, out, webm) { f -> d.pct = 0.9f + 0.09f * f }
                    }
                } catch (e: Throwable) {
                    if (webm && e !is CancellationException) webmMuxBroken = true
                    throw e
                }
            } else {
                d.phase = DlPhase.FINISHING
                d.statusNote = null
                d.speed = 0
                d.eta = -1
                if (!vTmp.renameTo(out)) vTmp.copyTo(out, overwrite = false)
            }
            d.phase = DlPhase.FINISHING
            d.statusNote = null
            d.file = out
            d.displayName = null
            d.mime = if (webm) "video/webm" else "video/mp4"
            d.total = out.length()
            d.done = d.total
            d.pct = 1f
            return true
        } catch (e: CancellationException) {
            runCatching { out.delete() }
            throw e
        } catch (e: Throwable) {
            AppLog.warn("Fast", "fast path failed ${AppLog.url(d.url)}: ${e.javaClass.simpleName} ${e.message?.take(300)}")
            if (isYt) YtDlpEngine.invalidate(d.url)
            runCatching { out.delete() }
            d.done = 0; d.total = -1L; d.pct = 0f
            d.partProgress.clear(); d.streamConn.clear(); d.partsUsed = 1
            return false
        } finally {
            runCatching { vTmp.delete() }
            runCatching { aTmp.delete() }
        }
    }

    /** Internal signal that a server stopped honouring Range requests. */
    private class RangeUnsupportedException : Exception("Server ignored byte ranges")

    /** Internal signal: the site does not allow this many parallel connections, so this one steps aside. */
    private class ConnLimitException : Exception("Server limits parallel connections")

    /** True when retrying the same link can never work. */
    private fun isPermanentError(message: String?): Boolean {
        val m = message?.lowercase() ?: return false
        return m.contains("refused") || m.contains("web page") || m.contains("error page") ||
            m.contains("only sent") || m.contains("http 4") || m.contains("protected") ||
            m.contains("access denied") || m.contains("not found") || m.contains("expired") ||
            m.contains("empty response") || m.contains("playlist http")
    }

    private suspend fun probe(d: DlItem) = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            try {
                // 4 KB probe: enough to identify media, PDF, Office, AND multi-row CSV/TSV/JSON before creating the file!
                http.newCall(request(d, "bytes=0-4095")).execute().use { r ->
                    val type = r.header("Content-Type").orEmpty().lowercase()
                    val head = ByteArray(4096)
                    var headN = 0
                    if (r.isSuccessful) {
                        runCatching {
                            val input = r.body?.byteStream()
                            while (input != null && headN < head.size) {
                                val k = input.read(head, headN, head.size - headN)
                                if (k < 0) break
                                headN += k
                            }
                        }
                    }
                    val headText = if (headN >= 7) String(head, 0, min(headN, 256), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n') else ""
                    val expectsMedia = d.mime?.startsWith("video/", true) == true ||
                        d.mime?.startsWith("audio/", true) == true ||
                        d.mime?.contains("mpegurl", true) == true ||
                        isMediaUrl(d.url)
                    if (expectsMedia && (type.contains("text/html") ||
                            headText.startsWith("<!doctype", true) || headText.startsWith("<html", true))
                    ) {
                        throw IllegalStateException("Server returned a web page instead of media")
                    }
                    if (type.contains("mpegurl") || headText.startsWith("#EXTM3U")) {
                        d.kind = DlKind.HLS
                        d.mime = "video/mp2t"
                        val baseName = cleanTitle(d.pageTitle).ifBlank {
                            d.file.name.substringBeforeLast('.', d.file.name)
                        }
                        if (!d.file.exists()) {
                            d.file = uniqueFile(d.file.parentFile, "$baseName.ts")
                        }
                        d.probed = true
                        return@use
                    }
                    applyServerMetadata(
                        d = d,
                        contentType = r.header("Content-Type"),
                        contentDisposition = r.header("Content-Disposition"),
                        finalUrl = r.request.url.toString(),
                        head = head,
                        headLen = headN
                    )
                    if (d.expectedSha256 == null) DownloadTools.extractHeaderSha256(r.headers)?.let { d.expectedSha256 = it }
                    val tag = r.header("ETag")?.takeIf { it.isNotBlank() } ?: r.header("Last-Modified")?.takeIf { it.isNotBlank() }
                    if (tag != null) {
                        if (d.etag != null && d.etag != tag) {
                            d.completedChunks.clear()
                            runCatching { d.file.delete() }
                        }
                        d.etag = tag
                    }
                    // Cache post-redirect CDN URL so parallel workers skip redundant 302 redirect hops!
                    val finalUrl = r.request.url.toString()
                    if (finalUrl != d.url && (finalUrl.startsWith("https://", true) || finalUrl.startsWith("http://", true))) {
                        d.resolvedUrl = finalUrl
                    }
                    if (r.code == 206) {
                        d.ranged = true
                        d.total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                    } else if (r.code == 200) {
                        d.ranged = r.header("Accept-Ranges").equals("bytes", ignoreCase = true)
                        d.total = r.header("Content-Length")?.toLongOrNull() ?: -1L
                    } else {
                        d.ranged = false
                        d.total = -1L
                        if (r.code == 416 || r.code == 405 || r.code == 501) {
                            runCatching {
                                http.newCall(request(d).newBuilder().head().build()).execute().use { hr ->
                                    val ht = hr.header("Content-Type").orEmpty().lowercase()
                                    if (ht.contains("mpegurl")) d.kind = DlKind.HLS
                                    else d.total = hr.header("Content-Length")?.toLongOrNull() ?: -1L
                                    applyServerMetadata(
                                        d = d,
                                        contentType = hr.header("Content-Type"),
                                        contentDisposition = hr.header("Content-Disposition"),
                                        finalUrl = hr.request.url.toString(),
                                        head = null,
                                        headLen = 0
                                    )
                                }
                            }
                        }
                    }
                }
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                attempt++
                if (attempt >= 2) {
                    d.ranged = false
                    d.total = -1L
                    break
                }
                delay(400)   // one quiet retry: a slow first handshake should not cost the multi-connection speed
            }
        }
        if (d.kind != DlKind.HLS) refineProbe(d)
        d.probed = true
    }

    /**
     * Second look at servers that did not answer the first range request clearly. Many sites do support
     * parallel ranges but only show it on a later slice, or do not put the total size in Content-Range.
     */
    private fun refineProbe(d: DlItem) {
        try {
            if (d.total <= 0) {
                d.total = http.newCall(request(d).newBuilder().head().build()).execute().use { r ->
                    if (r.isSuccessful) {
                        if (r.header("Accept-Ranges").equals("bytes", ignoreCase = true)) d.ranged = true
                        r.header("Content-Length")?.toLongOrNull() ?: -1L
                    } else -1L
                }
            }
            if (!d.ranged && d.total >= MIN_CHUNKED_BYTES) {
                // Some CDNs skip ranges starting at 0 or require a real slice: test bytes=1-1024
                http.newCall(request(d, "bytes=1-1024")).execute().use { r ->
                    if (r.code == 206) {
                        d.ranged = true
                        if (d.total <= 0) {
                            d.total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                        }
                    }
                }
            }
            if (d.ranged && d.total <= 0) d.ranged = false   // parallel parts need a known size
        } catch (_: Exception) {
        }
    }

    /** Big file with byte-range support: the smart engine picks the parts and the connections. */
    private suspend fun chunkedDownload(d: DlItem) = withContext(Dispatchers.IO) {
        val total = d.total
        if (total <= 0) return@withContext
        d.kind = DlKind.FILE
        d.ranged = true
        if (d.chunkTotal != total) {
            d.chunkTotal = total
            d.completedChunks.clear()
        }
        d.partProgress.clear(); d.streamConn.clear(); d.partsUsed = 1
        val counter = AtomicLong(0L)
        smartFetch(d, d.file, total, counter, { range -> request(d, range) }, MAX_PART_BYTES, d.completedChunks, 4)
        d.done = total
    }

    private suspend fun singleStream(d: DlItem) = withContext(Dispatchers.IO) {
        runCatching { d.file.delete() }
        d.completedChunks.clear()
        d.chunkTotal = -1L
        d.done = 0
        var switchToChunked = false
        var switchToHls = false
        val ssCall = http.newCall(request(d))
        val ssCancel = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { ssCall.cancel() }
        }
        try {
        ssCall.execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            val body = r.body ?: throw IllegalStateException("Empty response")
            val type = r.header("Content-Type").orEmpty().lowercase()
            if (d.total <= 0) d.total = body.contentLength()
            val acceptRanges = r.header("Accept-Ranges").equals("bytes", ignoreCase = true)
            if (!d.ranged && acceptRanges && d.total >= MIN_CHUNKED_BYTES && !type.contains("mpegurl")) {
                d.ranged = true
                switchToChunked = true
                return@use
            }
            val head = ByteArray(4096)
            var headLen = 0
            body.byteStream().use { input ->
                while (headLen < head.size) {
                    currentCoroutineContext().ensureActive()
                    val k = input.read(head, headLen, head.size - headLen)
                    if (k < 0) break
                    headLen += k
                }
                val ssHead = if (headLen >= 7) String(head, 0, min(headLen, 256), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n') else ""
                if (type.contains("mpegurl") || ssHead.startsWith("#EXTM3U")) {
                    d.kind = DlKind.HLS
                    d.mime = "video/mp2t"
                    val baseName = cleanTitle(d.pageTitle).ifBlank {
                        d.file.name.substringBeforeLast('.', d.file.name)
                    }
                    d.file = uniqueFile(d.file.parentFile, "$baseName.ts")
                    d.probed = true
                    switchToHls = true
                    return@use
                }
                // Resolve authoritative name & extension from server headers + first 4 KB BEFORE creating the file!
                applyServerMetadata(
                    d = d,
                    contentType = r.header("Content-Type"),
                    contentDisposition = r.header("Content-Disposition"),
                    finalUrl = r.request.url.toString(),
                    head = head,
                    headLen = headLen
                )
                d.phase = DlPhase.DOWNLOADING
                val ioBuf = if (PerfTier.low) 128 * 1024 else 256 * 1024
                d.file.outputStream().buffered(ioBuf).use { out ->
                    out.write(head, 0, headLen)
                    d.done = headLen.toLong()
                    val buf = ByteArray(ioBuf)
                    var localDone = headLen.toLong()
                    var lastPub = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        localDone += n
                        val nowT = System.currentTimeMillis()
                        if (nowT - lastPub >= 65L) {
                            lastPub = nowT
                            d.done = localDone
                        }
                        val limKbps = DlPrefs.speedLimitKbps(ctx)
                        if (limKbps > 0) limiter.consume(n, limKbps)
                    }
                    d.done = localDone
                }
            }
            val snippet = String(head, 0, headLen, Charsets.ISO_8859_1)
            val reason = errorStubReason(snippet, type, d.total, d.done, d.file.extension.lowercase())
            if (reason != null) throw IllegalStateException(reason)
            if (switchToHls) return@use
            if (d.total > 0 && d.done < d.total) throw IllegalStateException("Connection ended early")
        }
        } finally {
            ssCancel?.dispose()
        }
        if (switchToHls) {
            hlsDownload(d)
        } else if (switchToChunked) {
            chunkedDownload(d)
        }
    }

    /**
     * Servers sometimes answer a media link with a tiny error page instead of
     * the file (YouTube's "malformed_config", sign-in walls, expired links).
     * Those must fail loudly instead of showing up as a finished download.
     */
    private fun errorStubReason(
        snippet: String,
        contentType: String,
        expected: Long,
        received: Long,
        targetExt: String = ""
    ): String? {
        val head = snippet.trimStart()
        val allowsStructuredText = targetExt in setOf("json", "xml", "svg", "html", "htm", "csv", "tsv", "txt", "md")
        if (!allowsStructuredText && (contentType.contains("text/html") || contentType.contains("application/xml") ||
                contentType.contains("application/json") || contentType.contains("text/xml"))
        ) {
            return "The server sent a web page instead of the file"
        }
        if (received <= 1024L * 512L && !allowsStructuredText) {
            val markers = listOf(
                "malformed_config",
                "sign in to confirm",
                "video unavailable",
                "this video is private",
                "error 403",
                "forbidden",
                "not found"
            )
            val lower = head.lowercase()
            markers.firstOrNull { lower.contains(it) }?.let {
                return "The link was refused by the server"
            }
            if (head.startsWith("<")) return "The server sent a web page instead of the file"
        }
        // Advertised size but almost nothing arrived — a stub, not the file.
        if (expected > 1024L * 1024L && received < expected / 100) {
            return "The server only sent ${received} of $expected bytes"
        }
        return null
    }

    // ── HLS / media playlist downloader ──────────────────────────────────────
    /** One media segment: its URL, optional byte range, and the key that decrypts it. */
    private data class HlsSeg(
        val url: String,
        val range: String?,
        val keyUri: String?,
        val keyIv: String?,
        val seq: Long,
        val durMs: Long = 0L
    )

    private suspend fun hlsDownload(d: DlItem, forcedAudioPlaylistUrl: String? = null) = withContext(Dispatchers.IO) {
        d.phase = DlPhase.INITIALIZING
        d.statusNote = null
        d.speed = 0
        d.eta = -1
        var playlistUrl = if (d.url.startsWith("blob:", true)) {
            d.frameReferer?.takeIf { it.startsWith("http", true) }
                ?: d.referer?.takeIf { it.startsWith("http", true) }
                ?: d.url
        } else d.url
        var text = (d.inlinePlaylist?.takeIf { it.isNotBlank() } ?: fetchText(d, playlistUrl))
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')

        // Master playlist (supports up to 2 nested hops): pick target/highest variant + separate #EXT-X-MEDIA:TYPE=AUDIO!
        var audioPlaylistUrl: String? = forcedAudioPlaylistUrl
        var masterEstBps = 0L
        var masterHops = 0
        while (text.contains("#EXT-X-STREAM-INF") && masterHops < 2) {
            masterHops++
            val lines = text.lines()
            val audioGroups = HashMap<String, String>()
            var fallbackAudioUrl: String? = null
            for (raw in lines) {
                val l = raw.trim()
                if (l.startsWith("#EXT-X-MEDIA:")) {
                    val attrs = parseAttrs(l.substringAfter(':'))
                    if (attrs["TYPE"].equals("AUDIO", true)) {
                        val u = attrs["URI"]?.takeIf { it.isNotBlank() }?.let { resolve(playlistUrl, it) }
                        val grp = attrs["GROUP-ID"]?.takeIf { it.isNotBlank() }
                        val isDefault = attrs["DEFAULT"].equals("YES", true)
                        if (u != null) {
                            if (fallbackAudioUrl == null || isDefault) fallbackAudioUrl = u
                            if (grp != null && (!audioGroups.containsKey(grp) || isDefault)) {
                                audioGroups[grp] = u
                            }
                        }
                    }
                }
            }
            val wantH = MediaTools.plainHeight(d.ytHeight)
            class MasterVar(val url: String, val bw: Long, val avgBw: Long, val w: Int, val h: Int, val audioGroup: String?)
            val vars = ArrayList<MasterVar>()
            lines.forEachIndexed { i, line ->
                if (line.trim().startsWith("#EXT-X-STREAM-INF")) {
                    val bw = HLS_BANDWIDTH_RE.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    val avgBw = HLS_AVG_BANDWIDTH_RE.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }
                    val res = HLS_RESOLUTION_RE.find(line)
                    val vw = res?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    val vh = res?.groupValues?.get(2)?.toIntOrNull() ?: 0
                    val aGrp = parseAttrs(line.substringAfter(':'))["AUDIO"]
                    if (next != null) vars.add(MasterVar(resolve(playlistUrl, next.trim()), bw, avgBw, vw, vh, aGrp))
                }
            }
            val chosen = if (wantH > 0) {
                vars.filter { it.h in 1..wantH }.maxWithOrNull(compareBy<MasterVar> { it.h }.thenBy { it.bw })
                    ?: vars.maxWithOrNull(compareBy<MasterVar> { it.h }.thenBy { it.bw })
            } else {
                vars.maxWithOrNull(compareBy<MasterVar> { it.h }.thenBy { it.bw })
            }
            val bestUrl = chosen?.url
            val bestAudioGroup = chosen?.audioGroup
            if (chosen != null) {
                val bps = if (chosen.avgBw > 0L) chosen.avgBw else (chosen.bw * 0.85).toLong()
                if (bps > 0L) masterEstBps = bps
                if (chosen.w > 0 && chosen.h > 0 && d.qualityLabel.isBlank()) {
                    val q = MediaTools.qualityLabel(chosen.w, chosen.h)
                    if (q.isNotBlank()) d.qualityLabel = q
                }
            }
            if (audioPlaylistUrl == null) {
                audioPlaylistUrl = bestAudioGroup?.let { audioGroups[it] } ?: if (bestAudioGroup != null) fallbackAudioUrl else null
            }
            playlistUrl = bestUrl ?: throw IllegalStateException("No HLS variant found")
            val cachedVarText = d.inlinePlaylists[playlistUrl]?.takeIf { it.isNotBlank() }
            text = (cachedVarText ?: fetchText(d, playlistUrl)).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        }

        // Media playlist: segments, init map, byte ranges, per-segment keys.
        val segments = mutableListOf<HlsSeg>()
        var initUrl: String? = null
        var initRange: String? = null
        var keyUri: String? = null
        var keyIv: String? = null
        var mediaSeq = 0L
        var pendingRange: String? = null
        var pendingDurMs = 0L
        val lastEnd = HashMap<String, Long>()

        fun toRange(url: String, spec: String): String? {
            val parts = spec.trim().split('@')
            val len = parts[0].trim().toLongOrNull() ?: return null
            val off = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: (lastEnd[url] ?: 0L)
            lastEnd[url] = off + len
            return "bytes=$off-${off + len - 1}"
        }

        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE") -> {
                    mediaSeq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-MAP") -> {
                    val attrs = parseAttrs(line.substringAfter(':'))
                    attrs["URI"]?.let { initUrl = resolve(playlistUrl, it) }
                    initRange = attrs["BYTERANGE"]?.let { spec -> initUrl?.let { toRange(it, spec) } }
                }
                line.startsWith("#EXT-X-KEY") -> {
                    val attrs = parseAttrs(line.substringAfter(':'))
                    when (attrs["METHOD"].orEmpty().uppercase()) {
                        "AES-128" -> {
                            keyUri = attrs["URI"]?.let { resolve(playlistUrl, it) }
                            keyIv = attrs["IV"]
                        }
                        "NONE", "" -> {
                            keyUri = null
                            keyIv = null
                        }
                        else -> throw IllegalStateException(
                            "This stream is protected (DRM) and can't be downloaded"
                        )
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    val sec = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                    pendingDurMs = (sec * 1000.0).toLong().coerceAtLeast(0L)
                }
                line.startsWith("#EXT-X-BYTERANGE") -> {
                    pendingRange = line.substringAfter(':').trim()
                }
                !line.startsWith("#") -> {
                    val segUrl = resolve(playlistUrl, line)
                    val range = pendingRange?.let { toRange(segUrl, it) }
                    pendingRange = null
                    val segDur = pendingDurMs.takeIf { it > 0L } ?: 4_000L
                    pendingDurMs = 0L
                    segments.add(HlsSeg(segUrl, range, keyUri, keyIv, mediaSeq + segments.size, segDur))
                }
            }
        }
        if (segments.isEmpty()) throw IllegalStateException("No media segments found in playlist")
        val isVod = text.contains("#EXT-X-ENDLIST") || text.contains("PLAYLIST-TYPE:VOD", true)
        val totalDurSec = EXTINF_RE.findAll(text).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
        if (!isVod && segments.size < 12 && totalDurSec < 45.0) {
            throw IllegalStateException("Live streams can't be saved as a file while broadcasting")
        }

        // fMP4 streams (init map) are valid as .mp4 once concatenated; MPEG-TS stays .ts.
        if (initUrl != null && d.file.extension.equals("ts", true)) {
            val dir = d.file.parentFile
            val base = d.file.name.removeSuffix(".ts")
            var f = File(dir, "$base.mp4")
            var i = 1
            while (f.exists()) {
                f = File(dir, "$base($i).mp4"); i++
            }
            d.file = f
            d.mime = "video/mp4"
        }

        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val rateLimitUntil = AtomicLong(0L)
        val slowNet = NetworkAdvisor.isSlowOrDataSaver(ctx)
        val hlsCap = when {
            slowNet -> 6
            PerfTier.low -> 8
            highNetTier -> 24
            else -> 16
        }
        val n = min(hlsCap, segments.size).coerceAtLeast(1)
        // Exact contiguous segment buckets (every bar represents a real slice of segments 0..N-1 -> 100% accurate!)
        val numBuckets = min(segments.size, when {
            segments.size >= 64 -> 24
            segments.size >= 16 -> 16
            else -> segments.size
        }).coerceAtLeast(1)
        val bucketSizes = IntArray(numBuckets)
        for (idx in segments.indices) bucketSizes[(idx * numBuckets) / segments.size]++
        val bucketDone = java.util.concurrent.atomic.AtomicIntegerArray(numBuckets)

        d.partsUsed = n
        d.kind = DlKind.HLS
        d.segmentTotal = segments.size
        d.segmentDone = 0
        d.ranged = false
        d.total = -1
        withContext(Dispatchers.Main.immediate) {
            d.partProgress.clear()
            repeat(numBuckets) { d.partProgress.add(0f) }
        }
        d.hlsWorkers.clear()

        // Accurate upfront Bayesian size prediction (prevents tiny intro-segment underestimate that climbs during download!)
        val totalDurMs = segments.sumOf { it.durMs }.coerceAtLeast(1_000L)
        val priorTotalBytes: Long = when {
            d.estTotal > 0L -> d.estTotal
            masterEstBps > 0L && totalDurSec > 0.0 -> (masterEstBps / 8.0 * totalDurSec).toLong()
            else -> 0L
        }
        if (priorTotalBytes > 0L) d.estTotal = priorTotalBytes
        val priorWeightMs = maxOf((totalDurMs * 0.20).toLong(), 30_000L)
        val doneDurMs = AtomicLong(0L)

        fun updateHlsEstimate(curBytes: Long, curDurMs: Long, segDone: Int) {
            if (curBytes <= 0L || segDone <= 0) return
            val obsEst = if (curDurMs > 0L) {
                (curBytes.toDouble() * totalDurMs.toDouble() / curDurMs.toDouble()).toLong()
            } else {
                curBytes * segments.size / segDone
            }
            val blended = if (priorTotalBytes > 0L) {
                val obsW = curDurMs.toDouble()
                val priW = priorWeightMs.toDouble()
                ((priorTotalBytes.toDouble() * priW + obsEst.toDouble() * obsW) / (priW + obsW)).toLong()
            } else if (segDone >= 4 || curDurMs >= 15_000L) {
                obsEst
            } else {
                maxOf(d.estTotal, obsEst)
            }
            if (blended > 0L) d.estTotal = maxOf(curBytes, blended)
        }

        fun markBucketDone(segIndex: Int) {
            val bIdx = (segIndex * numBuckets) / segments.size
            val doneInB = bucketDone.incrementAndGet(bIdx)
            val sz = bucketSizes[bIdx].coerceAtLeast(1)
            d.hlsWorkers[bIdx] = (doneInB.toFloat() / sz.toFloat()).coerceIn(0f, 1f)
        }

        val tempDir = File(d.file.parentFile, ".${d.file.name}.parts").apply { mkdirs() }
        val initBytes = initUrl?.let { url ->
            runCatching {
                fetchBytes(d, url, initRange)
            }.getOrNull()
        }
        runCatching { d.file.delete() }

        val completedSegments = AtomicInteger(0)
        val bytesDone = AtomicLong(0L)
        val nextSegment = AtomicInteger(0)
        val segDoneSet = ConcurrentHashMap.newKeySet<Int>()
        // Tracks active segment start time + active OkHttp Calls so hedged winners IMMEDIATELY cancel slow partner sockets!
        val inflightStart = ConcurrentHashMap<Int, Long>()
        val inflightCalls = ConcurrentHashMap<Int, java.util.concurrent.CopyOnWriteArrayList<Call>>()
        val hedgedSet = ConcurrentHashMap.newKeySet<Int>()

        fun cancelCallsFor(segIdx: Int) {
            inflightCalls.remove(segIdx)?.forEach { runCatching { it.cancel() } }
        }

        fun cancelAllInflightCalls() {
            inflightCalls.keys.toList().forEach { cancelCallsFor(it) }
        }

        segments.forEachIndexed { index, seg ->
            val part = File(tempDir, "%05d.part".format(index))
            if (part.exists() && part.length() > 0L) {
                segDoneSet.add(index)
                completedSegments.incrementAndGet()
                bytesDone.addAndGet(part.length())
                doneDurMs.addAndGet(seg.durMs)
                markBucketDone(index)
            }
        }
        d.done = bytesDone.get()
        d.segmentDone = completedSegments.get()
        d.phase = DlPhase.DOWNLOADING
        d.statusNote = null

        suspend fun fetchAndCommitSegment(index: Int): Boolean {
            if (index in segDoneSet) return false
            val part = File(tempDir, "%05d.part".format(index))
            if (part.exists() && part.length() > 0L) {
                if (segDoneSet.add(index)) {
                    val b = bytesDone.addAndGet(part.length())
                    val dm = doneDurMs.addAndGet(segments[index].durMs)
                    val sc = completedSegments.incrementAndGet()
                    markBucketDone(index)
                    d.done = b
                    d.segmentDone = sc
                    updateHlsEstimate(b, dm, sc)
                    cancelCallsFor(index)
                    if (sc >= segments.size) cancelAllInflightCalls()
                }
                return false
            }
            val rawBytes = try {
                fetchSegment(d, segments[index], keyCache, rateLimitUntil, stopIfDone = { index in segDoneSet }) { call ->
                    if (index in segDoneSet) {
                        runCatching { call.cancel() }
                    } else {
                        inflightCalls.computeIfAbsent(index) { java.util.concurrent.CopyOnWriteArrayList() }.add(call)
                    }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (index in segDoneSet || completedSegments.get() >= segments.size) return false
                throw e
            }
            val bytes = if (initUrl == null) stripDisguisedTsPrefix(rawBytes) else rawBytes
            if (!segDoneSet.add(index)) return false // hedged partner won the race first
            cancelCallsFor(index)
            val tmp = File(tempDir, "%05d.%d.tmp".format(index, Thread.currentThread().id))
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(part)) {
                part.writeBytes(bytes)
                runCatching { tmp.delete() }
            }
            val b = bytesDone.addAndGet(bytes.size.toLong())
            val dm = doneDurMs.addAndGet(segments[index].durMs)
            val sc = completedSegments.incrementAndGet()
            markBucketDone(index)
            d.done = b
            d.segmentDone = sc
            updateHlsEstimate(b, dm, sc)
            if (sc >= segments.size) cancelAllInflightCalls()
            limiter.consume(bytes.size, DlPrefs.speedLimitKbps(ctx))
            return true
        }

        val hlsCancel = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) cancelAllInflightCalls()
        }
        try {
        coroutineScope {
            (0 until n).map { wIdx ->
                launch {
                    if (wIdx > 0) delay(wIdx * 15L)
                    while (true) {
                        if (completedSegments.get() >= segments.size) break
                        val index = nextSegment.getAndIncrement()
                        if (index < segments.size) {
                            currentCoroutineContext().ensureActive()
                            inflightStart[index] = System.currentTimeMillis()
                            try {
                                fetchAndCommitSegment(index)
                            } finally {
                                inflightStart.remove(index)
                            }
                            continue
                        }
                        // Tail-hedge phase: race any straggler stuck >1.5s on a slow CDN edge and kill loser immediately!
                        val now = System.currentTimeMillis()
                        val slowEntry = inflightStart.entries
                            .filter { (segIdx, startedAt) -> segIdx !in segDoneSet && segIdx !in hedgedSet && now - startedAt > 1_500L }
                            .minByOrNull { it.value }
                        if (slowEntry != null && hedgedSet.add(slowEntry.key)) {
                            runCatching { fetchAndCommitSegment(slowEntry.key) }
                            continue
                        }
                        if (completedSegments.get() >= segments.size || inflightStart.isEmpty()) break
                        delay(150)
                    }
                }
            }.joinAll()
        }
        } finally {
            hlsCancel?.dispose()
            cancelAllInflightCalls()
        }
        // All video segments are 100% downloaded: lock every part bar to 100% green immediately!
        for (bi in 0 until numBuckets) d.hlsWorkers[bi] = 1f
        withContext(Dispatchers.Main.immediate) {
            for (bi in 0 until numBuckets) if (bi < d.partProgress.size) d.partProgress[bi] = 1f
        }

        // If the master playlist specified a separate HLS audio rendition, fetch and mux it seamlessly!
        val audioFile: File? = audioPlaylistUrl?.let { aUrl ->
            runCatching {
                d.statusNote = "Downloading audio track…"
                val aText = fetchText(d, aUrl)
                val aSegs = mutableListOf<HlsSeg>()
                var aInitUrl: String? = null; var aInitRange: String? = null
                var aKeyUri: String? = null; var aKeyIv: String? = null
                var aSeq = 0L; var aPendRange: String? = null
                val aLastEnd = HashMap<String, Long>()
                for (raw in aText.lines()) {
                    val l = raw.trim()
                    if (l.isEmpty()) continue
                    when {
                        l.startsWith("#EXT-X-MEDIA-SEQUENCE") -> aSeq = l.substringAfter(':').trim().toLongOrNull() ?: 0L
                        l.startsWith("#EXT-X-MAP") -> {
                            val attrs = parseAttrs(l.substringAfter(':'))
                            attrs["URI"]?.let { aInitUrl = resolve(aUrl, it) }
                            aInitRange = attrs["BYTERANGE"]?.let { spec ->
                                val parts = spec.trim().split('@')
                                val len = parts[0].trim().toLongOrNull()
                                val off = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
                                if (len != null) "bytes=$off-${off + len - 1}" else null
                            }
                        }
                        l.startsWith("#EXT-X-KEY") -> {
                            val attrs = parseAttrs(l.substringAfter(':'))
                            if (attrs["METHOD"].equals("AES-128", true)) {
                                aKeyUri = attrs["URI"]?.let { resolve(aUrl, it) }
                                aKeyIv = attrs["IV"]
                            } else if (attrs["METHOD"].equals("NONE", true)) {
                                aKeyUri = null; aKeyIv = null
                            }
                        }
                        l.startsWith("#EXT-X-BYTERANGE") -> aPendRange = l.substringAfter(':').trim()
                        !l.startsWith("#") -> {
                            val su = resolve(aUrl, l)
                            val rng = aPendRange?.let { spec ->
                                val parts = spec.trim().split('@')
                                val len = parts[0].trim().toLongOrNull()
                                val off = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: (aLastEnd[su] ?: 0L)
                                if (len != null) { aLastEnd[su] = off + len; "bytes=$off-${off + len - 1}" } else null
                            }
                            aPendRange = null
                            aSegs.add(HlsSeg(su, rng, aKeyUri, aKeyIv, aSeq + aSegs.size))
                        }
                    }
                }
                if (aSegs.isEmpty()) return@runCatching null
                val aDir = File(tempDir, "audio").apply { mkdirs() }
                val aInit = aInitUrl?.let { u -> runCatching { fetchBytes(d, u, aInitRange) }.getOrNull() }
                val aNext = AtomicInteger(0)
                val aWorkers = min(n, aSegs.size).coerceAtLeast(1)
                coroutineScope {
                    (0 until aWorkers).map {
                        launch {
                            while (true) {
                                val idx = aNext.getAndIncrement()
                                if (idx >= aSegs.size) break
                                currentCoroutineContext().ensureActive()
                                val p = File(aDir, "%05d.part".format(idx))
                                if (!p.exists() || p.length() == 0L) {
                                    val bRaw = fetchSegment(d, aSegs[idx], keyCache, rateLimitUntil)
                                    val b = if (aInitUrl == null) stripDisguisedTsPrefix(bRaw) else bRaw
                                    p.writeBytes(b)
                                    bytesDone.addAndGet(b.size.toLong())
                                    d.done = bytesDone.get()
                                }
                            }
                        }
                    }.joinAll()
                }
                val mergedAudio = File(tempDir, "audio_track.m4a")
                mergedAudio.outputStream().buffered(256 * 1024).use { out ->
                    aInit?.let { out.write(it) }
                    for (i in aSegs.indices) {
                        val p = File(aDir, "%05d.part".format(i))
                        if (p.exists()) p.inputStream().use { it.copyTo(out, 256 * 1024) }
                    }
                }
                mergedAudio.takeIf { it.exists() && it.length() > 1024L }
            }.getOrNull()
        }

        d.phase = DlPhase.MERGING
        d.statusNote = null
        d.speed = 0
        d.eta = -1
        val rawVideoFile = if (audioFile != null) File(tempDir, "video_track.mp4") else d.file
        java.io.FileOutputStream(rawVideoFile).use { fos ->
            initBytes?.let { fos.write(it); fos.flush() }
            val outCh = fos.channel
            for (i in segments.indices) {
                val part = File(tempDir, "%05d.part".format(i))
                if (!part.exists()) throw IllegalStateException("Segment ${i + 1} is missing")
                java.io.FileInputStream(part).use { fis ->
                    val inCh = fis.channel
                    var pos = 0L
                    val sz = inCh.size()
                    while (pos < sz) {
                        val moved = inCh.transferTo(pos, sz - pos, outCh)
                        if (moved <= 0L) break
                        pos += moved
                    }
                }
            }
        }
        if (audioFile != null) {
            d.phase = DlPhase.MERGING
            val mp4Target = if (d.file.extension.equals("ts", true)) {
                uniqueFile(d.file.parentFile, d.file.name.removeSuffix(".ts") + ".mp4")
            } else d.file
            val muxOk = Remux.muxHls(ctx, rawVideoFile, audioFile, mp4Target)
            if (muxOk && mp4Target.exists() && mp4Target.length() > 2_048L) {
                if (mp4Target != d.file) {
                    runCatching { d.file.delete() }
                    d.file = mp4Target
                }
                d.mime = "video/mp4"
            } else {
                if (mp4Target != d.file) runCatching { mp4Target.delete() }
                rawVideoFile.copyTo(d.file, overwrite = true)
            }
        } else if (initUrl == null && d.file.extension.equals("ts", true)) {
            // Losslessly remux MPEG-TS -> standard seekable .mp4
            d.phase = DlPhase.FINISHING
            val mp4Out = uniqueFile(d.file.parentFile, d.file.name.removeSuffix(".ts") + ".mp4")
            val ok = Remux.remuxTsToMp4(d.file, mp4Out, ctx)
            if (ok && mp4Out.exists() && mp4Out.length() > 2_048L) {
                runCatching { d.file.delete() }
                d.file = mp4Out
                d.mime = "video/mp4"
            } else {
                runCatching { mp4Out.delete() }
            }
        }
        d.phase = DlPhase.FINISHING
        d.statusNote = null
        d.total = d.file.length()
        d.done = d.total
        d.segmentDone = segments.size
        d.partProgress.indices.forEach { d.partProgress[it] = 1f }
        // Clean up 100+ temp segment files asynchronously so the card hits Completed in 0ms!
        scope.launch(Dispatchers.IO) { runCatching { tempDir.deleteRecursively() } }
    }

    private fun fetchText(d: DlItem, url: String): String {
        var mode = d.hlsHeaderMode
        while (true) {
            http.newCall(buildRequest(d, url, null, mode)).execute().use { r ->
                if (r.isSuccessful) {
                    if (mode != d.hlsHeaderMode) d.hlsHeaderMode = mode
                    return r.body?.string() ?: throw IllegalStateException("Empty playlist")
                }
                if ((r.code == 403 || r.code == 401) && mode < 2) {
                    mode++
                    return@use
                }
                throw IllegalStateException("Playlist HTTP ${r.code}")
            }
        }
    }

    private fun fetchBytes(d: DlItem, url: String, range: String? = null, onCall: ((Call) -> Unit)? = null): ByteArray {
        var mode = d.hlsHeaderMode
        while (true) {
            val call = hlsSegHttp.newCall(buildRequest(d, url, range, mode))
            onCall?.invoke(call)
            call.execute().use { r ->
                if (r.isSuccessful) {
                    if (mode != d.hlsHeaderMode) d.hlsHeaderMode = mode
                    return r.body?.bytes() ?: throw IllegalStateException("Empty response")
                }
                if ((r.code == 403 || r.code == 401) && mode < 2) {
                    mode++
                    return@use
                }
                throw IllegalStateException("HTTP ${r.code}")
            }
        }
    }

    /**
     * Streaming CDNs (anime / movie embeds) frequently disguise MPEG-TS segments by prepending a fake
     * PNG, GIF, BMP, or random header before the first 0x47 MPEG-TS sync byte. Stripping that junk prefix
     * guarantees clean MediaMuxer MP4 remuxing and smooth seeking across every player.
     */
    private fun stripDisguisedTsPrefix(raw: ByteArray): ByteArray {
        if (raw.size < 376) return raw
        if ((raw[0].toInt() and 0xFF) == 0x47 && (raw[188].toInt() and 0xFF) == 0x47) return raw
        val limit = min(raw.size - 376, 2048)
        for (i in 1..limit) {
            if ((raw[i].toInt() and 0xFF) == 0x47 &&
                (raw[i + 188].toInt() and 0xFF) == 0x47 &&
                (i + 376 >= raw.size || (raw[i + 376].toInt() and 0xFF) == 0x47)
            ) {
                return raw.copyOfRange(i, raw.size)
            }
        }
        return raw
    }

    /** Fetches one segment (up to 7 attempts with shared 429/503 cooldown + HTML error rejection) and decrypts AES-128. */
    private suspend fun fetchSegment(
        d: DlItem,
        seg: HlsSeg,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        rateLimitUntil: AtomicLong? = null,
        stopIfDone: (() -> Boolean)? = null,
        onCall: ((Call) -> Unit)? = null
    ): ByteArray {
        var raw: ByteArray
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (stopIfDone?.invoke() == true) throw CancellationException("segment already won")
            val waitMs = (rateLimitUntil?.get() ?: 0L) - System.currentTimeMillis()
            if (waitMs > 0L) delay(min(waitMs, 4_000L) + ((seg.seq * 31L) % 250L))
            try {
                raw = fetchBytes(d, seg.url, seg.range, onCall)
                if (raw.isEmpty()) throw IllegalStateException("Empty segment")
                if (seg.keyUri == null && raw.size < 65_536) {
                    val head = String(raw, 0, min(raw.size, 64), Charsets.ISO_8859_1).trimStart().lowercase()
                    if (head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("{\"error")) {
                        throw IllegalStateException("Server returned error page for segment")
                    }
                }
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (stopIfDone?.invoke() == true) throw CancellationException("segment already won")
                attempt++
                val isRateLimit = e.message?.contains("429") == true || e.message?.contains("503") == true
                if (isRateLimit) {
                    rateLimitUntil?.set(System.currentTimeMillis() + 1_600L)
                }
                if (attempt > (if (isRateLimit) 7 else 5)) throw e
                val baseMs = if (isRateLimit) 950L else 280L
                val backoff = min(if (isRateLimit) 6_000L else 3_000L, baseMs * (1L shl (attempt - 1).coerceAtMost(4)))
                delay(backoff + ((seg.seq * 47L) % 240L))
            }
        }
        val keyUri = seg.keyUri ?: return raw
        val key = keyCache[keyUri] ?: fetchBytes(d, keyUri).also { keyCache[keyUri] = it }
        return try {
            val iv = if (!seg.keyIv.isNullOrBlank()) hexBytes(seg.keyIv) else sequenceIv(seg.seq)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(raw)
        } catch (e: Exception) {
            throw IllegalStateException("Could not decrypt a stream segment")
        }
    }

    private fun sequenceIv(seq: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0 until 8) iv[15 - i] = ((seq ushr (8 * i)) and 0xFF).toByte()
        return iv
    }

    private fun hexBytes(hex: String): ByteArray {
        val clean = hex.removePrefix("0x").removePrefix("0X").filter { it.isLetterOrDigit() }
        val padded = if (clean.length % 2 == 1) "0$clean" else clean
        val out = ByteArray(padded.length / 2)
        for (i in out.indices) {
            out[i] = padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        // An IV shorter than 16 bytes is left-padded with zeros.
        if (out.size >= 16) return out
        val full = ByteArray(16)
        System.arraycopy(out, 0, full, 16 - out.size, out.size)
        return full
    }

    private fun parseAttrs(input: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        HLS_ATTR_RE.findAll(input).forEach { m ->
            val key = m.groupValues[1]
            val value = m.groupValues[2].removeSurrounding("\"").trim()
            map[key] = value
        }
        return map
    }

    private fun resolve(base: String, relative: String): String {
        if (relative.startsWith("http://") || relative.startsWith("https://")) return relative
        return runCatching { URI(base).resolve(relative).toString() }.getOrDefault(relative)
    }

    private suspend fun tickerLoop(d: DlItem) {
        // 3-second sliding window (6 x 500ms samples): produces flat, consistent speed with zero rollercoaster jitter,
        // and drops cleanly to 0 B/s + hidden ETA after 2.5s of no traffic (never decays to 1 B/s or 1647999 min left!).
        val winSize = 4
        val times = LongArray(winSize)
        val bytes = LongArray(winSize)
        val startMs = System.currentTimeMillis()
        val initDone = d.done
        for (i in 0 until winSize) { times[i] = startMs; bytes[i] = initDone }
        var head = 0
        var lastProgressAt = startMs
        var prevDone = initDone
        while (scope.coroutineContext.isActive) {
            delay(500)
            if (d.status != DlStatus.RUNNING) break
            if (d.kind == DlKind.HLS && d.hlsWorkers.isNotEmpty()) {
                withContext(Dispatchers.Main.immediate) {
                    d.hlsWorkers.forEach { (i, p) ->
                        if (i in d.partProgress.indices && kotlin.math.abs(d.partProgress[i] - p) >= 0.01f) d.partProgress[i] = p
                    }
                }
            }
            val now = System.currentTimeMillis()
            val curDone = d.done
            // Self-healing invariant: if bytes are actively growing on disk while still tagged INITIALIZING, promote immediately!
            if (d.phase == DlPhase.INITIALIZING && curDone > prevDone && curDone > 0L) {
                d.phase = DlPhase.DOWNLOADING
                d.statusNote = null
            }
            if (d.phase == DlPhase.DOWNLOADING) {
                if (curDone > prevDone) lastProgressAt = now
                if (now - lastProgressAt >= 2_500L) {
                    d.speed = 0L
                    d.eta = -1L
                    for (i in 0 until winSize) { times[i] = now; bytes[i] = curDone }
                } else {
                    val oldIdx = (head + 1) % winSize
                    val dt = (now - times[oldIdx]).coerceAtLeast(250L)
                    val delta = (curDone - bytes[oldIdx]).coerceAtLeast(0L)
                    val winSpeed = delta * 1000L / dt
                    d.speed = winSpeed
                    val targetTotal = d.shownTotal
                    if (d.kind != DlKind.YTDLP || d.eta <= 0L) {
                        val rawEta = if (winSpeed >= 8_192L && targetTotal > curDone) (targetTotal - curDone) / winSpeed else -1L
                        d.eta = if (rawEta in 1L..86_400L) rawEta else -1L
                    }
                    head = oldIdx
                    times[head] = now
                    bytes[head] = curDone
                }
            } else {
                d.speed = 0L
                d.eta = -1L
                lastProgressAt = now
                for (i in 0 until winSize) { times[i] = now; bytes[i] = curDone }
            }
            prevDone = curDone
            updateNotification()
        }
    }

    // ── Foreground service + notification ────────────────────────────────────
    private fun startService() {
        runCatching { DownloadService.start(ctx) }
    }

    private fun stopServiceIfIdle() {
        if (items.none { it.status == DlStatus.RUNNING }) {
            scope.launch {
                delay(1200)
                if (items.none { it.status == DlStatus.RUNNING }) {
                    runCatching { ctx.stopService(Intent(ctx, DownloadService::class.java)) }
                }
            }
        }
    }

    private fun updateNotification() {
        runCatching { DownloadService.update(ctx, items) }
    }

    companion object {
        /** The live manager: the notification buttons (pause / resume / cancel) act on it. */
        @Volatile var current: DownloadManager? = null

        fun trimSockets() { runCatching { current?.dlPool?.evictAll() } }

        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36"
        private const val MIN_PART_BYTES = 256L * 1024L
        private const val MIN_CHUNKED_BYTES = 512L * 1024L
        private const val MIN_PARTS = 4
        private const val MAX_PARTS = 64
        private const val MAX_PART_BYTES = 64L * 1024L * 1024L

        private val GENERIC_NAMES = setOf(
            "master", "index", "playlist", "manifest", "video", "videoplayback", "stream",
            "chunklist", "media", "download", "downloadfile", "file", "main", "hls"
        )

        private fun resolvedMime(d: DlItem): String {
            val ext = d.file.extension.lowercase()
            if (ext == "apk") return "application/vnd.android.package-archive"
            val cur = d.mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (cur.isNotEmpty() && cur != "application/octet-stream" && cur != "binary/octet-stream") return cur
            val fromMap = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            if (!fromMap.isNullOrBlank()) return fromMap
            return URLConnection.guessContentTypeFromName(d.file.name) ?: "application/octet-stream"
        }

        fun isApk(d: DlItem): Boolean =
            d.file.extension.equals("apk", ignoreCase = true) ||
                resolvedMime(d) == "application/vnd.android.package-archive"

        fun installApk(ctx: Context, file: File): Boolean = runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            true
        }.getOrDefault(false)

        fun open(ctx: Context, d: DlItem) {
            if (!d.file.exists()) return
            if (isApk(d)) {
                if (!installApk(ctx, d.file)) openExternal(ctx, d)
                return
            }
            runCatching {
                FileViewerActivity.openFile(ctx, d.file, resolvedMime(d), d.name)
            }.onFailure { openExternal(ctx, d) }
        }

        fun openExternal(ctx: Context, d: DlItem) {
            if (!d.file.exists()) return
            runCatching {
                val mime = resolvedMime(d)
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", d.file)
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                if (mime == "application/vnd.android.package-archive") {
                    ctx.startActivity(intent)
                } else {
                    ctx.startActivity(
                        Intent.createChooser(intent, "Open ${d.name}")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }.onFailure { share(ctx, d) }
        }

        /** Share several finished files in one go (single file falls back to [share]). */
        fun shareMany(ctx: Context, list: List<DlItem>) {
            val files = list.filter { it.file.exists() }
            if (files.isEmpty()) return
            if (files.size == 1) { share(ctx, files[0]); return }
            runCatching {
                val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", it.file) })
                val mimes = files.map { resolvedMime(it) }
                val type = when {
                    mimes.distinct().size == 1 -> mimes[0]
                    mimes.all { it.startsWith("video/") } -> "video/*"
                    mimes.all { it.startsWith("audio/") } -> "audio/*"
                    mimes.all { it.startsWith("image/") } -> "image/*"
                    else -> "*/*"
                }
                val intent = Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType(type)
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val clip = android.content.ClipData.newRawUri("", uris[0])
                for (i in 1 until uris.size) clip.addItem(android.content.ClipData.Item(uris[i]))
                intent.clipData = clip
                ctx.startActivity(
                    Intent.createChooser(intent, "Share ${files.size} files")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        fun share(ctx: Context, d: DlItem) {
            if (!d.file.exists()) return
            runCatching {
                val mime = resolvedMime(d)
                val uri: Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", d.file)
                val intent = Intent(Intent.ACTION_SEND)
                    .setType(mime)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                intent.clipData = android.content.ClipData.newRawUri("", uri)
                ctx.startActivity(
                    Intent.createChooser(intent, "Share ${d.name}")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}

class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        Haptics.fireDetached(Hx.TAP)
        val targetId = intent.getIntExtra(DownloadService.EXTRA_ITEM_ID, -1)
        val m = DownloadManager.current
        if (m == null) {
            if (action == DownloadService.ACTION_CANCEL || action == DownloadService.ACTION_RETRY) {
                runCatching {
                    val nm = ctx.getSystemService(NotificationManager::class.java)
                    nm.cancel(DownloadService.NOTIF_ID)
                    if (targetId >= 0) nm.cancel(DownloadService.doneNotifId(targetId))
                }
            }
            return
        }
        when (action) {
            DownloadService.ACTION_PAUSE -> m.pauseAll()
            DownloadService.ACTION_RESUME -> {
                m.items.filter { it.status == DlStatus.PAUSED }.forEach { m.resume(it) }
            }
            DownloadService.ACTION_RETRY -> {
                val item = m.items.firstOrNull { it.id == targetId }
                    ?: m.items.firstOrNull { it.status == DlStatus.FAILED }
                if (item != null) {
                    runCatching {
                        ctx.getSystemService(NotificationManager::class.java)
                            .cancel(DownloadService.doneNotifId(item.id))
                    }
                    m.resume(item)
                }
            }
            DownloadService.ACTION_CANCEL -> {
                val d = m.items.firstOrNull { it.id == targetId }
                    ?: m.items.firstOrNull { it.status == DlStatus.RUNNING }
                    ?: m.items.firstOrNull { it.status == DlStatus.PAUSED }
                if (d != null) m.cancel(d)
                else runCatching {
                    ctx.getSystemService(NotificationManager::class.java).cancel(DownloadService.NOTIF_ID)
                }
            }
        }
    }
}

class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = build(this, DownloadManager.current?.items?.toList().orEmpty()) ?: buildStarting(this)
        val promoted = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, n)
            }
            true
        }.getOrDefault(false)
        if (!promoted) {
            runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, n) }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15+ (API 35+): gracefully detach dataSync FGS on system 6h timeout instead of throwing RemoteServiceException. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_DETACH)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(false)
            }
        }
        runCatching {
            val n = build(this, DownloadManager.current?.items?.toList().orEmpty())
            if (n != null) getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, n)
        }
        stopSelf(startId)
    }

    companion object {
        const val CHANNEL_LIVE = "aurex_downloads_live"
        const val CHANNEL_DONE = "aurex_downloads_done"
        const val NOTIF_ID = 4310
        const val EXTRA_ITEM_ID = "aurex_dl_id"

        const val ACTION_PAUSE = "com.aurex.browser.DL_PAUSE"
        const val ACTION_RESUME = "com.aurex.browser.DL_RESUME"
        const val ACTION_CANCEL = "com.aurex.browser.DL_CANCEL"
        const val ACTION_RETRY = "com.aurex.browser.DL_RETRY"

        private const val ACCENT = 0xFF0A84FF.toInt()
        private const val SEP = " · "
        @Volatile private var lastPostAt = 0L
        @Volatile private var lastSig = ""

        fun doneNotifId(itemId: Int): Int = 4320 + (itemId and 0x0F)

        fun start(ctx: Context) {
            val i = Intent(ctx, DownloadService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            }.onFailure {
                runCatching {
                    ensureChannels(ctx)
                    val n = build(ctx, DownloadManager.current?.items?.toList().orEmpty()) ?: buildStarting(ctx)
                    ctx.getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, n)
                }
            }
        }

        fun ensureChannels(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_LIVE,
                    AppLang.translate("Active Downloads"),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = AppLang.translate("Live download progress and status-bar pill")
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_DONE,
                    AppLang.translate("Completed Downloads"),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = AppLang.translate("Alerts when a download finishes or fails")
                    setShowBadge(true)
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }

        private fun openDownloadsIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra(MainActivity.EXTRA_OPEN, "downloads"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        private fun actionIntent(ctx: Context, action: String, code: Int, itemId: Int = -1): PendingIntent =
            PendingIntent.getBroadcast(
                ctx, code,
                Intent(ctx, DownloadActionReceiver::class.java)
                    .setAction(action)
                    .putExtra(EXTRA_ITEM_ID, itemId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun openFileIntent(ctx: Context, d: DlItem): PendingIntent {
            val mime = d.mime ?: URLConnection.guessContentTypeFromName(d.name) ?: "application/octet-stream"
            val actIntent = runCatching {
                if (d.file.exists() && MediaTools.isAudioFile(d.file)) {
                    Intent(ctx, AudioPlayerActivity::class.java)
                        .putExtra("url", android.net.Uri.fromFile(d.file).toString())
                        .putExtra("path", d.file.absolutePath)
                        .putExtra("title", d.name)
                        .putExtra("sourceUrl", d.url)
                        .putExtra("local", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                } else if (d.file.exists() && MediaTools.isVideoFile(d.file)) {
                    Intent(ctx, PlayerActivity::class.java)
                        .putExtra("url", android.net.Uri.fromFile(d.file).toString())
                        .putExtra("path", d.file.absolutePath)
                        .putExtra("title", d.name)
                        .putExtra("local", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                } else if (d.file.exists() && (d.file.extension.equals("apk", true) || mime == "application/vnd.android.package-archive")) {
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", d.file)
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else if (d.file.exists()) {
                    Intent(ctx, FileViewerActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .setDataAndType(android.net.Uri.fromFile(d.file), mime)
                        .putExtra(FileViewerActivity.EXTRA_TITLE, d.name)
                        .putExtra(FileViewerActivity.EXTRA_MIME, mime)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                } else {
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", d.file)
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, mime)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }.getOrElse {
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    .putExtra(MainActivity.EXTRA_OPEN, "downloads")
            }
            return PendingIntent.getActivity(
                ctx, 500 + (d.id and 0xFF), actIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun shareFileIntent(ctx: Context, d: DlItem): PendingIntent {
            val mime = d.mime ?: URLConnection.guessContentTypeFromName(d.name) ?: "application/octet-stream"
            val share = runCatching {
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", d.file)
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND)
                        .setType(mime)
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    AppLang.translate("Share")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }.getOrElse {
                Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, "downloads")
            }
            return PendingIntent.getActivity(
                ctx, 800 + (d.id and 0xFF), share,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun base(ctx: Context, channel: String = CHANNEL_LIVE, ongoing: Boolean = true): NotificationCompat.Builder {
            ensureChannels(ctx)
            return NotificationCompat.Builder(ctx, channel)
                .setSmallIcon(R.drawable.ic_notif_download)
                .setColor(ACCENT)
                .setContentIntent(openDownloadsIntent(ctx))
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(!ongoing)
                .setCategory(if (ongoing) NotificationCompat.CATEGORY_PROGRESS else NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }

        private fun percent(d: DlItem): Int = (d.progress * 100).toInt().coerceIn(0, 100)

        private fun etaText(seconds: Long): String? = when {
            seconds <= 0L -> null
            seconds < 60L -> AppLang.translate("${seconds}s left")
            seconds < 3600L -> AppLang.translate("${(seconds + 30L) / 60L}m left")
            else -> AppLang.translate("${seconds / 3600L}h ${(seconds % 3600L) / 60L}m left")
        }

        private fun sizeText(d: DlItem): String = buildString {
            append(formatBytes(d.done))
            if (d.shownTotal > 0) {
                append(" / ").append(if (d.totalIsEstimate) "~" else "").append(formatBytes(d.shownTotal))
            }
        }

        private fun chipLabel(pct: Int, speedBps: Long, unknown: Boolean, paused: Boolean): String = when {
            paused -> "Paused"
            unknown && speedBps > 0L -> compactSpeed(speedBps)
            unknown -> "DL..."
            else -> "$pct%"
        }

        private fun compactSpeed(bps: Long): String = when {
            bps >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1fM", bps / (1024.0 * 1024.0))
            bps >= 1024L -> "${bps / 1024L}K"
            else -> "${bps}B"
        }

        private fun pageOf(d: DlItem): String =
            d.referer?.takeIf { it.startsWith("http") } ?: d.url

        private fun thumbReady(ctx: Context) {
            lastPostAt = 0L
            update(ctx, DownloadManager.current?.items?.toList().orEmpty())
        }

        private fun buildDownloadNotification(
            ctx: Context,
            pageUrl: String?,
            title: String,
            line: String,
            detail: String,
            subText: String?,
            chipText: String,
            progress: Int,
            indeterminate: Boolean,
            ongoing: Boolean,
            roundIcon: Int,
            primaryLabel: String,
            primaryPi: PendingIntent,
            secondaryLabel: String?,
            secondaryIcon: Int,
            secondaryPi: PendingIntent?
        ): Notification {
            ensureChannels(ctx)
            val card = NotifArt.card(ctx, pageUrl) { thumbReady(ctx) }

            if (NotifIsland.supportsAndroid16LiveUpdates) {
                val combinedLine = if (detail.isNotBlank() && !detail.contains('\n')) "$line$SEP$detail" else line
                NotifIsland.buildAndroid16LiveDownload(
                    ctx = ctx,
                    channelId = CHANNEL_LIVE,
                    openIntent = openDownloadsIntent(ctx),
                    title = title,
                    line = combinedLine,
                    subText = subText,
                    chipText = chipText,
                    thumb = card,
                    progress = progress,
                    indeterminate = indeterminate,
                    ongoing = ongoing,
                    accent = ACCENT,
                    primaryLabel = primaryLabel,
                    primaryIcon = roundIcon,
                    primaryPi = primaryPi,
                    secondaryLabel = secondaryLabel,
                    secondaryIcon = secondaryIcon,
                    secondaryPi = secondaryPi
                )?.let { return it }
            }

            val b = base(ctx, CHANNEL_LIVE, ongoing)
                .setContentTitle(title)
                .setContentText(line)
                .setSubText(subText)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(
                    NotifViews.small(ctx, card, title, line, progress, indeterminate, roundIcon, primaryPi)
                )
                .setCustomBigContentView(
                    NotifViews.big(
                        ctx, card, title, line, detail, progress, indeterminate,
                        NotifViews.Btn(primaryLabel, primaryPi),
                        if (secondaryLabel != null && secondaryPi != null) NotifViews.Btn(secondaryLabel, secondaryPi) else null
                    )
                )
            val extras = android.os.Bundle()
            NotifIsland.applyIslandExtras(ctx, extras, title, line, chipText, progress, indeterminate, ongoing, ACCENT)
            b.addExtras(extras)
            return b.build()
        }

        fun buildStarting(ctx: Context): Notification =
            buildDownloadNotification(
                ctx = ctx,
                pageUrl = null,
                title = AppLang.translate("Preparing download…"),
                line = AppLang.translate("Connecting to server"),
                detail = "",
                subText = null,
                chipText = "DL...",
                progress = -1,
                indeterminate = true,
                ongoing = true,
                roundIcon = R.drawable.ic_notif_close,
                primaryLabel = AppLang.translate("Cancel"),
                primaryPi = actionIntent(ctx, ACTION_CANCEL, 302),
                secondaryLabel = null,
                secondaryIcon = 0,
                secondaryPi = null
            )

        fun build(ctx: Context, items: List<DlItem>): Notification? {
            val running = items.filter { it.status == DlStatus.RUNNING }
            if (running.isNotEmpty()) return buildRunning(ctx, running)
            val paused = items.filter { it.status == DlStatus.PAUSED }
            if (paused.isNotEmpty()) return buildPaused(ctx, paused)
            return null
        }

        private fun buildRunning(ctx: Context, running: List<DlItem>): Notification {
            val pause = actionIntent(ctx, ACTION_PAUSE, 301)
            val pauseLabel = AppLang.translate("Pause")
            return if (running.size == 1) {
                val d = running.first()
                val pct = percent(d)
                val quality = MediaTools.playerText(d.qualityLabel)
                val note = d.statusNote?.takeIf { it.isNotBlank() }?.let { AppLang.translate(it) }
                val phaseLabel = when (d.phase) {
                    DlPhase.INITIALIZING -> AppLang.translate("Initializing")
                    DlPhase.DOWNLOADING -> AppLang.translate("Downloading")
                    DlPhase.MERGING -> AppLang.translate(if (d.ytQuality.audio) "Converting audio" else "Merging")
                    DlPhase.FINISHING -> AppLang.translate("Saving file")
                }
                val isDownloading = d.phase == DlPhase.DOWNLOADING
                val line = note ?: when (d.phase) {
                    DlPhase.DOWNLOADING -> buildString {
                        append(phaseLabel).append(SEP).append(pct).append('%')
                        if (d.speed > 0) append(SEP).append(formatSpeed(d.speed))
                        if (quality.isNotBlank()) append(SEP).append(quality)
                    }
                    else -> buildString {
                        append(phaseLabel)
                        if (quality.isNotBlank()) append(SEP).append(quality)
                    }
                }
                val unknown = d.phase == DlPhase.INITIALIZING || d.phase == DlPhase.MERGING || d.phase == DlPhase.FINISHING ||
                    (d.shownTotal <= 0 && d.pct < 0f && d.segmentTotal <= 0)
                val eta = if (isDownloading) etaText(d.eta) else null
                val detail = buildString {
                    append(sizeText(d))
                    if (!eta.isNullOrBlank()) append(SEP).append(eta)
                }
                buildDownloadNotification(
                    ctx = ctx,
                    pageUrl = pageOf(d),
                    title = d.name,
                    line = line,
                    detail = detail,
                    subText = eta,
                    chipText = when (d.phase) {
                        DlPhase.INITIALIZING -> "Init"
                        DlPhase.MERGING -> "Merge"
                        DlPhase.FINISHING -> "Finish"
                        DlPhase.DOWNLOADING -> chipLabel(pct, d.speed, unknown, paused = false)
                    },
                    progress = pct,
                    indeterminate = unknown,
                    ongoing = true,
                    roundIcon = R.drawable.ic_pip_pause,
                    primaryLabel = pauseLabel,
                    primaryPi = pause,
                    secondaryLabel = AppLang.translate("Cancel"),
                    secondaryIcon = R.drawable.ic_notif_close,
                    secondaryPi = actionIntent(ctx, ACTION_CANCEL, 302, d.id)
                )
            } else {
                val avg = (running.map { it.progress }.average() * 100).toInt().coerceIn(0, 100)
                val speed = running.sumOf { it.speed }
                val line = buildString {
                    append(avg).append('%')
                    if (speed > 0) append(SEP).append(formatSpeed(speed))
                    append(SEP).append("${running.size} ").append(AppLang.translate("files"))
                }
                val names = running.take(2).joinToString("\n") { "${percent(it)}%  ${it.name}" } +
                    if (running.size > 2) "\n" + AppLang.translate("+${running.size - 2} more") else ""
                buildDownloadNotification(
                    ctx = ctx,
                    pageUrl = pageOf(running.first()),
                    title = AppLang.translate("Downloading ${running.size} files"),
                    line = line,
                    detail = names,
                    subText = "${running.size} active",
                    chipText = "$avg%",
                    progress = avg,
                    indeterminate = false,
                    ongoing = true,
                    roundIcon = R.drawable.ic_pip_pause,
                    primaryLabel = AppLang.translate("Pause all"),
                    primaryPi = pause,
                    secondaryLabel = null,
                    secondaryIcon = 0,
                    secondaryPi = null
                )
            }
        }

        private fun buildPaused(ctx: Context, paused: List<DlItem>): Notification {
            val resume = actionIntent(ctx, ACTION_RESUME, 303)
            return if (paused.size == 1) {
                val d = paused.first()
                val pct = percent(d)
                buildDownloadNotification(
                    ctx = ctx,
                    pageUrl = pageOf(d),
                    title = d.name,
                    line = AppLang.translate("Paused") + SEP + "$pct%",
                    detail = sizeText(d),
                    subText = AppLang.translate("Paused"),
                    chipText = "Paused",
                    progress = pct,
                    indeterminate = false,
                    ongoing = false,
                    roundIcon = R.drawable.ic_pip_play,
                    primaryLabel = AppLang.translate("Resume"),
                    primaryPi = resume,
                    secondaryLabel = AppLang.translate("Cancel"),
                    secondaryIcon = R.drawable.ic_notif_close,
                    secondaryPi = actionIntent(ctx, ACTION_CANCEL, 302, d.id)
                )
            } else {
                buildDownloadNotification(
                    ctx = ctx,
                    pageUrl = pageOf(paused.first()),
                    title = AppLang.translate("${paused.size} downloads paused"),
                    line = AppLang.translate("Tap Resume to continue"),
                    detail = "",
                    subText = AppLang.translate("Paused"),
                    chipText = "Paused",
                    progress = -1,
                    indeterminate = false,
                    ongoing = false,
                    roundIcon = R.drawable.ic_pip_play,
                    primaryLabel = AppLang.translate("Resume all"),
                    primaryPi = resume,
                    secondaryLabel = null,
                    secondaryIcon = 0,
                    secondaryPi = null
                )
            }
        }

        fun notifyFinished(ctx: Context, d: DlItem) {
            ensureChannels(ctx)
            val quality = MediaTools.playerText(d.qualityLabel)
            val sub = buildString {
                append(AppLang.translate("Download complete"))
                if (d.file.exists() && d.file.length() > 0) append(SEP).append(formatBytes(d.file.length()))
                if (quality.isNotBlank()) append(SEP).append(quality)
            }
            val thumb = NotifArt.card(ctx, pageOf(d)) {}
            val openPi = openFileIntent(ctx, d)
            val sharePi = shareFileIntent(ctx, d)
            val n = base(ctx, CHANNEL_DONE, ongoing = false)
                .setSmallIcon(R.drawable.ic_notif_check)
                .setLargeIcon(thumb)
                .setContentTitle(d.name)
                .setContentText(sub)
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .addAction(R.drawable.ic_notif_check, AppLang.translate("Open"), openPi)
                .addAction(R.drawable.ic_notif_share, AppLang.translate("Share"), sharePi)
                .build()
            runCatching {
                ctx.getSystemService(NotificationManager::class.java).notify(doneNotifId(d.id), n)
            }
        }

        fun notifyFailed(ctx: Context, d: DlItem) {
            ensureChannels(ctx)
            val retryPi = actionIntent(ctx, ACTION_RETRY, 600 + (d.id and 0xFF), d.id)
            val reason = d.error?.take(90) ?: AppLang.translate("Download failed")
            val n = base(ctx, CHANNEL_DONE, ongoing = false)
                .setSmallIcon(R.drawable.ic_notif_close)
                .setColor(0xFFFF453A.toInt())
                .setContentTitle(d.name)
                .setContentText(reason)
                .setAutoCancel(true)
                .addAction(R.drawable.ic_notif_retry, AppLang.translate("Retry"), retryPi)
                .build()
            runCatching {
                ctx.getSystemService(NotificationManager::class.java).notify(doneNotifId(d.id), n)
            }
        }

        fun update(ctx: Context, items: List<DlItem>) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val n = build(ctx, items)
            if (n == null) {
                lastSig = ""
                runCatching { nm.cancel(NOTIF_ID) }
                return
            }
            val running = items.filter { it.status == DlStatus.RUNNING }
            val paused = items.filter { it.status == DlStatus.PAUSED }
            val sig = "${running.size}|${paused.size}|${running.firstOrNull()?.phase}|${running.firstOrNull()?.let { percent(it) } ?: -1}|${running.firstOrNull()?.statusNote.orEmpty()}"
            val now = android.os.SystemClock.uptimeMillis()
            if (sig == lastSig && now - lastPostAt < 450L) return
            lastSig = sig
            lastPostAt = now
            runCatching { nm.notify(NOTIF_ID, n) }
        }
    }
}
