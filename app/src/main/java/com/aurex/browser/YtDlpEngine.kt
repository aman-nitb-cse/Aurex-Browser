package com.aurex.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.CancellationException
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.net.URI

// Compiled once; building a Regex on every call is wasted work on hot paths.
private val META_FB_RE = Regex("""^https?://([a-z0-9-]+\.)*(facebook\.com|fb\.watch|fb\.me)/""", RegexOption.IGNORE_CASE)
private val INSTAGRAM_HOST_RE = Regex("""^https?://([a-z0-9-]+\.)*(instagram\.com|instagr\.am)/""", RegexOption.IGNORE_CASE)
private val YOUTUBE_HOST_RE = Regex("""^https?://([a-z0-9-]+\.)*(youtube\.com|youtu\.be)/""", RegexOption.IGNORE_CASE)

/** What the user can ask the universal downloader for. */
enum class YtQuality(val label: String, val audio: Boolean, val ext: String) {
    BEST("Max", false, "mp4"),
    P1080("1080p", false, "mp4"),
    P720("720p", false, "mp4"),
    P480("480p", false, "mp4"),
    MP3("MP3", true, "mp3"),
    M4A("M4A", true, "m4a")
}

/**
 * Internal yt-dlp engine (bundled with youtubedl-android: Python + yt-dlp + ffmpeg).
 *
 * Nothing here is visible to the user as "yt-dlp": the browser simply gets a universal
 * video/audio downloader that understands YouTube, Instagram, X, TikTok, Facebook, Vimeo,
 * Reddit and 1000+ other sites. [DownloadManager] drives it like any other download.
 *
 * The library class is reached through a small reflection adapter because its entry points
 * changed shape between releases (`getInstance()` vs. Kotlin `object`, callback type, extra
 * execute() parameters). The adapter works with all of them, so a library bump never breaks
 * the build.
 */
object YtDlpEngine {
    private const val YT_CLASS = "com.yausername.youtubedl_android.YoutubeDL"
    private const val FF_CLASS = "com.yausername.ffmpeg.FFmpeg"
    private const val PREFS = "liquid"
    private const val KEY_LAST_UPDATE = "ytdlpLastUpdate"
    private const val UPDATE_EVERY_MS = 6L * 60L * 60L * 1000L
    private const val KEY_STABLE_ONLY = "ytdlpStableOnly"
    private const val KEY_AUTO_UPDATE = "ytdlpAuto"
    /** Release tag of a yt-dlp that [updateDirect] installed (the library's own record is then stale). */
    private const val KEY_DIRECT_TAG = "ytdlpDirectTag"
    private const val DIRECT_URL = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp"
    private const val BUSY = "busy"

    @Volatile var ready = false
        private set
    private val lock = Any()
    @Volatile private var updatedThisSession = false
    @Volatile private var updateTries = 0
    private val warmDone = java.util.concurrent.CountDownLatch(1)
    /** All yt-dlp processes currently running (downloads + background lookups); the engine is never swapped under one. */
    private val running = java.util.concurrent.atomic.AtomicInteger(0)
    /** Real user video downloads currently running via [executeOnce] (excludes background prefetch/resolve lookups!). */
    private val activeDownloads = java.util.concurrent.atomic.AtomicInteger(0)
    /** Process IDs of cancellable background lookups/prefetches/probes running in [executeRawOnce]. */
    private val activeLookups = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun hasActiveDownloads(): Boolean = activeDownloads.get() > 0

    /** Cancels background prefetch/resolve lookups so manual Update / Repair never falsely report Busy. */
    private fun cancelBackgroundLookups() {
        val pids = activeLookups.toList()
        if (pids.isEmpty()) return
        val y = runCatching { yt() }.getOrNull() ?: return
        val destroy = destroyMethodOf(y) ?: return
        pids.forEach { pid -> runCatching { destroy.invoke(y, pid) } }
    }
    /** True while the engine file is being replaced: new yt-dlp processes wait until it is done. */
    @Volatile private var swapping = false
    /** A download hit an outdated-engine error while others were running: update as soon as they end. */
    @Volatile private var updatePending = false
    @Volatile private var appCtx: Context? = null
    @Volatile private var jsRuntimeUnsupported = false

    /** Locates bundled QuickJS (`libqjs.so`) shipped inside youtubedl-android so yt-dlp can solve YouTube EJS challenges. */
    private fun findQuickJsPath(ctx: Context?): String? {
        val app = ctx?.applicationContext ?: appCtx ?: return null
        val libDir = app.applicationInfo.nativeLibraryDir
        if (!libDir.isNullOrBlank()) {
            val f = File(libDir, "libqjs.so")
            if (f.isFile && f.length() > 16_000L) return f.absolutePath
        }
        val alt = File(app.noBackupFilesDir, "youtubedl-android/packages/quickjs/usr/bin/qjs")
        if (alt.isFile && alt.length() > 16_000L) return alt.absolutePath
        return null
    }

    /** Persistent yt-dlp cache directory (stores downloaded EJS solver scripts across runs). */
    private fun ytDlpCacheDir(ctx: Context?): File? {
        val app = ctx?.applicationContext ?: appCtx ?: return null
        return File(app.cacheDir, "ytdlp-cache").apply { mkdirs() }
    }

    /** Wires QuickJS runtime + GitHub EJS challenge solver for YouTube requests (unlocks 1080p/1440p/4K & fixes 403s). */
    private fun attachYoutubeJsRuntime(ctx: Context?, req: YoutubeDLRequest, url: String) {
        if (!isYoutubeUrl(url)) return
        ytDlpCacheDir(ctx)?.let { req.addOption("--cache-dir", it.absolutePath) }
        if (jsRuntimeUnsupported) return
        val qjs = findQuickJsPath(ctx) ?: return
        req.addOption("--js-runtimes", "quickjs:$qjs")
        req.addOption("--remote-components", "ejs:github")
    }

    private val VERSION_PY_RE = Regex("""__version__\s*=\s*['"]([0-9]{4}\.[0-9]{2}\.[0-9]{2}[^'"]*)['"]""")
    private val HLS_RES_RE = Regex("""RESOLUTION=(\d+)x(\d+)""")
    private val HLS_BW_RE = Regex("""(?:AVERAGE-)?BANDWIDTH=(\d+)""")
    private val HLS_GRP_RE = Regex("GROUP-ID=\"([^\"]+)\"")
    private val HLS_URI_RE = Regex("URI=\"([^\"]+)\"")
    private val HLS_AUD_GRP_RE = Regex("AUDIO=\"([^\"]+)\"")
    @Volatile private var cachedExecMethod: java.lang.reflect.Method? = null
    @Volatile private var cachedDestroyMethod: java.lang.reflect.Method? = null

    private fun destroyMethodOf(y: Any): java.lang.reflect.Method? =
        cachedDestroyMethod ?: runCatching { y.javaClass.getMethod("destroyProcessById", String::class.java) }
            .getOrNull()?.also { cachedDestroyMethod = it }

    private fun execMethodOf(y: Any): java.lang.reflect.Method =
        cachedExecMethod ?: y.javaClass.methods
            .filter { it.name == "execute" && it.parameterTypes.firstOrNull() == YoutubeDLRequest::class.java }
            .maxByOrNull { it.parameterTypes.size }
            ?.also { cachedExecMethod = it }
            ?: throw IllegalStateException("Downloader engine has no execute()")

    /** Reads the exact yt-dlp release string directly from the on-disk zipapp (`yt_dlp/version.py`) in ~2ms (0 Python spawn!). */
    fun readBinaryVersion(ctx: Context?): String? {
        val app = ctx?.applicationContext ?: appCtx ?: return null
        val f = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
        if (!f.isFile || f.length() < 100_000L) return null
        return runCatching {
            java.util.zip.ZipFile(f).use { z ->
                val e = z.getEntry("yt_dlp/version.py") ?: return@use null
                val txt = z.getInputStream(e).bufferedReader().use { it.readText() }
                VERSION_PY_RE.find(txt)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    /** True when the installed yt-dlp release is older than 2026.11.23 (causes YouTube SABR / tv / web_safari 403s). */
    private fun isStaleVersion(ver: String?): Boolean {
        val v = ver?.trim().orEmpty()
        if (v.isEmpty() || v == "?" || v == "bundled build") return true
        return v.startsWith("2024.") || v.startsWith("2025.") ||
            (v.startsWith("2026.") && v < "2026.11.23")
    }

    fun isInstalledVersionStale(ctx: Context): Boolean =
        isStaleVersion(readBinaryVersion(ctx) ?: installedVersion(ctx))

    // ── State shown (read-only) in Settings ──────────────────────────────────
    var engineVersion by mutableStateOf("")

    /** True while a manual or automatic update is running (drives the "Update now" row). */
    var updating by mutableStateOf(false)
        private set

    /** Result of the last update attempt as one short line: "", "Checking…", "Up to date", ... */
    var updateStatus by mutableStateOf("")
        private set

    /** Time (ms) of the last successful update check, 0 = never. */
    var lastChecked by mutableLongStateOf(0L)
        private set

    /** Why the engine cannot start on this phone ("" = no known problem). Shown in Settings. */
    var engineProblem by mutableStateOf("")
        private set

    /** True while the engine files are being unpacked again. */
    var repairing by mutableStateOf(false)
        private set

    // ── Reflection adapter ───────────────────────────────────────────────────
    private fun singleton(cls: Class<*>): Any {
        runCatching { cls.getMethod("getInstance").invoke(null) }.getOrNull()?.let { return it }
        runCatching { cls.getField("INSTANCE").get(null) }.getOrNull()?.let { return it }
        // shrunk / renamed builds: any static field or static no-arg method of the class' own type
        cls.declaredFields.firstOrNull { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == cls }?.let { f ->
            f.isAccessible = true
            f.get(null)?.let { return it }
        }
        cls.declaredMethods.firstOrNull {
            java.lang.reflect.Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == cls
        }?.let { m ->
            m.isAccessible = true
            m.invoke(null)?.let { return it }
        }
        return cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
    }

    private inline fun <T> unwrap(block: () -> T): T =
        try {
            block()
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }

    private fun yt(): Any = singleton(Class.forName(YT_CLASS))

    /** Unpacks Python / yt-dlp / ffmpeg on first use. Safe to call many times and from any thread. */
    fun ensureReady(ctx: Context) {
        if (ready) return
        synchronized(lock) {
            if (ready) return
            try {
                val app = ctx.applicationContext
                appCtx = app
                val y = yt()
                unwrap { y.javaClass.getMethod("init", Context::class.java).invoke(y, app) }
                runCatching {
                    val f = singleton(Class.forName(FF_CLASS))
                    unwrap { f.javaClass.getMethod("init", Context::class.java).invoke(f, app) }
                }
                ready = true
                engineVersion = installedVersion(app)
                AppLog.info("Engine", "ready ver=$engineVersion qjs=${findQuickJsPath(app) != null}")
            } catch (e: Throwable) {
                AppLog.error("Engine", "init failed", e)
                throw IllegalStateException(
                    "The downloader engine could not start on this device (${e.message ?: e.javaClass.simpleName})"
                )
            }
        }
    }

    /** Reads the installed yt-dlp version for the Settings card (also moves old installs to Stable). */
    fun loadState(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // v19/v20 could track the nightly channel. From now on only Stable is used: force one check
        // so a nightly build that is still installed gets replaced by the stable release.
        if (!prefs.getBoolean(KEY_STABLE_ONLY, false)) {
            prefs.edit().putBoolean(KEY_STABLE_ONLY, true).putLong(KEY_LAST_UPDATE, 0L).apply()
        }
        engineVersion = installedVersion(ctx)
        lastChecked = prefs.getLong(KEY_LAST_UPDATE, 0L)
        if (activeDownloads.get() == 0 && updateStatus.startsWith("Busy")) {
            updateStatus = ""
        }
    }

    /** Automatic background updates (every 6 h). On by default; "Update now" always works. */
    fun autoUpdate(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_UPDATE, true)

    /**
     * Manual update ("Update now" in Settings). Runs on its own thread, refuses to swap the engine
     * while a download is using it, and reports "updated", "current", "busy" or "failed" on the
     * main thread through [onDone].
     */
    fun updateNow(ctx: Context, onDone: (String) -> Unit) {
        if (updating) return
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (activeDownloads.get() > 0) {
            updateStatus = "Busy · finish downloads first"
            main.post { onDone("busy") }
            return
        }
        updating = true
        updateStatus = "Checking…"
        Thread {
            // Cancel any silent background prefetch/resolve lookup so manual Update succeeds immediately!
            if (running.get() > 0 && activeDownloads.get() == 0) {
                cancelBackgroundLookups()
                var wait = 0
                while (running.get() > 0 && activeDownloads.get() == 0 && wait++ < 25) Thread.sleep(100)
            }
            val res = try { swapEngine(app) } catch (_: Throwable) { null }
            if (res != null && res != BUSY) {
                val now = System.currentTimeMillis()
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_UPDATE, now).apply()
                lastChecked = now
            }
            engineVersion = installedVersion(app)
            updateStatus = when (res) {
                "updated" -> "Updated"
                "current" -> "Up to date"
                BUSY -> "Busy · finish downloads first"
                else -> "Couldn't update · check your connection"
            }
            updating = false
            main.post { onDone(res ?: "failed") }
        }.apply { name = "aurex-ytdlp-update"; isDaemon = true }.start()
    }

    /**
     * Called when "Video download" is switched off: nothing may stay in memory for a feature that is
     * not in use. Running processes are stopped by the caller (DownloadManager.pauseVideo); this
     * drops the looked-up stream links.
     */
    fun release() {
        resolveCache.clear()
        updateStatus = ""
    }

    /** Exact installed yt-dlp release version (reads directly from the on-disk binary first so it is never stale/wrong). */
    fun installedVersion(ctx: Context): String {
        readBinaryVersion(ctx)?.let { return it }
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DIRECT_TAG, null)?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val y = yt()
            val m = y.javaClass.getMethod("version", Context::class.java)
            unwrap { m.invoke(y, ctx.applicationContext) } as? String
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "bundled build"
    }

    /**
     * Warm-up + yt-dlp update. Sites change constantly and the copy that ships inside the app is
     * months old, so the newest STABLE yt-dlp is pulled on first start and then every 6 hours.
     * Downloads wait for this check ([awaitWarm]) so they never run on a stale extractor.
     */
    fun warmUpAsync(ctx: Context) {
        Thread {
            try {
                ensureReady(ctx)
                loadState(ctx)
            } catch (_: Throwable) {
            } finally {
                warmDone.countDown()
            }
            runCatching { checkForUpdate(ctx) }
        }.apply { name = "aurex-ytdlp-warmup"; isDaemon = true }.start()
    }

    /** Pulls the newest STABLE yt-dlp when the last check is older than [UPDATE_EVERY_MS]. */
    private fun checkForUpdate(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_AUTO_UPDATE, true)) return     // manual updates only
        val last = prefs.getLong(KEY_LAST_UPDATE, 0L)
        val curVer = installedVersion(ctx)
        if (!isStaleVersion(curVer) && System.currentTimeMillis() - last <= UPDATE_EVERY_MS) return
        if (running.get() > 0 || updating) {
            // e.g. a page lookup is running: try again the moment the engine is idle instead of
            // staying on the old build until the next app start
            updatePending = true
            return
        }
        val r = swapEngine(ctx)
        if (r != null && r != BUSY) {
            val now = System.currentTimeMillis()
            prefs.edit().putLong(KEY_LAST_UPDATE, now).apply()
            lastChecked = now
        }
        engineVersion = installedVersion(ctx)
    }

    /**
     * Replaces the engine, but only while no yt-dlp process is alive (swapping the file under a running
     * Python process makes it crash half way through a download). New processes wait in
     * [waitWhileSwapping] until this is over. Returns "updated", "current", [BUSY] or null (failed).
     */
    private fun swapEngine(ctx: Context): String? {
        swapping = true
        try {
            if (running.get() > 0) return BUSY
            return updateInternal(ctx)
        } finally {
            swapping = false
        }
    }

    /** Called by every yt-dlp run right after it registered itself in [running]. */
    private fun waitWhileSwapping() {
        var n = 0
        while (swapping && n++ < 40) Thread.sleep(100)
    }

    /** Queues a silent background engine update AFTER active downloads finish — NEVER blocks an active download! */
    fun scheduleBackgroundUpdate(ctx: Context) {
        appCtx = ctx.applicationContext
        if (updatedThisSession || updateTries >= 2 || updating || !autoUpdate(ctx)) return
        updatePending = true
        if (running.get() == 0) runPendingUpdate()
    }

    /** Runs the update that [updateOnce] had to postpone, as soon as the last yt-dlp process ends. */
    private fun runPendingUpdate() {
        if (!updatePending || updating || updatedThisSession || updateTries >= 2) return
        val c = appCtx ?: return
        updatePending = false
        Thread { runCatching { updateOnce(c) } }
            .apply { name = "aurex-ytdlp-pending"; isDaemon = true }.start()
    }

    /** Blocks (bounded) until the start-up update check is over. */
    fun awaitWarm(timeoutMs: Long = 25_000L) {
        runCatching { warmDone.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /**
     * Pulls the newest STABLE yt-dlp. Returns "updated", "current", or null when it failed.
     * The library's updater goes first; when it fails (GitHub's API refuses shared mobile IPs after a
     * few calls, so it often fails with no visible reason) the release file is fetched directly.
     */
    private fun updateInternal(ctx: Context): String? {
        val r = updateInternalImpl(ctx)
        val ver = readBinaryVersion(ctx) ?: installedVersion(ctx)
        engineVersion = ver
        AppLog.info("Engine", "update result=$r ver=$ver")
        return r
    }

    private fun updateInternalImpl(ctx: Context): String? {
        val viaLibrary = updateViaLibrary(ctx)
        val realAfterLib = readBinaryVersion(ctx)
        if (viaLibrary != null && !isStaleVersion(realAfterLib)) {
            ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_DIRECT_TAG).apply()
            return viaLibrary
        }
        if (viaLibrary != null && isStaleVersion(realAfterLib)) {
            AppLog.warn("Engine", "library update returned $viaLibrary but binary is still stale ($realAfterLib) -> direct update")
        }
        return updateDirect(ctx)
    }

    private val updateHttp: okhttp3.OkHttpClient by lazy {
        OkHttpStreamDataSource.apiClient.newBuilder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(75, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Bulletproof OkHttp direct updater: resolves the latest yt-dlp stable release tag & zipapp directly
     * from GitHub CDN (no API rate limit), with GitHub Releases API fallback, atomic swap, and full logging.
     */
    private fun updateDirect(ctx: Context): String? {
        val app = ctx.applicationContext
        runCatching { ensureReady(app) }
        val target = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
        val dir = target.parentFile ?: return null
        if (!dir.exists()) dir.mkdirs()
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tmp = File(dir, "yt-dlp.download")
        val ua = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        fun downloadFromUrl(dlUrl: String, knownTag: String?): String? {
            val req = okhttp3.Request.Builder().url(dlUrl).header("User-Agent", ua).get().build()
            updateHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLog.warn("Engine", "direct download HTTP ${resp.code} for $dlUrl")
                    return null
                }
                val finalUrl = resp.request.url.toString()
                val tag = knownTag ?: GH_TAG_RE.find(finalUrl)?.groupValues?.get(1)
                val body = resp.body ?: return null
                body.byteStream().use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
                val head = ByteArray(2)
                val got = tmp.inputStream().use { it.read(head) }
                val looksRight = got == 2 &&
                    ((head[0] == '#'.code.toByte() && head[1] == '!'.code.toByte()) ||
                        (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()))
                if (!looksRight || tmp.length() < 1_000_000L) {
                    AppLog.warn("Engine", "direct download invalid artifact len=${tmp.length()} looksRight=$looksRight")
                    return null
                }
                if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true)
                runCatching { target.setExecutable(true, false) }
                if (tag != null) prefs.edit().putString(KEY_DIRECT_TAG, tag).apply()
                AppLog.info("Engine", "direct updated yt-dlp -> ${tag ?: "latest"} (${target.length() / 1024} KB)")
                return "updated"
            }
        }

        return try {
            // Step 1: fast non-redirect probe on /releases/latest/download/yt-dlp to read tag without downloading if already current
            val noRedirClient = updateHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()
            var directLoc: String? = null
            var detectedTag: String? = null
            runCatching {
                val hReq = okhttp3.Request.Builder().url(DIRECT_URL).header("User-Agent", ua).head().build()
                noRedirClient.newCall(hReq).execute().use { r ->
                    val loc = r.header("Location")
                    if (!loc.isNullOrBlank()) {
                        directLoc = if (loc.startsWith("http", true)) loc else "https://github.com$loc"
                        detectedTag = GH_TAG_RE.find(directLoc.orEmpty())?.groupValues?.get(1)
                    }
                }
            }
            val diskVer = readBinaryVersion(app)
            if (detectedTag != null && detectedTag == diskVer && !isStaleVersion(diskVer) && target.isFile && target.length() >= 1_000_000L) {
                prefs.edit().putString(KEY_DIRECT_TAG, detectedTag).apply()
                return "current"
            }
            downloadFromUrl(directLoc ?: DIRECT_URL, detectedTag)?.let { return it }

            // Step 2: GitHub Releases API fallback (extracts exact browser_download_url for `yt-dlp`)
            val apiReq = okhttp3.Request.Builder()
                .url("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
                .header("User-Agent", ua)
                .header("Accept", "application/vnd.github+json")
                .get()
                .build()
            updateHttp.newCall(apiReq).execute().use { ar ->
                if (!ar.isSuccessful) {
                    AppLog.warn("Engine", "github api HTTP ${ar.code}")
                    return null
                }
                val json = org.json.JSONObject(ar.body?.string().orEmpty())
                val apiTag = json.optString("tag_name").takeIf { it.isNotBlank() }
                if (apiTag != null && apiTag == diskVer && !isStaleVersion(diskVer) && target.isFile && target.length() >= 1_000_000L) {
                    prefs.edit().putString(KEY_DIRECT_TAG, apiTag).apply()
                    return "current"
                }
                val assets = json.optJSONArray("assets") ?: return null
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    if (a.optString("name") == "yt-dlp") {
                        val dl = a.optString("browser_download_url")
                        if (dl.startsWith("http", true)) return downloadFromUrl(dl, apiTag)
                    }
                }
                null
            }
        } catch (e: Throwable) {
            AppLog.warn("Engine", "direct update error: ${e.javaClass.simpleName}: ${e.message?.take(200)}")
            null
        } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun updateViaLibrary(ctx: Context): String? {
        return try {
            ensureReady(ctx)
            val y = yt()
            // Prefer the overload that takes the channel; fall back to the shorter ones (the library
            // updates the stable channel by default).
            val candidates = y.javaClass.methods.filter { it.name == "updateYoutubeDL" }
                .sortedByDescending { it.parameterTypes.size }
            if (candidates.isEmpty()) error("update is not available")
            var last: Throwable? = null
            for (m in candidates) {
                val args = Array<Any?>(m.parameterTypes.size) { null }
                var usable = true
                m.parameterTypes.forEachIndexed { i, t ->
                    if (Context::class.java.isAssignableFrom(t)) {
                        args[i] = ctx.applicationContext
                    } else {
                        args[i] = stableChannel(t)
                        if (args[i] == null) usable = false
                    }
                }
                if (!usable) continue
                try {
                    val resStr = unwrap { m.invoke(y, *args) }?.toString()
                    return when (resStr) {
                        "ALREADY_UP_TO_DATE" -> "current"
                        "DONE" -> "updated"
                        else -> null
                    }
                } catch (e: Throwable) {
                    last = e
                }
            }
            throw last ?: IllegalStateException("update failed")
        } catch (e: Throwable) {
            AppLog.warn("Engine", "library update failed: ${e.javaClass.simpleName}: ${e.message?.take(180)}")
            null
        }
    }

    /**
     * A forced update, used when an extractor looks outdated (stable releases only). Returns true
     * only when a NEWER engine was installed, i.e. when repeating the failed attempt makes sense.
     * Called after the failed yt-dlp run has ended, so any process still counted belongs to another
     * download: the update is then postponed until it ends ([runPendingUpdate]).
     */
    fun updateOnce(ctx: Context, force: Boolean = false): Boolean {
        val stale = isInstalledVersionStale(ctx)
        if (!force && !stale && (updatedThisSession || updateTries >= 2)) return false
        if (force && updateTries >= 4) return false
        if (!force && !autoUpdate(ctx)) return false     // the user chose manual updates only
        if (updating) return false
        updateTries++
        val r = swapEngine(ctx)
        if (r == BUSY) {
            updateTries--
            updatePending = true
            return false
        }
        if (r != null) {
            updatedThisSession = true
            val now = System.currentTimeMillis()
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_UPDATE, now).apply()
            lastChecked = now
            engineVersion = installedVersion(ctx)
        }
        return r == "updated"
    }

    /** The library's "stable" channel constant (its spelling differs between releases). */
    private fun stableChannel(type: Class<*>): Any? {
        runCatching { return type.getField("_STABLE").get(null) }
        runCatching { return singleton(Class.forName(type.name + "\$STABLE")) }
        runCatching { return type.getField("STABLE").get(null) }
        return null
    }

    /**
     * One plain `--version` run WITHOUT automatic repair, for the bug log: returns what the engine printed,
     * or the complete error text (so a linker message is never cut short).
     */
    fun probe(ctx: Context): String = try {
        ensureReady(ctx)
        val req = YoutubeDLRequest("https://example.com/")
        req.addOption("--version")
        val r = executeRawOnce(req, "aurex-probe-" + System.nanoTime()) { _, _, _ -> }
        val out = runCatching { r?.javaClass?.getMethod("getOut")?.invoke(r) as? String }.getOrNull().orEmpty()
        "OK · yt-dlp " + out.trim().take(60)
    } catch (e: Throwable) {
        "FAILED · " + e.javaClass.simpleName + ": " + (e.message ?: e.cause?.message ?: "").take(2500)
    }

    // ── Self-repair ──────────────────────────────────────────────────────────
    // "CANNOT LINK EXECUTABLE ..." means Android's linker could not start the bundled Python / ffmpeg
    // (typically: a library of the unpacked engine is missing or unreadable on that phone). The unpacked
    // copy lives in the app's private folder and is only ever unpacked once, so a damaged copy stays
    // damaged forever. Wiping it and unpacking again fixes that; the failed call is then repeated once.
    private val repairLock = Any()
    @Volatile private var repairGen = 0
    @Volatile private var autoRepairs = 0

    fun isLinkError(message: String?): Boolean =
        message?.contains("cannot link executable", ignoreCase = true) == true

    /** Sets the library's own "already initialised" flag back so its init() unpacks again. */
    private fun resetLibraryInit(className: String): Boolean = try {
        val c = Class.forName(className)
        val f = c.declaredFields.firstOrNull { it.name == "initialized" }
        if (f == null) false else {
            f.isAccessible = true
            val inst: Any? = if (java.lang.reflect.Modifier.isStatic(f.modifiers)) null else singleton(c)
            f.setBoolean(inst, false)
            true
        }
    } catch (_: Throwable) {
        false
    }

    /**
     * Deletes the unpacked Python / ffmpeg packages and unpacks them again.
     * [seenGen] = the repair generation the failing call started under: when another thread has already
     * repaired since, nothing is repeated and the caller just retries. [force] = manual repair from Settings.
     * Returns true when the engine was (or just got) rebuilt, so the failed call can be repeated.
     */
    private fun repairEngine(seenGen: Int, force: Boolean = false): Boolean {
        val app = appCtx ?: return false
        return synchronized(repairLock) {
            if (!force && repairGen != seenGen) return@synchronized true
            repairing = true
            val ok = try {
                rebuildEngine(app)
            } catch (e: Throwable) {
                engineProblem = friendlyError(e.message)
                false
            } finally {
                swapping = false
                repairing = false
            }
            if (ok) repairGen++
            AppLog.info("Engine", "repair finished ok=$ok")
            ok
        }
    }

    /** Compares two yt-dlp date tags (e.g. "2026.12.06" > "2025.11.12"). */
    private fun isNewerVersion(candidate: String?, baseline: String?): Boolean {
        val c = candidate?.trim().orEmpty()
        if (c.isEmpty() || c == "?" || c == "bundled build") return false
        val b = baseline?.trim().orEmpty()
        if (b.isEmpty() || b == "?" || b == "bundled build") return true
        return c > b
    }

    private fun looksLikeValidYtDlp(f: File): Boolean {
        if (!f.isFile || f.length() < 1_000_000L) return false
        return runCatching {
            val head = ByteArray(2)
            val got = f.inputStream().use { it.read(head) }
            got == 2 && (
                (head[0] == '#'.code.toByte() && head[1] == '!'.code.toByte()) ||
                    (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte())
            )
        }.getOrDefault(false)
    }

    private fun rebuildEngine(app: Context): Boolean {
        if (activeDownloads.get() > 0) return false
        if (running.get() > 0) cancelBackgroundLookups()
        // Wait briefly for cancelled lookups to exit cleanly before wiping packages.
        var n = 0
        while (running.get() > 0 && n++ < 35) Thread.sleep(100)
        swapping = true
        if (running.get() > 0) return false
        val backupFile = File(app.cacheDir, "ytdlp-repair-backup")
        var backupVer: String? = null
        try {
            synchronized(lock) {
                val ytBin = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
                // 1. Preserve any valid, non-stale updated yt-dlp binary BEFORE wiping packages!
                //    This guarantees Repair Engine NEVER rolls back an updated 2026.x yt-dlp to bundled 2025.11.12 (even offline!).
                val prevVer = readBinaryVersion(app)
                if (looksLikeValidYtDlp(ytBin) && !isStaleVersion(prevVer)) {
                    runCatching {
                        ytBin.copyTo(backupFile, overwrite = true)
                        if (looksLikeValidYtDlp(backupFile)) backupVer = prevVer
                    }
                }

                // 2. Cleanly wipe and re-unpack Python + FFmpeg + library metadata
                val pkgRoot = File(app.noBackupFilesDir, "youtubedl-android/packages")
                pkgRoot.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
                val ytRoot = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp")
                ytRoot.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
                runCatching {
                    app.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE).edit().clear().apply()
                }
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove(KEY_DIRECT_TAG).putLong(KEY_LAST_UPDATE, 0L).apply()

                val resetOk = resetLibraryInit(YT_CLASS)
                resetLibraryInit(FF_CLASS)
                ready = false
                if (!resetOk) {
                    engineProblem = "Engine files were reset. Close Aurex completely, open it again and retry."
                    return false
                }
                ensureReady(app)

                // 3. Restore backed-up updated yt-dlp immediately if it is newer than the freshly unpacked bundled copy!
                val unpackedVer = readBinaryVersion(app)
                val savedVer = backupVer
                if (savedVer != null && backupFile.isFile && isNewerVersion(savedVer, unpackedVer)) {
                    runCatching {
                        ytBin.parentFile?.mkdirs()
                        backupFile.copyTo(ytBin, overwrite = true)
                        ytBin.setExecutable(true, false)
                        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putString(KEY_DIRECT_TAG, savedVer).apply()
                        AppLog.info("Engine", "repair preserved updated yt-dlp $savedVer (skipped bundled $unpackedVer)")
                    }
                }

                // 4. Reset session update guards & check for an even newer stable release online
                updatedThisSession = false
                updateTries = 0
                jsRuntimeUnsupported = false
                resolveCache.clear()
                runCatching { updateInternal(app) }
                engineVersion = installedVersion(app)
                engineProblem = ""
            }
            return true
        } finally {
            runCatching { backupFile.delete() }
        }
    }

    /** "Repair engine" in Settings. [onDone] gets true / false on the main thread. */
    fun repairNow(ctx: Context, onDone: (Boolean) -> Unit) {
        if (repairing || updating) return
        appCtx = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (activeDownloads.get() > 0) {
            main.post { onDone(false) }
            return
        }
        Thread {
            val ok = try { repairEngine(repairGen, force = true) } catch (_: Throwable) { false }
            if (ok) engineProblem = ""
            main.post { onDone(ok) }
        }.apply { name = "aurex-ytdlp-repair"; isDaemon = true }.start()
    }

    /** Runs [block]; when the engine cannot be linked it is repaired and [block] is repeated once. */
    private inline fun <T> withRepair(block: () -> T): T {
        val gen = repairGen
        try {
            return block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!isLinkError(e.message) && !isLinkError(e.cause?.message)) throw e
            if (autoRepairs >= 3) throw e
            autoRepairs++
            AppLog.warn("Engine", "link error, repairing (try $autoRepairs): " + (e.message ?: e.cause?.message ?: "").take(800))
            if (!repairEngine(gen)) {
                AppLog.warn("Engine", "repair did not finish")
                engineProblem = friendlyError(e.message ?: e.cause?.message)
                throw e
            }
            try {
                val r = block()
                engineProblem = ""
                return r
            } catch (e2: CancellationException) {
                throw e2
            } catch (e2: Throwable) {
                if (isLinkError(e2.message) || isLinkError(e2.cause?.message)) {
                    engineProblem = friendlyError(e2.message ?: e2.cause?.message)
                }
                throw e2
            }
        }
    }

    fun cancel(id: Int) {
        runCatching {
            val y = yt()
            destroyMethodOf(y)?.invoke(y, processId(id))
        }
    }

    fun processId(id: Int) = "aurex-$id"

    /**
     * Runs one download and blocks until it finishes. [onLine] gets (percent, eta seconds, raw line)
     * for every line yt-dlp prints. Throws [CancellationException] when [cancel] killed the process.
     */
    fun execute(req: YoutubeDLRequest, processId: String, onLine: (Float, Long, String) -> Unit) {
        withRepair { executeInternal(req, processId, isDownload = true, onLine = onLine) }
    }

    fun executeRaw(req: YoutubeDLRequest, processId: String, onLine: (Float, Long, String) -> Unit): Any? =
        withRepair { executeRawOnce(req, processId, onLine) }

    private fun executeRawOnce(req: YoutubeDLRequest, processId: String, onLine: (Float, Long, String) -> Unit): Any? =
        executeInternal(req, processId, isDownload = false, onLine = onLine)

    private fun executeInternal(
        req: YoutubeDLRequest,
        processId: String,
        isDownload: Boolean,
        onLine: (Float, Long, String) -> Unit
    ): Any? {
        val y = yt()
        val m = execMethodOf(y)
        val args = Array<Any?>(m.parameterTypes.size) { null }
        args[0] = req
        m.parameterTypes.forEachIndexed { i, t ->
            if (i == 0) return@forEachIndexed
            args[i] = when {
                t == String::class.java -> processId
                t == java.lang.Boolean.TYPE || t == java.lang.Boolean::class.java -> false
                t.name == "kotlin.jvm.functions.Function3" ->
                    object : Function3<Float, Long, String, Unit> {
                        override fun invoke(p1: Float, p2: Long, p3: String) = onLine(p1, p2, p3)
                    }
                t.isInterface -> Proxy.newProxyInstance(t.classLoader, arrayOf(t)) { _, method, a ->
                    if (method.name == "onProgressUpdate") {
                        val p = (a?.getOrNull(0) as? Number)?.toFloat() ?: 0f
                        val e = (a?.getOrNull(1) as? Number)?.toLong() ?: -1L
                        val line = (a?.getOrNull(2) as? String).orEmpty()
                        onLine(p, e, line)
                    }
                    null
                }
                else -> null
            }
        }
        if (isDownload) activeDownloads.incrementAndGet() else activeLookups.add(processId)
        running.incrementAndGet()
        try {
            waitWhileSwapping()
            return unwrap { m.invoke(y, *args) }
        } catch (e: Throwable) {
            if (e.javaClass.simpleName.contains("Cancel", ignoreCase = true) || e is InterruptedException) {
                throw CancellationException("download cancelled")
            }
            val em = e.message.orEmpty()
            if (em.contains("no such option: --js-runtimes", true) || em.contains("no such option: --remote-components", true)) {
                jsRuntimeUnsupported = true
            }
            AppLog.warn("yt-dlp", "run failed [$processId]: " + (e.message ?: e.javaClass.simpleName).take(700))
            throw e
        } finally {
            if (isDownload) {
                if (activeDownloads.decrementAndGet() == 0 && updateStatus.startsWith("Busy")) updateStatus = ""
            } else {
                activeLookups.remove(processId)
            }
            if (running.decrementAndGet() == 0) runPendingUpdate()
        }
    }

    /** One selectable quality: a muxed stream, or a video-only stream paired with the best audio. */
    class StreamChoice(
        val label: String,
        val height: Int,
        val video: String,
        val audio: String?,
        val vHeaders: Map<String, String> = emptyMap(),
        val aHeaders: Map<String, String> = emptyMap(),
        /** True when video (+ audio) can be joined into a plain MP4 without the full engine. */
        val mp4Safe: Boolean = false,
        val sizeBytes: Long = 0L,
        /** An HLS rendition (muxed, plays in the built-in player; never used by the fast MP4 downloader). */
        val hls: Boolean = false,
        /** VP9 + Opus (SDR): joined natively into a .webm, so 1440p / 4K / 8K also use the fast parallel path. */
        val webmSafe: Boolean = false,
        val vcodec: String = "",
        /** Real picture size / frame rate (0 = unknown): needed to judge ultra-wide / portrait 4K and 4K60 decoding. */
        val width: Int = 0,
        val fps: Int = 0,
        /** Exact byte lengths reported by server (`filesize` JSON field, > 0 = skip probeSize RTT!). */
        val vExactBytes: Long = -1L,
        val aExactBytes: Long = -1L
    )

    /** One selectable audio track (e.g. YouTube multi-language dubbed / original audio). */
    class AudioTrackOption(
        val id: String,
        val label: String,
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val isDefault: Boolean = false
    )

    /** [heights] = every video height the site offers (any protocol), for the quality picker. */
    class ResolvedMedia(
        val title: String,
        val choices: List<StreamChoice>,
        val userAgent: String?,
        val heights: List<Int> = emptyList(),
        val sizeByHeight: Map<Int, Long> = emptyMap(),
        val durationSec: Double = 0.0,
        val audioBytes: Long = 0L,
        /** Heights (>= 1080) that also exist as an HDR stream. */
        val hdrHeights: List<Int> = emptyList(),
        /** Direct M4A/AAC audio stream URL & headers when available (enables 1-sec native Ghost M4A download!). */
        val directM4aUrl: String? = null,
        val directM4aHeaders: Map<String, String> = emptyMap(),
        val directM4aExactBytes: Long = -1L,
        val bestAudioExt: String = "",
        val audioBitrateKbps: Double = 0.0,
        /** Selectable multi-language audio tracks (populated when YouTube video offers > 1 track). */
        val audioTracks: List<AudioTrackOption> = emptyList(),
        /** Selectable online subtitle / caption tracks (manual + auto-generated across YouTube, adult & video sites). */
        val subtitles: List<Subtitles.SubtitleOption> = emptyList()
    )

    /** Accurate final file-size prediction for M4A / MP3 audio downloads (never uses video size!). */
    fun predictAudioBytes(media: ResolvedMedia, quality: YtQuality): Long {
        val dur = media.durationSec
        return when (quality) {
            YtQuality.M4A -> {
                if (media.directM4aExactBytes > 0L) media.directM4aExactBytes
                else if (media.audioBytes > 0L) media.audioBytes
                else if (dur > 0.0) {
                    val kbps = media.audioBitrateKbps.takeIf { it in 32.0..512.0 } ?: 128.0
                    (dur * kbps * 1000.0 / 8.0).toLong()
                } else 0L
            }
            YtQuality.MP3 -> {
                if (media.bestAudioExt.equals("mp3", ignoreCase = true) && media.audioBytes > 0L) {
                    media.audioBytes
                } else if (dur > 0.0) {
                    // Matches `--audio-quality 192K` target bitrate + ~1.5% MP3/ID3 framing overhead
                    (dur * 192_000.0 / 8.0 * 1.015).toLong()
                } else media.audioBytes.coerceAtLeast(0L)
            }
            else -> media.audioBytes.coerceAtLeast(0L)
        }
    }

    private class Cached(val at: Long, val media: ResolvedMedia)
    private val resolveCache = java.util.concurrent.ConcurrentHashMap<String, Cached>()
    private val resolveInflight =
        java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.FutureTask<ResolvedMedia>>()
    private const val RESOLVE_TTL_MS = 20L * 60L * 1000L

    /** Frees in-memory resolved stream entries under memory pressure or cache cleanup. */
    fun trimCache(aggressive: Boolean = false) {
        if (aggressive) {
            resolveCache.clear()
            return
        }
        val cutoff = System.currentTimeMillis() - RESOLVE_TTL_MS
        resolveCache.entries.removeIf { it.value.at < cutoff }
        while (resolveCache.size > 8) {
            val oldest = resolveCache.entries.minByOrNull { it.value.at }?.key ?: break
            resolveCache.remove(oldest)
        }
    }

    /**
     * [resolveStreams] with a cache and de-duplication: the player, the quality picker and the
     * downloader all ask for the same page, so only the first one pays for the lookup. Signed
     * links stay valid for hours; 20 minutes is a safe reuse window.
     */
    fun resolveCached(ctx: Context, pageUrl: String, cookieHeader: String?, forceYtDlp: Boolean = false): ResolvedMedia {
        val now = System.currentTimeMillis()
        if (!forceYtDlp) {
            resolveCache[pageUrl]?.let {
                if (now - it.at < RESOLVE_TTL_MS && (!isYoutubeUrl(pageUrl) || it.media.heights.isNotEmpty())) return it.media
            }
        }
        val task = java.util.concurrent.FutureTask<ResolvedMedia> { resolveStreams(ctx, pageUrl, cookieHeader, forceYtDlp = forceYtDlp) }
        val existing = resolveInflight.putIfAbsent(pageUrl, task)
        val use = existing ?: task
        if (existing == null) use.run()
        try {
            val media = use.get()
            if (resolveCache.size >= 24) {
                resolveCache.entries.minByOrNull { it.value.at }?.key?.let { resolveCache.remove(it) }
            }
            if (!isYoutubeUrl(pageUrl) || media.heights.isNotEmpty()) {
                resolveCache[pageUrl] = Cached(System.currentTimeMillis(), media)
            }
            return media
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        } finally {
            if (existing == null) resolveInflight.remove(pageUrl)
        }
    }

    private val prefetchExec: java.util.concurrent.ThreadPoolExecutor by lazy {
        java.util.concurrent.ThreadPoolExecutor(
            2, 2, 30L, java.util.concurrent.TimeUnit.SECONDS,
            java.util.concurrent.LinkedBlockingQueue(8),
            java.util.concurrent.ThreadFactory { r ->
                Thread(r, "aurex-prefetch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }
            },
            java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy()
        ).apply { allowCoreThreadTimeOut(true) }
    }

    /** Looks the page up in the background (bounded 2-thread pool) so Play / Download opens instantly. */
    fun prefetch(ctx: Context, pageUrl: String, cookieHeader: String?) {
        val fresh = resolveCache[pageUrl]?.let { System.currentTimeMillis() - it.at < RESOLVE_TTL_MS } == true
        if (fresh || resolveInflight.containsKey(pageUrl)) return
        val app = ctx.applicationContext
        runCatching {
            prefetchExec.execute { runCatching { resolveCached(app, pageUrl, cookieHeader) } }
        }
    }

    /** Forget a lookup whose links stopped working (expired / refused), so the next one is fresh. */
    fun invalidate(pageUrl: String) { resolveCache.remove(pageUrl) }

    fun peekCached(pageUrl: String): ResolvedMedia? =
        resolveCache[pageUrl]?.takeIf {
            System.currentTimeMillis() - it.at < RESOLVE_TTL_MS && (!isYoutubeUrl(pageUrl) || it.media.heights.isNotEmpty())
        }?.media

    /** If a background resolve for [pageUrl] is already in-flight, wait briefly (bounded) to reuse it instead of spawning a second process. */
    fun awaitInflightIfAny(pageUrl: String, timeoutMs: Long = 1_400L): ResolvedMedia? {
        peekCached(pageUrl)?.let { return it }
        val f = resolveInflight[pageUrl] ?: return null
        return runCatching { f.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
    }

    private fun headersOf(f: org.json.JSONObject, fallback: Map<String, String> = emptyMap()): Map<String, String> {
        val h = f.optJSONObject("http_headers")
        if (h == null && fallback.isEmpty()) return emptyMap()
        val m = LinkedHashMap<String, String>(fallback)
        h?.keys()?.forEach { k ->
            val v = h.optString(k)
            if (v.isNotBlank() && !k.equals("Accept-Encoding", true)) {
                m.keys.firstOrNull { it.equals(k, true) }?.let { old -> m.remove(old) }
                m[k] = v
            }
        }
        return m
    }

    /** Real size when the site gives one, else predicted from the bitrate and the duration. */
    private fun sizeOf(f: org.json.JSONObject, dur: Double = 0.0): Long {
        val a = f.optLong("filesize", 0L)
        if (a > 0) return a
        val b = f.optLong("filesize_approx", 0L)
        if (b > 0) return b
        val isAudioOnly = (f.str("vcodec") ?: "") == "none"
        val abr = f.optDouble("abr", 0.0).takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val tbr = f.optDouble("tbr", 0.0).takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val br = if (isAudioOnly && abr > 0.0) abr else if (tbr > 0.0) tbr else abr
        return if (br > 0.0 && dur > 0.0) (br * 1000.0 / 8.0 * dur).toLong() else 0L
    }

    private fun org.json.JSONObject.str(k: String): String? =
        if (!has(k) || isNull(k)) null else runCatching { getString(k) }.getOrNull()

    private fun isHdrFormat(f: org.json.JSONObject): Boolean {
        val dr = f.str("dynamic_range")
        return (dr != null && dr != "SDR") || (f.str("vcodec") ?: "").startsWith("vp09.02")
    }

    /**
     * True when this phone has a video decoder that accepts this stream's codec at its real size AND frame rate.
     * [hardwareOnly] = hardware decoders only (smooth, cool); false = software ones count too.
     */
    private fun deviceDecodes(f: org.json.JSONObject, hardwareOnly: Boolean = false): Boolean {
        val h = f.optInt("height", 0)
        val w = f.optInt("width", 0).takeIf { it > 0 } ?: (h * 16 / 9)
        return DeviceCaps.decodesRaw(f.str("vcodec").orEmpty(), w, h, f.optInt("fps", 0), hardwareOnly)
    }

    private fun codecScore(vc: String?): Int = when {
        vc == null -> 0
        vc.startsWith("avc1") || vc.startsWith("h264") -> 3   // hardware decoded everywhere
        vc.startsWith("vp09") || vc.startsWith("vp9") -> 2
        vc.startsWith("av01") -> 1
        else -> 0
    }

    /** True when a yt-dlp JSON response has at least one genuine video format (not just audio + mhtml storyboards). */
    private fun hasUsableVideoFormats(root: org.json.JSONObject): Boolean {
        val fs = root.optJSONArray("formats") ?: return false
        for (i in 0 until fs.length()) {
            val f = fs.optJSONObject(i) ?: continue
            if (f.str("ext") == "mhtml") continue
            val vc = f.str("vcodec")
            if (vc != "none" && f.optInt("height", 0) >= 144) return true
        }
        return false
    }

    /** True when a (non-live) YouTube answer is missing Full-HD adaptive video (e.g. 360p/720p-only or audio-only). */
    private fun ytLooksLimited(root: org.json.JSONObject): Boolean {
        val live = root.str("live_status")
        if (root.optBoolean("is_live", false) || live == "is_live" || live == "is_upcoming" || live == "post_live") return false
        val fs = root.optJSONArray("formats") ?: return true
        var maxH = 0
        for (i in 0 until fs.length()) {
            val f = fs.optJSONObject(i) ?: continue
            if (f.str("ext") == "mhtml") continue
            val vc = f.str("vcodec")
            val h = f.optInt("height", 0)
            if (vc != null && vc != "none" && h > maxH) maxH = h
        }
        return maxH < 1080
    }

    private fun maxFormatHeight(root: org.json.JSONObject): Int {
        val fs = root.optJSONArray("formats") ?: return 0
        var maxH = 0
        for (i in 0 until fs.length()) {
            val f = fs.optJSONObject(i) ?: continue
            if (f.str("ext") == "mhtml") continue
            val vc = f.str("vcodec")
            val h = f.optInt("height", 0)
            if (vc != null && vc != "none" && h > maxH) maxH = h
        }
        return maxH
    }

    /** Asks one additional PO-token-free YouTube client set when first pass lacked 1080p+ formats. */
    private fun lookupBetterYoutube(
        ctx: Context, pageUrl: String, cookieHeader: String?, first: org.json.JSONObject
    ): org.json.JSONObject {
        var best = first
        var bestH = maxFormatHeight(first)
        val r: org.json.JSONObject? = try {
            lookupJson(ctx, pageUrl, cookieHeader, "translated_subs", "tv,web_embedded,tv_samsung,visionos")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (isTerminalError(e.message)) throw e
            null
        }
        if (r != null) {
            val h = maxFormatHeight(r)
            if (h > bestH || (!hasUsableVideoFormats(best) && hasUsableVideoFormats(r))) {
                best = r
                bestH = h
            }
        }
        return best
    }

    /** One `-J` lookup of [pageUrl]; [ytSkip] = YouTube data to leave out (null for other sites). */
    private fun lookupJson(
        ctx: Context, pageUrl: String, cookieHeader: String?, ytSkip: String?, ytClients: String? = null, useYtCookies: Boolean = false
    ): org.json.JSONObject {
        val req = YoutubeDLRequest(enginePage(pageUrl))
        val isYt = isYoutubeUrl(pageUrl)
        req.addOption("-J")
        req.addOption("--ignore-no-formats-error")
        req.addOption("--no-playlist")
        req.addOption("--no-warnings")
        req.addOption("--socket-timeout", "10")
        val igLookup = isMetaUrl(pageUrl)
        req.addOption("--retries", if (igLookup) "1" else "2")
        req.addOption("--extractor-retries", if (igLookup) "0" else "1")   // Instagram: one look, no hammering
        // YouTube: always --force-ipv4 so signed googlevideo.com URLs match StreamDns IPv4 (eliminates IPv6/IPv4 mismatch 403s!).
        if (isYt) req.addOption("--force-ipv4")
        attachYoutubeJsRuntime(ctx, req, pageUrl)
        if (ytSkip != null) {
            req.addOption("--extractor-args", "youtube:skip=$ytSkip" + (if (ytClients != null) ";player_client=$ytClients" else ""))
        }
        // Public YouTube lookups run COOKIE-LESS so cached stream links are never bound to rotated WebView sessions (major 403 fix!).
        val effCookies = if (isYt && !useYtCookies) null else cookieHeader
        val cookieFile = writeCookies(ctx, (System.nanoTime() and 0x3fffffffL).toInt(), pageUrl, effCookies)
        cookieFile?.let { req.addOption("--cookies", it.absolutePath) }
        val response = try {
            executeRaw(req, "aurex-resolve-" + System.nanoTime()) { _, _, _ -> }
        } finally {
            cookieFile?.delete()
        }
        val out = runCatching { response?.javaClass?.getMethod("getOut")?.invoke(response) as? String }
            .getOrNull().orEmpty()
        val start = out.indexOf('{')
        if (start < 0) throw IllegalStateException(friendlyError(out))
        return org.json.JSONObject(out.substring(start))
    }

    /**
     * Asks the internal engine for the REAL stream links of a page (YouTube, Instagram, X ...), so the
     * built-in player never has to guess from throttled / signed / chunked CDN requests it sniffed.
     * Blocks: call from a background thread.
     */
    /**
     * Fast (~300ms) native YouTube Innertube direct stream resolver (no Python/yt-dlp boot required):
     * tries ANDROID_VR -> IOS -> ANDROID -> TVHTML5_SIMPLY_EMBEDDED_PLAYER and returns playable
     * `StreamChoice`s (adaptive video+audio, muxed MP4, or HLS manifest) + captions!
     */
    private class YtClientSpec(val name: String, val id: String, val version: String, val ua: String, val isTvEmbed: Boolean = false)

    private val fastDirectHttp: okhttp3.OkHttpClient by lazy {
        OkHttpStreamDataSource.apiClient.newBuilder()
            .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private val probePool: java.util.concurrent.ExecutorService by lazy {
        java.util.concurrent.Executors.newFixedThreadPool(3) { r ->
            Thread(r, "aurex-yt-probe").apply { isDaemon = true }
        }
    }

    fun resolveYoutubeDirect(pageUrl: String, wantHeight: Int = 0): ResolvedMedia? {
        val vid = YtThumb.idOf(pageUrl) ?: return null
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val devLang = java.util.Locale.getDefault().language.lowercase(java.util.Locale.US)
        // Fast Innertube clients (ANDROID removed: YouTube now enforces GVS PO tokens on ANDROID adaptive URLs -> 403!).
        val clients = listOf(
            YtClientSpec(
                "TVHTML5_SIMPLY_EMBEDDED_PLAYER", "85", "2.0",
                "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                isTvEmbed = true
            ),
            YtClientSpec(
                "WEB_EMBEDDED_PLAYER", "56", "1.20261201.00.00",
                "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
                isTvEmbed = true
            )
        )
        fun fetchClient(spec: YtClientSpec): ResolvedMedia? {
            val cName = spec.name
            val cVer = spec.version
            val cUa = spec.ua
            return runCatching {
                val clientObj = org.json.JSONObject()
                    .put("clientName", cName)
                    .put("clientVersion", cVer)
                    .put("hl", devLang.ifBlank { "en" })
                    .put("gl", java.util.Locale.getDefault().country.ifBlank { "US" })
                // Non-Android embed clients use standard context
                val ctxObj = org.json.JSONObject().put("client", clientObj)
                if (spec.isTvEmbed) {
                    ctxObj.put("thirdParty", org.json.JSONObject().put("embedUrl", "https://www.youtube.com/"))
                }
                val body = org.json.JSONObject()
                    .put("videoId", vid)
                    .put("contentCheckOk", true)
                    .put("racyCheckOk", true)
                    .put("context", ctxObj)
                    .toString()
                val reqBuilder = okhttp3.Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .post(body.toRequestBody(jsonMedia))
                    .header("User-Agent", cUa)
                    .header("Content-Type", "application/json")
                    .header("X-YouTube-Client-Name", spec.id)
                    .header("X-YouTube-Client-Version", cVer)
                if (spec.isTvEmbed) {
                    reqBuilder
                        .header("Origin", "https://www.youtube.com")
                        .header("Referer", "https://www.youtube.com/watch?v=$vid")
                }
                fastDirectHttp.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string().orEmpty()
                    if (raw.isEmpty()) return@use null
                    val root = org.json.JSONObject(raw)
                    val sd = root.optJSONObject("streamingData") ?: return@use null
                    val vd = root.optJSONObject("videoDetails")
                    val title = vd?.optString("title").orEmpty()
                    val durSec = vd?.optString("lengthSeconds")?.toDoubleOrNull() ?: 0.0
                    val hdrMap = mapOf("User-Agent" to cUa)
                    val adaptive = sd.optJSONArray("adaptiveFormats")
                    val muxArr = sd.optJSONArray("formats")
                    val vOnly = ArrayList<org.json.JSONObject>()
                    val aOnly = ArrayList<org.json.JSONObject>()
                    if (adaptive != null) {
                        for (i in 0 until adaptive.length()) {
                            val f = adaptive.optJSONObject(i) ?: continue
                            val u = f.optString("url")
                            if (!u.startsWith("http", true)) continue
                            val mime = f.optString("mimeType").lowercase()
                            if (mime.startsWith("video/")) vOnly.add(f)
                            else if (mime.startsWith("audio/")) aOnly.add(f)
                        }
                    }
                    val bestAud = aOnly.maxWithOrNull(
                        compareBy<org.json.JSONObject>(
                            { if (it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault", false) == true) 1 else 0 },
                            { if (it.optString("mimeType").contains("mp4a", true)) 1 else 0 },
                            { it.optInt("bitrate", 0) }
                        )
                    )
                    val bestWebmAud = aOnly.filter { it.optString("mimeType").contains("opus", true) }
                        .maxWithOrNull(
                            compareBy<org.json.JSONObject>(
                                { if (it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault", false) == true) 1 else 0 },
                                { it.optInt("bitrate", 0) }
                            )
                        )
                    val audBytes = bestAud?.optString("contentLength")?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
                    val choices = ArrayList<StreamChoice>()
                    val heights = java.util.TreeSet<Int>()
                    val hdrHeights = java.util.TreeSet<Int>()
                    val sizes = HashMap<Int, Long>()
                    if (bestAud != null) {
                        val audUrl = bestAud.optString("url")
                        vOnly.filter { it.optInt("height", 0) > 0 }
                            .groupBy { DeviceCaps.tierOf(it.optInt("width", 0), it.optInt("height", 0)) }
                            .filterKeys { it > 0 && DeviceCaps.supportsHeight(it) }
                            .forEach { (tier, list) ->
                                val anyHdr = list.any {
                                    val cs = it.optJSONObject("colorInfo")?.optString("transferCharacteristics").orEmpty()
                                    cs.contains("SMPTEST2084", true) || cs.contains("ARIB_STD_B67", true)
                                }
                                if (tier >= 1080 && anyHdr) hdrHeights.add(tier)
                                val best = list.maxWithOrNull(
                                    compareBy<org.json.JSONObject>(
                                        {
                                            val m = it.optString("mimeType").lowercase()
                                            val vc = m.substringAfter("codecs=\"", "").substringBefore('"')
                                            if (DeviceCaps.decodesRaw(vc, it.optInt("width", 0), it.optInt("height", 0), it.optInt("fps", 0), true)) 1 else 0
                                        },
                                        { if (it.optString("mimeType").contains("avc1", true)) 3 else if (it.optString("mimeType").contains("vp9", true)) 2 else 1 },
                                        {
                                            val cs = it.optJSONObject("colorInfo")?.optString("transferCharacteristics").orEmpty()
                                            if (cs.contains("SMPTEST2084", true) || cs.contains("ARIB_STD_B67", true)) 0 else 1
                                        },
                                        { it.optInt("bitrate", 0) }
                                    )
                                ) ?: return@forEach
                                val u = best.optString("url")
                                if (!u.startsWith("http", true)) return@forEach
                                val mStr = best.optString("mimeType").lowercase()
                                val vc = mStr.substringAfter("codecs=\"", "").substringBefore('"')
                                val isAvc = mStr.contains("avc1", true)
                                val isWebm = android.os.Build.VERSION.SDK_INT >= 26 && !isAvc && mStr.contains("webm", true) && bestWebmAud != null
                                val aPick = if (isWebm) (bestWebmAud ?: bestAud) else bestAud
                                val vLen = best.optString("contentLength").toLongOrNull()?.takeIf { it > 0L } ?: -1L
                                val aLen = aPick.optString("contentLength").toLongOrNull()?.takeIf { it > 0L } ?: -1L
                                val totSz = if (vLen > 0L) vLen + aLen.coerceAtLeast(0L) else 0L
                                if (totSz > 0L) sizes[tier] = totSz
                                heights.add(tier)
                                choices.add(
                                    StreamChoice(
                                        MediaTools.heightText(tier), best.optInt("height", tier), u, aPick.optString("url"),
                                        hdrMap, hdrMap, mp4Safe = isAvc, sizeBytes = totSz, webmSafe = isWebm,
                                        vcodec = vc, width = best.optInt("width", 0), fps = best.optInt("fps", 0),
                                        vExactBytes = vLen, aExactBytes = aLen
                                    )
                                )
                            }
                    }
                    if (muxArr != null) {
                        for (i in 0 until muxArr.length()) {
                            val f = muxArr.optJSONObject(i) ?: continue
                            val u = f.optString("url")
                            if (!u.startsWith("http", true)) continue
                            val h = f.optInt("height", 0)
                            val w = f.optInt("width", 0)
                            val tier = DeviceCaps.tierOf(w, h)
                            if (tier > 0 && choices.none { DeviceCaps.tier(it) == tier }) {
                                val fLen = f.optString("contentLength").toLongOrNull()?.takeIf { it > 0L } ?: -1L
                                if (fLen > 0L) sizes[tier] = fLen
                                heights.add(tier)
                                choices.add(StreamChoice(MediaTools.heightText(tier), h, u, null, hdrMap, emptyMap(), mp4Safe = true, sizeBytes = fLen.coerceAtLeast(0L), width = w, vExactBytes = fLen))
                            }
                        }
                    }
                    val hlsUrl = sd.optString("hlsManifestUrl").takeIf { it.startsWith("http", true) }
                    var hlsParsed = false
                    fun parseHlsIfPresent() {
                        if (hlsParsed || hlsUrl == null) return
                        hlsParsed = true
                        runCatching {
                            val hReq = okhttp3.Request.Builder().url(hlsUrl).header("User-Agent", cUa).build()
                            fastDirectHttp.newCall(hReq).execute().use { hr ->
                                if (hr.isSuccessful) {
                                    val m3u8 = hr.body?.string().orEmpty()
                                    val mLines = m3u8.lines()
                                    val audioGroups = HashMap<String, String>()
                                    var fallbackHlsAudio: String? = null
                                    for (rawL in mLines) {
                                        val ln = rawL.trim()
                                        if (!ln.startsWith("#EXT-X-MEDIA:") || !ln.contains("TYPE=AUDIO", true)) continue
                                        val u = HLS_URI_RE.find(ln)?.groupValues?.get(1)?.trim() ?: continue
                                        if (!u.startsWith("http", true)) continue
                                        val gId = HLS_GRP_RE.find(ln)?.groupValues?.get(1)?.trim()
                                        val isDef = ln.contains("DEFAULT=YES", true)
                                        if (fallbackHlsAudio == null || isDef) fallbackHlsAudio = u
                                        if (gId != null && (!audioGroups.containsKey(gId) || isDef)) audioGroups[gId] = u
                                    }
                                    for (li in mLines.indices) {
                                        val ln = mLines[li].trim()
                                        if (!ln.startsWith("#EXT-X-STREAM-INF")) continue
                                        val rm = HLS_RES_RE.find(ln) ?: continue
                                        val rw = rm.groupValues[1].toIntOrNull() ?: 0
                                        val rh = rm.groupValues[2].toIntOrNull() ?: 0
                                        val tier = DeviceCaps.tierOf(rw, rh)
                                        if (tier < 144 || !DeviceCaps.supportsHeight(tier)) continue
                                        val nextU = mLines.drop(li + 1).firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }?.trim() ?: continue
                                        if (!nextU.startsWith("http", true)) continue
                                        val aGrp = HLS_AUD_GRP_RE.find(ln)?.groupValues?.get(1)?.trim()
                                        val pairedHlsAudio = aGrp?.let { audioGroups[it] ?: fallbackHlsAudio }
                                        val bw = HLS_BW_RE.find(ln)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                                        val estSz = if (bw > 0L && durSec > 0.0) (bw / 8.0 * durSec).toLong() else 0L
                                        heights.add(tier)
                                        if (estSz > (sizes[tier] ?: 0L)) sizes[tier] = estSz
                                        if (choices.none { it.hls && DeviceCaps.tier(it) == tier }) {
                                            choices.add(
                                                StreamChoice(
                                                    MediaTools.heightText(tier), rh, nextU, pairedHlsAudio,
                                                    hdrMap, if (pairedHlsAudio != null) hdrMap else emptyMap(),
                                                    hls = true, sizeBytes = estSz, width = rw
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (hlsUrl != null && (heights.isEmpty() || (heights.maxOrNull() ?: 0) < 1080)) {
                        parseHlsIfPresent()
                    }
                    if (choices.isEmpty() && hlsUrl != null) {
                        choices.add(StreamChoice("Auto", 0, hlsUrl, null, hdrMap, emptyMap(), hls = true))
                    }
                    if (choices.isEmpty()) return@use null
                    choices.sortWith(compareByDescending<StreamChoice> { DeviceCaps.tierOf(it.width, it.height) }.thenByDescending { it.height })

                    // Multi-language audio tracks directly from Innertube adaptiveFormats (0ms extra network!)
                    val audioTracks = ArrayList<AudioTrackOption>()
                    val audByTrack = LinkedHashMap<String, MutableList<org.json.JSONObject>>()
                    for (af in aOnly) {
                        val at = af.optJSONObject("audioTrack") ?: continue
                        val atId = at.optString("id").trim().ifBlank { at.optString("displayName").trim() }
                        if (atId.isNotEmpty()) audByTrack.getOrPut(atId) { ArrayList() }.add(af)
                    }
                    if (audByTrack.size > 1) {
                        for ((atId, list) in audByTrack) {
                            val best = list.maxWithOrNull(
                                compareBy<org.json.JSONObject>(
                                    { if (it.optString("mimeType").contains("mp4a", true)) 1 else 0 },
                                    { it.optInt("bitrate", 0) }
                                )
                            ) ?: continue
                            val at = best.optJSONObject("audioTrack") ?: continue
                            val disp = at.optString("displayName").trim().ifBlank { atId }
                            val isDef = at.optBoolean("audioIsDefault", false)
                            audioTracks.add(AudioTrackOption(atId, disp, best.optString("url"), hdrMap, isDef))
                        }
                        audioTracks.sortWith(compareByDescending<AudioTrackOption> { it.isDefault }.thenBy { it.label })
                    }

                    // Parse captions directly from THIS Innertube response (0ms extra network!)
                    val subs = ArrayList<Subtitles.SubtitleOption>()
                    val seenSub = HashSet<String>()
                    val ct = root.optJSONObject("captions")
                        ?.optJSONObject("playerCaptionsTracklistRenderer")
                        ?.optJSONArray("captionTracks")
                    if (ct != null) {
                        for (i in 0 until ct.length()) {
                            val t = ct.optJSONObject(i) ?: continue
                            val rawUrl = t.optString("baseUrl").trim()
                            if (rawUrl.isEmpty() || !rawUrl.startsWith("http", true)) continue
                            val lang = t.optString("languageCode").trim()
                            val isAuto = t.optString("kind").equals("asr", ignoreCase = true)
                            val nameObj = t.optJSONObject("name")
                            val rawName = nameObj?.optString("simpleText")?.takeIf { it.isNotBlank() }
                                ?: nameObj?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")?.takeIf { it.isNotBlank() }
                                ?: Subtitles.languageName(lang)
                            val label = if (isAuto && !rawName.contains("auto", true)) "$rawName (Auto)" else rawName
                            val baseL = lang.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US)
                            if (!seenSub.add("$baseL|${if (isAuto) 1 else 0}")) continue
                            subs.add(Subtitles.SubtitleOption("ytit_${if (isAuto) "a" else "m"}_$lang", label, lang, rawUrl, isAuto, "yt_innertube"))
                        }
                    }

                    // Deep mid-stream dual CDN probe (video + audio): catches PO-token 403s that pass early bytes then 403!
                    fun probeStreamUrl(u: String, exactBytes: Long): Boolean = runCatching {
                        val hasClen = u.contains("clen=", true) && !u.contains("range=", true)
                        val midStart = when {
                            exactBytes > 2_097_152L -> minOf(exactBytes / 2L, 1_572_864L)
                            exactBytes > 262_144L -> exactBytes / 2L
                            else -> 0L
                        }
                        val midEnd = midStart + 1023L
                        val pUrl = if (hasClen) "${u}${if ('?' in u) "&" else "?"}range=${midStart}-${midEnd}&rn=0" else u
                        val rb = okhttp3.Request.Builder()
                            .url(pUrl)
                            .header("User-Agent", cUa)
                            .header("Accept", "*/*")
                            .get()
                        if (!hasClen) rb.header("Range", "bytes=${midStart}-${midEnd}")
                        fastDirectHttp.newCall(rb.build()).execute().use { pr ->
                            val ctype = pr.header("Content-Type").orEmpty().lowercase()
                            (pr.code == 206 || pr.code == 200) && !ctype.startsWith("text/html")
                        }
                    }.getOrDefault(false)

                    val probeTarget = choices.firstOrNull { !it.hls && wantHeight > 0 && DeviceCaps.tier(it) == wantHeight }
                        ?: choices.firstOrNull { !it.hls && it.height in 480..1080 }
                        ?: choices.firstOrNull()
                    if (probeTarget != null && !probeTarget.hls) {
                        val aUrl = probeTarget.audio
                        val aFut = if (aUrl != null) probePool.submit<Boolean> { probeStreamUrl(aUrl, probeTarget.aExactBytes) } else null
                        val vOk = probeStreamUrl(probeTarget.video, probeTarget.vExactBytes)
                        val aOk = if (aFut != null) runCatching { aFut.get(4, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false) else true
                        if (!vOk || !aOk) {
                            // Adaptive URLs 403'd: pull HLS m3u8 manifest from the SAME response (bypasses HTTPS 403!)
                            parseHlsIfPresent()
                            if (choices.any { it.hls && it.height >= 144 }) {
                                choices.removeAll { !it.hls }
                                choices.sortWith(compareByDescending<StreamChoice> { DeviceCaps.tierOf(it.width, it.height) }.thenByDescending { it.height })
                            } else {
                                return@use null
                            }
                        }
                    }
                    // Pre-warm DNS for video & audio CDN hosts right now!
                    choices.firstOrNull()?.let { top ->
                        runCatching { URI(top.video).host?.let { AurexDns.prewarm(it) } }
                        top.audio?.let { au -> runCatching { URI(au).host?.let { AurexDns.prewarm(it) } } }
                    }

                    val m4aDirect = bestAud?.takeIf { it.optString("mimeType").contains("mp4a", true) }
                    ResolvedMedia(
                        title = title,
                        choices = choices,
                        userAgent = cUa,
                        heights = heights.toList().sortedDescending(),
                        sizeByHeight = sizes,
                        durationSec = durSec,
                        audioBytes = audBytes,
                        hdrHeights = hdrHeights.toList().sortedDescending(),
                        directM4aUrl = m4aDirect?.optString("url"),
                        directM4aHeaders = if (m4aDirect != null) hdrMap else emptyMap(),
                        directM4aExactBytes = m4aDirect?.optString("contentLength")?.toLongOrNull()?.takeIf { it > 0L } ?: -1L,
                        bestAudioExt = if (m4aDirect != null) "m4a" else "webm",
                        audioBitrateKbps = (bestAud?.optInt("bitrate", 0) ?: 0) / 1000.0,
                        audioTracks = if (audioTracks.size > 1) audioTracks else emptyList(),
                        subtitles = subs
                    )
                }
            }.getOrNull()
        }

        // Parallel Innertube race: resolves in ~250ms instead of sequential 4-8s wait!
        val futures = clients.map { spec -> probePool.submit<ResolvedMedia?> { fetchClient(spec) } }
        var fallbackMedia: ResolvedMedia? = null
        for (f in futures) {
            val built = runCatching { f.get(4_500L, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
            if (built != null && built.choices.isNotEmpty()) {
                val maxH = built.choices.maxOfOrNull { DeviceCaps.tier(it) } ?: 0
                if (wantHeight <= 0 || maxH >= wantHeight) {
                    futures.forEach { it.cancel(false) }
                    return built
                }
                if (fallbackMedia == null || maxH > (fallbackMedia.choices.maxOfOrNull { DeviceCaps.tier(it) } ?: 0)) {
                    fallbackMedia = built
                }
            }
        }
        return fallbackMedia
    }

    fun resolveStreams(ctx: Context, pageUrl: String, cookieHeader: String?, forceYtDlp: Boolean = false): ResolvedMedia {
        // ULTRA-FAST YouTube native fast-path (~250-450ms vs 5-10s Python yt-dlp spawn!):
        // Try native Innertube FIRST unless caller explicitly requested yt-dlp recovery!
        var fastFallback: ResolvedMedia? = null
        if (!forceYtDlp && isYoutubeUrl(pageUrl)) {
            val fast = runCatching { resolveYoutubeDirect(pageUrl) }.getOrNull()
            if (fast != null && fast.choices.isNotEmpty()) {
                val maxFastH = fast.heights.maxOrNull() ?: 0
                if (maxFastH >= 1080) return fast
                fastFallback = fast
            }
        }
        return try {
            val full = resolveStreamsInternal(ctx, pageUrl, cookieHeader)
            val fullMax = full.heights.maxOrNull() ?: 0
            val fastMax = fastFallback?.heights?.maxOrNull() ?: 0
            if (fastFallback != null && fastMax > fullMax && full.choices.isEmpty()) fastFallback else full
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (fastFallback != null) return fastFallback
            if (isYoutubeUrl(pageUrl)) {
                resolveYoutubeDirect(pageUrl)?.let { return it }
            }
            throw e
        }
    }

    private fun resolveStreamsInternal(ctx: Context, pageUrl: String, cookieHeader: String?): ResolvedMedia {
        // No waiting for the background update here: it only slowed the first lookup down.
        ensureReady(ctx)
        // YouTube, fast pass: the HLS manifest is an extra network round trip and carries nothing the
        // DASH list (where 1440p / 4K / 8K live) does not already have. Live streams are the one case
        // that has only HLS, so an empty result repeats the lookup once with the manifest allowed.
        val root0: org.json.JSONObject = if (isYoutubeUrl(pageUrl)) {
            var needsAuth = false
            val fast = try {
                lookupJson(ctx, pageUrl, cookieHeader, "translated_subs,dash", useYtCookies = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val em = e.message?.lowercase().orEmpty()
                if (em.contains("sign in") || em.contains("age") || em.contains("members") || em.contains("confirm your age")) {
                    needsAuth = true
                } else if (isTerminalError(e.message)) {
                    throw e
                }
                null
            }
            if (fast != null && hasUsableVideoFormats(fast)) fast
            else if (needsAuth && !cookieHeader.isNullOrBlank()) {
                lookupJson(ctx, pageUrl, cookieHeader, "translated_subs,dash", useYtCookies = true)
            } else {
                lookupJson(ctx, pageUrl, cookieHeader, "translated_subs", "tv,web_embedded,tv_samsung,visionos", useYtCookies = false)
            }
        } else {
            lookupJson(ctx, pageUrl, cookieHeader, null)
        }
        // YouTube sometimes answers with a limited client response (muxed 360p / 720p only): 1440p / 4K are then missing.
        val root: org.json.JSONObject =
            if (isYoutubeUrl(pageUrl) && ytLooksLimited(root0)) lookupBetterYoutube(ctx, pageUrl, cookieHeader, root0) else root0

        val videoOnly = ArrayList<org.json.JSONObject>()
        val audioOnly = ArrayList<org.json.JSONObject>()
        val rootHdrs = headersOf(root)
        val muxed = ArrayList<org.json.JSONObject>()
        val hlsMuxed = ArrayList<org.json.JSONObject>()
        val hlsAudio = ArrayList<org.json.JSONObject>()
        val formats = root.optJSONArray("formats")
        val dur = root.optDouble("duration", 0.0).let { if (it.isNaN()) 0.0 else it }
        val vOnlyHeights = HashSet<Int>()
        val allHeights = java.util.TreeSet<Int>()
        val hdrHeights = java.util.TreeSet<Int>()
        val sizes = HashMap<Int, Long>()
        for (i in 0 until (formats?.length() ?: 0)) {
            val f = formats?.optJSONObject(i) ?: continue
            val fw = f.optInt("width", 0)
            val fh = f.optInt("height", 0)
            if (MediaTools.tooSharp(fw, fh)) continue   // 8K and above: never offered
            run {
                val vcAll = f.str("vcodec")
                val tier = DeviceCaps.tierOf(fw, fh)
                if (tier > 0 && vcAll != "none" && f.str("ext") != "mhtml" && DeviceCaps.supportsHeight(tier)) {
                    allHeights.add(tier)
                    if (tier >= 1080 && isHdrFormat(f)) hdrHeights.add(tier)
                    val sz = sizeOf(f, dur)
                    if (sz > (sizes[tier] ?: 0L)) {
                        sizes[tier] = sz
                        if (f.str("acodec") == "none") vOnlyHeights.add(tier) else vOnlyHeights.remove(tier)
                    }
                }
            }
            val u = f.str("url") ?: continue
            if (!u.startsWith("http")) continue
            if (f.str("ext") == "mhtml") continue
            if ((f.str("protocol") ?: "").contains("m3u8") || u.contains(".m3u8", ignoreCase = true)) {
                val vcH = f.str("vcodec")
                val acH = f.str("acodec")
                if (vcH != "none") hlsMuxed.add(f)
                else if (acH != null && acH != "none") hlsAudio.add(f)
                continue
            }
            val vc = f.str("vcodec"); val ac = f.str("acodec")
            val hasV = vc != null && vc != "none"
            val hasA = ac != null && ac != "none"
            when {
                hasV && !hasA -> videoOnly.add(f)
                !hasV && hasA -> audioOnly.add(f)
                else -> muxed.add(f)
            }
        }
        val bestAudio = audioOnly.maxWithOrNull(
            compareBy<org.json.JSONObject>({ if (it.str("ext") == "m4a") 1 else 0 },
                { it.optDouble("abr", it.optDouble("tbr", 0.0)) })
        )
        val bestWebmAudio = audioOnly.filter { it.str("ext") == "webm" && (it.str("acodec") ?: "").startsWith("opus") }
            .maxByOrNull { it.optDouble("abr", it.optDouble("tbr", 0.0)) }
        val choices = ArrayList<StreamChoice>()
        if (bestAudio != null) {
            videoOnly.filter { it.optInt("height", 0) > 0 }
                .groupBy { DeviceCaps.tierOf(it.optInt("width", 0), it.optInt("height", 0)) }
                .filterKeys { it > 0 }
                .forEach { (tier, list) ->
                    val best = list.maxWithOrNull(
                        compareBy<org.json.JSONObject>(
                            { if (deviceDecodes(it, true)) 1 else 0 },
                            { if (deviceDecodes(it, false)) 1 else 0 },
                            { codecScore(it.str("vcodec")) },
                            { if (isHdrFormat(it)) 0 else 1 },
                            { it.optDouble("tbr", 0.0) }
                        )
                    ) ?: return@forEach
                    val realW = best.optInt("width", 0)
                    val realH = best.optInt("height", 0)
                    val fps = best.optInt("fps", 0)
                    val vc = best.str("vcodec").orEmpty()
                    val ac = bestAudio.str("acodec").orEmpty()
                    val safe = (vc.startsWith("avc1") || vc.startsWith("h264")) &&
                        best.str("ext") in listOf("mp4", "m4v") &&
                        (bestAudio.str("ext") == "m4a" || ac.startsWith("mp4a") || ac.startsWith("aac"))
                    val webmOk = android.os.Build.VERSION.SDK_INT >= 26 && !safe && !isHdrFormat(best) &&
                        (vc.startsWith("vp09.00") || vc == "vp9") && best.str("ext") == "webm" && bestWebmAudio != null
                    val aSel = if (webmOk) (bestWebmAudio ?: bestAudio) else bestAudio
                    choices.add(StreamChoice(
                        MediaTools.heightText(tier), realH,
                        best.str("url").orEmpty(), aSel.str("url"),
                        headersOf(best, rootHdrs), headersOf(aSel, rootHdrs), safe,
                        sizeOf(best, dur) + sizeOf(aSel, dur),
                        webmSafe = webmOk, vcodec = vc,
                        width = realW, fps = fps,
                        vExactBytes = best.optLong("filesize", -1L).takeIf { it > 0L } ?: -1L,
                        aExactBytes = aSel.optLong("filesize", -1L).takeIf { it > 0L } ?: -1L
                    ))
                }
        }
        muxed.filter { it.optInt("height", 0) > 0 }
            .groupBy { DeviceCaps.tierOf(it.optInt("width", 0), it.optInt("height", 0)) }
            .filterKeys { it > 0 }
            .forEach { (tier, list) ->
                if (choices.none { DeviceCaps.tier(it) == tier }) {
                    val best = list.maxByOrNull { it.optDouble("tbr", 0.0) } ?: return@forEach
                    val realW = best.optInt("width", 0)
                    val realH = best.optInt("height", 0)
                    val vc = best.str("vcodec").orEmpty()
                    val safe = (vc.startsWith("avc1") || vc.startsWith("h264")) && best.str("ext") in listOf("mp4", "m4v")
                    choices.add(StreamChoice(
                        MediaTools.heightText(tier), realH, best.str("url").orEmpty(), null,
                        headersOf(best, rootHdrs), emptyMap(), safe, sizeOf(best, dur),
                        vcodec = vc,
                        width = realW, fps = best.optInt("fps", 0),
                        vExactBytes = best.optLong("filesize", -1L).takeIf { it > 0L } ?: -1L
                    ))
                }
            }
        val bestHlsAudio = hlsAudio.maxByOrNull { it.optDouble("abr", it.optDouble("tbr", 0.0)) }
        hlsMuxed.filter { it.optInt("height", 0) > 0 }
            .groupBy { DeviceCaps.tierOf(it.optInt("width", 0), it.optInt("height", 0)) }
            .filterKeys { it > 0 }
            .forEach { (tier, list) ->
                if (choices.none { DeviceCaps.tier(it) == tier }) {
                    val best = list.maxByOrNull { it.optDouble("tbr", 0.0) } ?: return@forEach
                    val videoOnlyHls = best.str("acodec") == "none"
                    val pairedAudio = if (videoOnlyHls) bestHlsAudio?.str("url") else null
                    val pairedAudioHdr = if (videoOnlyHls && bestHlsAudio != null) headersOf(bestHlsAudio, rootHdrs) else emptyMap()
                    val useUrl = if (videoOnlyHls && pairedAudio == null) {
                        best.str("manifest_url")?.takeIf { it.startsWith("http", true) } ?: best.str("url").orEmpty()
                    } else {
                        best.str("url").orEmpty()
                    }
                    choices.add(StreamChoice(
                        MediaTools.heightText(tier), best.optInt("height", 0), useUrl, pairedAudio,
                        headersOf(best, rootHdrs), pairedAudioHdr, false, sizeOf(best, dur), hls = true,
                        width = best.optInt("width", 0), fps = best.optInt("fps", 0)
                    ))
                }
            }
        // If separate-audio HLS left height-less master manifests or yt-dlp returned only manifest_url, hand the master
        // HLS playlist directly to ExoPlayer (which decodes #EXT-X-MEDIA:TYPE=AUDIO + video natively!).
        if (choices.isEmpty()) {
            val masterHls = hlsMuxed.firstNotNullOfOrNull { it.str("manifest_url")?.takeIf { u -> u.startsWith("http", true) } }
                ?: root.str("manifest_url")?.takeIf { it.startsWith("http", true) }
                ?: hlsMuxed.firstOrNull()?.str("url")?.takeIf { it.startsWith("http", true) }
            if (masterHls != null) {
                val hdrs = hlsMuxed.firstOrNull()?.let { headersOf(it, rootHdrs) } ?: rootHdrs
                choices.add(StreamChoice("Auto", 0, masterHls, null, hdrs, emptyMap(), hls = true))
            } else {
                val direct = root.str("url")?.takeIf { it.startsWith("http", true) }
                if (direct != null) {
                    val isH = direct.contains(".m3u8", ignoreCase = true) || (root.str("protocol") ?: "").contains("m3u8")
                    choices.add(StreamChoice("Auto", 0, direct, null, headersOf(root), emptyMap(), hls = isH))
                }
            }
        }
        // 2K / 4K / 8K the phone cannot decode in hardware are never offered (keep at least one stream)
        choices.filter { it.height > 0 && !DeviceCaps.supportsHeight(DeviceCaps.tier(it)) }.let { bad ->
            if (bad.size < choices.size) choices.removeAll(bad.toSet())
        }
        // sharp -> soft by picture class (ultra-wide / portrait 4K sort as the 4K they are), then by height
        choices.sortWith(
            compareByDescending<StreamChoice> { DeviceCaps.tierOf(it.width, it.height) }.thenByDescending { it.height }
        )
        val ua = root.optJSONObject("http_headers")?.str("User-Agent")
        // video-only streams are joined with the best audio: its size belongs to the predicted total
        val m4aCandidate = bestAudio?.takeIf {
            val ext = it.str("ext").orEmpty()
            val ac = it.str("acodec").orEmpty()
            val proto = it.str("protocol").orEmpty()
            !proto.contains("m3u8") && (ext == "m4a" || ac.startsWith("mp4a") || ac.startsWith("aac")) &&
                it.str("url")?.startsWith("http") == true
        }
        val audioSize = (m4aCandidate?.let { sizeOf(it, dur) }?.takeIf { it > 0L })
            ?: bestAudio?.let { sizeOf(it, dur) }
            ?: 0L
        val audioBr = bestAudio?.let {
            val abr = it.optDouble("abr", 0.0).takeIf { v -> !v.isNaN() && v > 0.0 } ?: 0.0
            val tbr = it.optDouble("tbr", 0.0).takeIf { v -> !v.isNaN() && v > 0.0 } ?: 0.0
            if (abr > 0.0) abr else tbr
        } ?: 0.0
        vOnlyHeights.forEach { h -> val v = sizes[h] ?: 0L; if (v > 0) sizes[h] = v + audioSize }
        val ytAudioTracks: List<AudioTrackOption> = if (isYoutubeUrl(pageUrl) && audioOnly.size > 1) {
            val grouped = LinkedHashMap<String, MutableList<org.json.JSONObject>>()
            for (af in audioOnly) {
                val langRaw = af.str("language")?.trim().orEmpty()
                if (langRaw.isEmpty()) continue
                val note = af.str("format_note").orEmpty()
                val lowNote = note.lowercase()
                val isOrig = lowNote.contains("original")
                val isDesc = lowNote.contains("descriptive")
                val role = when {
                    isDesc -> "desc"
                    isOrig -> "orig"
                    else -> ""
                }
                val key = "${langRaw.lowercase()}|$role"
                grouped.getOrPut(key) { ArrayList() }.add(af)
            }
            if (grouped.size > 1) {
                val built = ArrayList<AudioTrackOption>(grouped.size)
                for ((key, list) in grouped) {
                    val best = list.maxWithOrNull(
                        compareBy<org.json.JSONObject>(
                            { if (it.str("ext") == "m4a") 1 else 0 },
                            { it.optDouble("abr", it.optDouble("tbr", 0.0)) }
                        )
                    ) ?: continue
                    val u = best.str("url") ?: continue
                    val langCode = key.substringBefore('|')
                    val role = key.substringAfter('|', "")
                    val loc = java.util.Locale.forLanguageTag(langCode)
                    val baseName = loc.getDisplayName(java.util.Locale.ENGLISH)
                        .takeIf { it.isNotBlank() && !it.equals(langCode, true) }
                        ?: langCode.uppercase(java.util.Locale.US)
                    val note = best.str("format_note").orEmpty()
                    val isOrig = role == "orig" || note.contains("original", true)
                    val isDef = isOrig || best.optInt("language_preference", 0) > 0
                    val label = when {
                        role == "desc" -> "$baseName (Descriptive)"
                        isOrig -> "$baseName (Original)"
                        else -> baseName
                    }
                    built.add(AudioTrackOption(key, label, u, headersOf(best), isDef))
                }
                built.sortWith(compareByDescending<AudioTrackOption> { it.isDefault }.thenBy { it.label })
                if (built.size > 1) built else emptyList()
            } else emptyList()
        } else emptyList()
        val parsedSubs = parseSubtitles(root, isYoutubeUrl(pageUrl))
        return ResolvedMedia(
            root.str("title").orEmpty(), choices, ua,
            allHeights.toList().sortedDescending(), sizes,
            durationSec = dur, audioBytes = audioSize,
            hdrHeights = hdrHeights.toList().sortedDescending(),
            directM4aUrl = m4aCandidate?.str("url"),
            directM4aHeaders = m4aCandidate?.let { headersOf(it) } ?: emptyMap(),
            directM4aExactBytes = m4aCandidate?.optLong("filesize", -1L)?.takeIf { it > 0L } ?: -1L,
            bestAudioExt = bestAudio?.str("ext").orEmpty().lowercase(),
            audioBitrateKbps = audioBr,
            audioTracks = ytAudioTracks,
            subtitles = parsedSubs
        )
    }


    /** Parses `subtitles` (manual) and `automatic_captions` (auto) from yt-dlp JSON across YouTube, adult & general sites. */
    private fun parseSubtitles(root: org.json.JSONObject, isYoutube: Boolean = false): List<Subtitles.SubtitleOption> {
        val out = ArrayList<Subtitles.SubtitleOption>()
        val seenKeys = HashSet<String>()
        val devLang = java.util.Locale.getDefault().language.lowercase(java.util.Locale.US)
        val priorityAuto = setOf(devLang, "en", "hi", "es", "fr", "de", "pt", "ru", "ja", "ko", "ar", "zh", "it", "tr", "id")

        fun pickUrl(arr: org.json.JSONArray): String? {
            var bestUrl: String? = null
            var bestScore = -1
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val u = item.str("url") ?: continue
                if (!u.startsWith("http", true)) continue
                val ext = item.str("ext").orEmpty().lowercase()
                val score = when (ext) {
                    "vtt" -> 5
                    "srt" -> 4
                    "srv3" -> 3
                    "ttml" -> 2
                    "srv1", "srv2", "ass", "ssa" -> 1
                    else -> 0
                }
                if (score > bestScore) {
                    bestScore = score
                    bestUrl = u
                }
            }
            return bestUrl
        }

        fun collect(obj: org.json.JSONObject?, isAuto: Boolean) {
            if (obj == null) return
            val keys = obj.keys()
            while (keys.hasNext()) {
                val lang = keys.next()?.trim().orEmpty()
                if (lang.isEmpty() || lang.equals("live_chat", true)) continue
                val arr = obj.optJSONArray(lang) ?: continue
                if (arr.length() == 0) continue
                val baseLang = lang.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US)
                val u = pickUrl(arr) ?: continue
                // On YouTube, skip auto-translated virtual tracks (`tlang=`) so options match YouTube's real Captions menu 1:1!
                if (isYoutube && isAuto && u.contains("tlang=", ignoreCase = true)) continue
                if (!isYoutube && isAuto && obj.length() > 16 && baseLang !in priorityAuto && !lang.endsWith("-orig", true)) continue
                val firstName = arr.optJSONObject(0)?.str("name")?.trim().orEmpty()
                val disp = firstName.ifBlank { Subtitles.languageName(lang) }
                val label = if (isAuto && !disp.contains("auto", true)) "$disp (Auto)" else disp
                val dedup = "${baseLang}|${if (isAuto) 1 else 0}"
                if (!seenKeys.add(dedup)) continue
                out.add(
                    Subtitles.SubtitleOption(
                        id = "ytdlp_${if (isAuto) "a" else "m"}_$lang",
                        label = label,
                        lang = lang,
                        url = u,
                        isAuto = isAuto,
                        source = "ytdlp"
                    )
                )
            }
        }
        collect(root.optJSONObject("subtitles"), isAuto = false)
        collect(root.optJSONObject("automatic_captions"), isAuto = true)
        out.sortWith(
            compareBy<Subtitles.SubtitleOption>(
                { if (it.isAuto) 1 else 0 },
                {
                    val b = it.lang.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US)
                    when (b) {
                        devLang -> 0
                        "en" -> 1
                        "hi" -> 2
                        else -> 3
                    }
                },
                { it.label.lowercase(java.util.Locale.US) }
            )
        )
        return out
    }

    // ── Request building ─────────────────────────────────────────────────────
    fun buildRequest(
        url: String,
        dir: File,
        tag: String,
        q: YtQuality,
        cookies: File?,
        ua: String? = null,
        referer: String? = null,
        profile: Int = 0,
        height: Int = 0,
        maxConn: Int = 0,
        limitRateKbps: Int = 0,
        ctx: Context? = appCtx
    ): YoutubeDLRequest {
        val hdr = MediaTools.isHdr(height)
        val height = MediaTools.plainHeight(height)
        val r = YoutubeDLRequest(enginePage(url))
        r.addOption("--no-playlist")
        r.addOption("--no-mtime")
        r.addOption("--ignore-config")
        r.addOption("--newline")
        r.addOption("--progress")
        r.addOption("--no-warnings")
        // Instagram: the account is logged in on this same phone / IP while this runs, so the engine must look like
        // one quiet viewer, never a burst: one connection, one retry, a pause between requests. (Speed is not the
        // goal on Instagram; a clip is a few MB.) Every other site keeps the fast settings.
        val ig = isMetaUrl(url)
        val highNet = !PerfTier.low && Runtime.getRuntime().availableProcessors() >= 6
        val fragThreads = when {
            ig -> "1"
            maxConn > 0 -> maxConn.coerceIn(1, 16).toString()
            PerfTier.low -> "6"
            highNet -> "16"
            else -> "12"
        }
        r.addOption("--concurrent-fragments", fragThreads)
        if (limitRateKbps > 0) r.addOption("--limit-rate", "${limitRateKbps}K")
        if (!ig && !isYoutubeUrl(url)) r.addOption("--http-chunk-size", "10M")
        r.addOption("--retries", if (ig) "1" else "5")
        r.addOption("--fragment-retries", if (ig) "1" else "10")
        r.addOption("--extractor-retries", if (ig) "1" else "3")
        if (ig) r.addOption("--sleep-requests", "1.5")
        r.addOption("--socket-timeout", "15")
        r.addOption("--buffer-size", if (PerfTier.low) "64K" else "256K")
        // Sites with their own extractor (YouTube, Instagram ...) manage their own headers.
        // For every other site the browser's identity keeps cookies / CDN checks consistent.
        if (!ua.isNullOrBlank() && !isItemUrl(url)) r.addOption("--user-agent", ua)
        if (!referer.isNullOrBlank()) r.addOption("--referer", referer)
        // Retry ladder for YouTube (profile 0 = engine defaults, which yt-dlp keeps current with every
        // release). Later attempts ask for other clients, but ONLY ones whose streams work without a
        // PO token. Never list android_vr (every one of its formats answers 403 since Aug 2026), mweb,
        // ios or android here: they need a PO token, so asking for them only produces 403 links (and a
        // list without "default" also drops the newer default clients such as visionos / tv_samsung).
        // A client name an older engine does not know is skipped by yt-dlp, never an error.
        attachYoutubeJsRuntime(ctx, r, url)
        r.addOption("--no-write-subs")
        r.addOption("--no-write-auto-subs")
        r.addOption("--no-write-thumbnail")
        r.addOption("--no-write-info-json")
        val isYt = isYoutubeUrl(url)
        val ytPreferHls = isYt && profile == 2
        if (isYt) {
            // Always pin IPv4 on YouTube so player response IP == googlevideo CDN IP (eliminates dual-stack IPv6 403s!).
            r.addOption("--force-ipv4")
            when (profile) {
                0 -> r.addOption("--extractor-args", "youtube:skip=translated_subs,dash")
                1 -> r.addOption("--extractor-args", "youtube:skip=translated_subs;player_client=tv,web_embedded,tv_samsung,visionos")
                2 -> r.addOption("--extractor-args", "youtube:skip=translated_subs;player_client=web_safari,ios_producer,tv,default")
            }
        }
        r.addOption("-o", dir.absolutePath + "/%(title).100B" + tag + ".%(ext)s")
        cookies?.let { r.addOption("--cookies", it.absolutePath) }
        val protoSort = if (ytPreferHls) "proto:m3u8," else ""
        // H.264 + AAC first: plays everywhere (including the built-in player) and is hardware decoded.
        when (q) {
            YtQuality.BEST -> {
                // 4K / 8K (and "best"): yt-dlp ranks AV1 above VP9, but most phones cannot decode AV1 at that size
                // (the saved 8K file then fails with DECODER_INIT_FAILED). VP9 first, AV1 only when nothing else exists.
                if (height >= 2160 || height <= 0) r.addOption("-f", "bv*[vcodec!^=av01]+ba/bv*+ba/b")
                else r.addOption("-f", "bv*+ba/b")
                when {
                    // HDR: highest HDR stream at that height; MKV keeps the HDR colour data intact.
                    hdr && height > 0 -> {
                        r.addOption("-S", "res:$height,${protoSort}hdr:12,acodec:m4a")
                        r.addOption("--merge-output-format", "mkv")
                    }
                    // a chosen height: plain SDR (plays everywhere) at that height
                    height > 0 -> {
                        r.addOption("-S", "res:$height,${protoSort}vcodec:h264,acodec:m4a,+hdr")
                        r.addOption("--merge-output-format", "mp4")
                    }
                    // "best": the sharpest picture the video has, up to 4K (8K is never downloaded), SDR first
                    else -> {
                        r.addOption("-S", "res:${MediaTools.MAX_SHORT_SIDE},${protoSort}vcodec:h264,acodec:m4a,+hdr")
                        r.addOption("--merge-output-format", "mp4")
                    }
                }
            }
            YtQuality.P1080, YtQuality.P720, YtQuality.P480 -> {
                val h = if (height > 0) height else when (q) { YtQuality.P1080 -> 1080; YtQuality.P720 -> 720; else -> 480 }
                r.addOption("-f", "bv*+ba/b")
                r.addOption("-S", "res:$h,${protoSort}vcodec:h264,acodec:m4a,+hdr")
                r.addOption("--merge-output-format", "mp4")
            }
            YtQuality.MP3 -> {
                r.addOption("-f", "ba/b")
                r.addOption("-x")
                r.addOption("--audio-format", "mp3")
                r.addOption("--audio-quality", "192K")
            }
            YtQuality.M4A -> {
                r.addOption("-f", "ba[ext=m4a]/ba/b")
                r.addOption("-x")
                r.addOption("--audio-format", "m4a")
            }
        }
        return r
    }

    /**
     * The browser's own cookies, so logged-in / age-gated media works - EXCEPT on Instagram.
     * Replaying a signed-in Instagram session from yt-dlp (another TLS / request fingerprint)
     * gets the account flagged and banned, so Instagram is always looked up signed-out.
     */
    fun writeCookies(ctx: Context, id: Int, pageUrl: String, header: String?): File? {
        if (header.isNullOrBlank()) return null
        if (isHandsOffHost(pageUrl) || isNoCookieReplayHost(pageUrl)) return null
        return runCatching {
            val host = URI(pageUrl).host ?: return null
            val domain = "." + host.removePrefix("www.").removePrefix("m.")
            val secure = if (pageUrl.startsWith("https", true)) "TRUE" else "FALSE"
            val exp = System.currentTimeMillis() / 1000 + 31_536_000L
            val body = StringBuilder("# Netscape HTTP Cookie File\n")
            header.split(';').forEach { part ->
                val kv = part.trim()
                val i = kv.indexOf('=')
                if (i > 0) {
                    body.append(domain).append("\tTRUE\t/\t").append(secure).append('\t').append(exp)
                        .append('\t').append(kv.substring(0, i)).append('\t').append(kv.substring(i + 1))
                        .append('\n')
                }
            }
            File(ctx.cacheDir, "ytdlp_cookies_$id.txt").also { it.writeText(body.toString()) }
        }.getOrNull()
    }

    // ── Which pages the downloader should take over ──────────────────────────
    private val ITEM_PATTERNS = listOf(
        Regex("""^https?://([a-z0-9-]+\.)*youtube\.com/(watch\?|shorts/|live/|embed/)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://youtu\.be/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*instagram\.com/(([\w.]+/)?(p|reel|tv)/[\w-]+|reels/[\w-]+|share/(reel|p)/[\w-]+|stories/[\w.]+/\d+)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*facebook\.com/(watch/?\?|reel/|[^/]+/videos/|share/(v|r)/)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://fb\.watch/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*tiktok\.com/(@[^/]+/video/|t/|v/)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://(vm|vt)\.tiktok\.com/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*(twitter|x)\.com/[^/]+/status/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*vimeo\.com/\d+""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*reddit\.com/r/[^/]+/comments/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*dailymotion\.com/video/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*twitch\.tv/(videos/|[^/]+/clip/)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*threads\.(net|com)/(@[^/]+/post/|t/)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*(pinterest\.com/pin/|pin\.it/)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*streamable\.com/[a-z0-9]+""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*(bilibili\.com/video/|b23\.tv/)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*rumble\.com/v[a-z0-9]+""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*soundcloud\.com/[^/]+/[^/]+""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*(vk\.com/video|vkvideo\.ru/video)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*kick\.com/[^/]+/(videos|clips)/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://dai\.ly/[a-z0-9]+""", RegexOption.IGNORE_CASE),
        Regex("""^https?://(v\.)?redd\.it/[a-z0-9]+""", RegexOption.IGNORE_CASE),
        Regex("""^https?://player\.vimeo\.com/video/\d+""", RegexOption.IGNORE_CASE),
        Regex("""^https?://clips\.twitch\.tv/[a-z0-9_-]+""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*bsky\.app/profile/[^/]+/post/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*linkedin\.com/(posts/|feed/update/)""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*ted\.com/talks/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*rutube\.ru/video/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*loom\.com/share/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*imgur\.com/(gallery|a)/""", RegexOption.IGNORE_CASE),
        Regex("""^https?://([a-z0-9-]+\.)*(odysee\.com|bitchute\.com/video)/""", RegexOption.IGNORE_CASE),
        // ok.ru (Odnoklassniki): its player is an MSE / blob stream and the CDN links are signed, so the page is the source
        Regex("""^https?://([a-z0-9-]+\.)*(ok\.ru|odnoklassniki\.ru)/(video|videoembed|live|web-api/video/moviePlayer)/-?\d+""", RegexOption.IGNORE_CASE),
        // ok.ru opens a clicked video as a LAYER on the feed: the address stays /dk?st.cmd=movieLayer&...&st.mvId=<id>
        Regex("""^https?://([a-z0-9-]+\.)*(ok\.ru|odnoklassniki\.ru)/[^#]*[?&](st\.)?mvId=-?\d+""", RegexOption.IGNORE_CASE)
    )

    private val GH_TAG_RE = Regex("""/download/([^/]+)/yt-dlp""")
    private val LINKER_EXE_RE = Regex("""/([^/"]+)":""")
    private val LINKER_MISSING_LIB_RE = Regex("""library "([^"]+)" not found""")
    private val OK_HOST = Regex("""^https?://([a-z0-9-]+\.)*(ok\.ru|odnoklassniki\.ru)(/|$|\?)""", RegexOption.IGNORE_CASE)
    private val OK_ID_QUERY = Regex("""[?&](?:st\.)?mvId=(-?\d+)""", RegexOption.IGNORE_CASE)
    private val OK_ID_PATH = Regex("""/(?:video|videoembed|web-api/video/moviePlayer)/(-?\d+)""", RegexOption.IGNORE_CASE)

    fun isOkUrl(url: String?): Boolean = !url.isNullOrBlank() && OK_HOST.containsMatchIn(url)

    /** An ok.ru address that names ONE video (video page, embed, live, or the layer that opens over the feed). */
    fun isOkVideoPage(url: String?): Boolean = isOkUrl(url) && isItemUrl(url)

    /**
     * https://ok.ru/video/<id> for an ok.ru address that names ONE video: the plain page, the embed player, the
     * player API and - the common case - the video layer that opens over the feed (id in st.mvId). Else null.
     * (/live/ addresses are left alone: the engine takes them as they are.)
     */
    fun okVideoUrl(url: String?): String? {
        val u = url ?: return null
        if (!isOkUrl(u)) return null
        val id = OK_ID_QUERY.find(u)?.groupValues?.get(1) ?: OK_ID_PATH.find(u)?.groupValues?.get(1) ?: return null
        return "https://ok.ru/video/$id"
    }

    /** The address handed to yt-dlp: an ok.ru video layer becomes the plain video page its extractor understands. */
    fun enginePage(url: String): String = okVideoUrl(url) ?: url

    /** A page for ONE video/post on a site where raw stream links are separate, throttled or expiring. */
    fun isItemUrl(url: String?): Boolean =
        !url.isNullOrBlank() && ITEM_PATTERNS.any { it.containsMatchIn(url) }

    /** Adult / video sites that offer several qualities and are covered by the engine. */
    private val QUALITY_HOSTS = Regex(
        """^https?://([a-z0-9-]+\.)*(xhamster\d*\.(com|desi|desktop)|xham\w*\.\w+|xvideos\d*\.com|xnxx\d*\.com|pornhub\.(com|org)|redtube\.com|youporn\.com|spankbang\.(com|party)|eporner\.com|tube8\.com|txxx\.com|hqporner\.com|perverzija\.com|porntrex\.com|beeg\.com|tnaflix\.com|thumbzilla\.com|sxyprn\.(com|net)|noodlemagazine\.com|missav\.(ws|ai|com)|jable\.tv|hanime\.tv|rule34video\.com|faphouse\.com|motherless\.com|thisvid\.com|pornone\.com|4tube\.com|drtuber\.com)/""",
        RegexOption.IGNORE_CASE
    )

    /** Pages where the quality picker is worth asking the engine for the available heights. */
    fun isQualitySite(url: String?): Boolean =
        !url.isNullOrBlank() && (isItemUrl(url) || QUALITY_HOSTS.containsMatchIn(url))

    /** Instagram or Facebook: the Meta sites share one account, so both get the same quiet, signed-out treatment. */
    fun isMetaUrl(url: String?): Boolean =
        isInstagramUrl(url) || (!url.isNullOrBlank() &&
            META_FB_RE.containsMatchIn(url))

    fun isInstagramUrl(url: String?): Boolean =
        !url.isNullOrBlank() && INSTAGRAM_HOST_RE
            .containsMatchIn(url)

    fun isYoutubeUrl(url: String?): Boolean =
        !url.isNullOrBlank() && YOUTUBE_HOST_RE
            .containsMatchIn(url)

    /** Signed / chunked / expiring CDN links: yt-dlp's generic extractor can only save junk from them. */
    private val SIGNED_CDN_HOSTS = listOf(
        "googlevideo.com", "ytimg.com", "ggpht.com", "youtube.com", "youtu.be",
        "fbcdn.net", "cdninstagram.com", "tiktokcdn.com", "twimg.com"
    )

    /**
     * May [candidate] (a link the browser sniffed) be used as a BACKUP source for [pageUrl]?
     * Never for sites that have their own extractor (the page itself is the right source and a raw
     * stream is only half a video), and never for signed CDN links such as YouTube's
     * googlevideo "videoplayback" - those produced tiny "unknown_video" files.
     */
    fun isBackupSource(pageUrl: String?, candidate: String?): Boolean {
        if (candidate.isNullOrBlank() || !canTry(candidate)) return false
        if (isItemUrl(pageUrl)) return false
        val host = runCatching { URI(candidate).host }.getOrNull()?.lowercase() ?: return false
        // Blogger / Picasa videos on a NON-YouTube page are googlevideo links too, but they are whole files (video +
        // audio in one: itag 18 / 22 ...), not the separate halves YouTube serves - those save fine.
        val wholeFile = host.endsWith("googlevideo.com") && !isYoutubeUrl(pageUrl) &&
            MUXED_ITAG.containsMatchIn(candidate)
        if (!wholeFile) {
            if (SIGNED_CDN_HOSTS.any { host == it || host.endsWith(".$it") }) return false
            if (candidate.contains("/videoplayback", true)) return false
        }
        return true
    }

    private val MUXED_ITAG = Regex("""[?&]itag=(18|22|37|38|43|44|45|46|59|78)(&|$)""")

    /** Errors that no retry (other client, no cookies, other engine build) can fix. */
    fun isTerminalError(message: String?): Boolean {
        val m = message?.lowercase() ?: return false
        return m.contains("video unavailable") || m.contains("this video is not available") ||
            m.contains("private video") || m.contains("has been removed") ||
            m.contains("copyright") || m.contains("members-only") || m.contains("members only") ||
            m.contains("premieres in") || m.contains("live event will begin") ||
            m.contains("unsupported url") || m.contains("drm")
    }

    fun canTry(url: String?): Boolean =
        !url.isNullOrBlank() && (url.startsWith("http://", true) || url.startsWith("https://", true))

    // ── Result handling ──────────────────────────────────────────────────────
    private val TEMP_EXT = setOf("part", "ytdl", "temp", "tmp", "frag", "json", "meta")

    /** Smaller than this is an error body / stub, never a real video or audio file. */
    private const val MIN_MEDIA_BYTES = 2_048L

    /**
     * The finished file for [tag] (the template puts the tag right before the extension). The
     * extension may be odd (yt-dlp's generic extractor writes "unknown_video"), so any short word
     * is accepted here and [isUsableOutput] decides whether it is a real download.
     */
    fun findOutput(dir: File, tag: String): File? {
        val rx = Regex("""^.*${Regex.escape(tag)}\.([A-Za-z0-9_]{1,16})$""")
        return dir.listFiles()
            ?.filter { it.isFile && rx.matches(it.name) && it.extension.lowercase() !in TEMP_EXT }
            ?.maxByOrNull { it.length() }
    }

    /** True when [f] is a real media file and not a few-byte error page saved under a media name. */
    fun isUsableOutput(f: File?): Boolean = f != null && f.isFile && f.length() >= MIN_MEDIA_BYTES

    /** yt-dlp names unrecognised direct links *.unknown_video; players need a real extension. */
    fun normalizeExt(ext: String): String = when (ext.lowercase()) {
        "unknown_video", "unknown" -> "mp4"
        "unknown_audio" -> "m4a"
        else -> ext
    }

    fun deleteLeftovers(dir: File?, tag: String) {
        if (dir == null || tag.isBlank()) return
        runCatching { dir.listFiles()?.filter { it.name.contains(tag) }?.forEach { it.delete() } }
    }

    fun mimeFor(ext: String): String? = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        else -> null
    }

    /** yt-dlp breaks when a site changes; these messages mean "update and retry". */
    fun looksOutdated(message: String?): Boolean {
        val m = message?.lowercase() ?: return false
        return m.contains("unable to extract") || m.contains("nsig") ||
            m.contains("player response") || m.contains("signature extraction") ||
            m.contains("http error 403") || m.contains("403: forbidden") ||
            m.contains("forcing sabr") || m.contains("older than 90 days") ||
            m.contains("needs to be reloaded") || m.contains("requested format is not available") ||
            m.contains("js runtime") || m.contains("please report this issue")
    }

    /** The linker's message names the file and the reason; show both in a short line. */
    private fun linkErrorText(text: String): String {
        val one = text.lines().firstOrNull { it.contains("CANNOT LINK EXECUTABLE", ignoreCase = true) } ?: text
        val exe = LINKER_EXE_RE.find(one)?.groupValues?.get(1) ?: "engine"
        val reason = one.substringAfter("\": ", "").trim()
        val missing = LINKER_MISSING_LIB_RE.find(reason)?.groupValues?.get(1)
        val why = when {
            missing != null -> "missing $missing"
            reason.isNotBlank() -> reason.take(110)
            else -> "unknown reason"
        }
        return "Video engine can't start on this phone ($exe: $why). Settings → Video engine → Repair engine, then retry."
    }

    /** One readable line instead of a Python traceback. */
    fun friendlyError(raw: String?): String {
        val text = raw.orEmpty()
        if (text.contains("CANNOT LINK EXECUTABLE", ignoreCase = true)) return linkErrorText(text)
        val line = text.lines().lastOrNull { it.contains("ERROR", ignoreCase = true) }
            ?.substringAfter("ERROR:", text)?.trim()
            ?: text.lines().lastOrNull { it.isNotBlank() }?.trim()
            ?: "Download failed"
        val l = line.lowercase()
        return when {
            l.contains("sign in to confirm") || l.contains("not a bot") ->
                "The site asked for a sign-in check. Sign in to it in the browser, then retry."
            l.contains("[instagram]") && (l.contains("login") || l.contains("log in") || l.contains("private") ||
                l.contains("rate-limit") || l.contains("cookies")) ->
                "Instagram needs a login for this post. Aurex never uses your Instagram account for downloads, so only public posts can be saved."
            l.contains("[facebook]") && (l.contains("login") || l.contains("log in") || l.contains("private") ||
                l.contains("rate-limit") || l.contains("cookies")) ->
                "Facebook needs a login for this video. Aurex never uses your Facebook account for downloads, so only public videos can be saved."
            l.contains("login required") || l.contains("rate-limit reached") ||
                l.contains("private") || l.contains("log in") || l.contains("cookies") ->
                "This media needs a login. Sign in to the site in the browser, then retry."
            l.contains("http error 403") || l.contains("403: forbidden") ->
                "The site refused the video stream (HTTP 403). Open Settings → Downloads → Update now, then retry."
            l.contains("[youtube]") && (l.contains("no video formats") || l.contains("requested format is not available")) ->
                "YouTube gave no playable formats for this video (" + line.substringAfter("] ").take(110) + ")"
            l.contains("unsupported url") && (l.contains("youtube.com") || l.contains("youtu.be")) ->
                "Open a YouTube video (not the home page or a feed) and try again."
            l.contains("unsupported url") || l.contains("no video formats") || l.contains("no video could be found") ->
                "No downloadable video was found on this page."
            l.contains("ffmpeg") && (l.contains("not found") || l.contains("not installed")) ->
                "Audio/video merging is unavailable on this device."
            l.contains("unable to resolve host") || l.contains("timed out") || l.contains("network") ->
                "Network problem. Check the connection and retry."
            else -> line.take(160)
        }
    }
}
