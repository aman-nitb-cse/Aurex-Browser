package com.aurex.browser

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import java.io.File

// ── 1. Cold-Start Telemetry ──────────────────────────────────────────────────

internal object StartupTimer {
    @Volatile var appStartUptimeMs: Long = 0L
        private set
    @Volatile var firstFrameMs: Long = -1L
        private set

    fun markAppStart() {
        if (appStartUptimeMs == 0L) appStartUptimeMs = SystemClock.uptimeMillis()
    }

    fun markFirstFrame(activity: Activity) {
        if (firstFrameMs >= 0L) return
        val base = if (appStartUptimeMs > 0L) appStartUptimeMs else SystemClock.uptimeMillis()
        firstFrameMs = (SystemClock.uptimeMillis() - base).coerceAtLeast(1L)
        runCatching { activity.reportFullyDrawn() }
        AppLog.info("Perf", "cold-start firstFrame=${firstFrameMs}ms tier=${PerfTier.label()}")
    }
}

// ── 2. Network-Aware Resource Loading Advisor ────────────────────────────────

internal object NetworkAdvisor {
    private data class NetSnap(
        val online: Boolean,
        val metered: Boolean,
        val dataSaver: Boolean,
        val slow: Boolean,
        val atMs: Long
    )
    @Volatile private var snap: NetSnap? = null

    private fun readSnap(ctx: Context): NetSnap {
        val now = SystemClock.uptimeMillis()
        snap?.let { if (now - it.atMs < 2_500L) return it }
        val cm = runCatching { ctx.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        val s = if (cm == null) {
            NetSnap(online = true, metered = false, dataSaver = false, slow = false, atMs = now)
        } else {
            val net = cm.activeNetwork
            val caps = net?.let { cm.getNetworkCapabilities(it) }
            val hasVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            val online = caps != null && (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) || hasVpn)
            val metered = runCatching { cm.isActiveNetworkMetered }.getOrDefault(false)
            val dataSaver = Build.VERSION.SDK_INT >= 24 &&
                runCatching { cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED }.getOrDefault(false)
            val isWifiOrEth = caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            val slow = when {
                caps == null -> true
                hasVpn || isWifiOrEth -> false
                else -> caps.linkDownstreamBandwidthKbps in 1..1_200
            }
            NetSnap(online, metered, dataSaver, slow, now)
        }
        snap = s
        return s
    }

    fun isOnline(ctx: Context): Boolean = readSnap(ctx).online

    fun isMetered(ctx: Context): Boolean = readSnap(ctx).metered

    fun isDataSaverOn(ctx: Context): Boolean = readSnap(ctx).dataSaver

    fun isSlowNetwork(ctx: Context): Boolean = readSnap(ctx).slow

    /** True when the active link is slow, congested, or Android Data Saver is enabled. */
    fun isSlowOrDataSaver(ctx: Context): Boolean = isDataSaverOn(ctx) || isSlowNetwork(ctx)

    /** True when background prefetches / warmups are safe without wasting mobile data or slowing active browsing. */
    fun shouldPrefetch(ctx: Context, networkAware: Boolean): Boolean {
        if (!isOnline(ctx)) return false
        if (!networkAware) return true
        if (isSlowOrDataSaver(ctx)) return false
        return !isMetered(ctx)
    }

    fun statusLabel(ctx: Context): String {
        val cm = runCatching { ctx.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return "Unknown"
        val net = cm.activeNetwork ?: return "Offline"
        val caps = cm.getNetworkCapabilities(net) ?: return "Offline"
        val hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !hasVpn) return "Offline"
        val base = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            hasVpn -> "VPN"
            else -> "Online"
        }
        val transport = if (hasVpn && base != "VPN") "$base · VPN" else base
        return when {
            isDataSaverOn(ctx) -> "$transport · Data Saver"
            isMetered(ctx) -> "$transport · Metered"
            else -> transport
        }
    }
}

// ── 3. Memory Watchdog (Live RAM Telemetry) ──────────────────────────────────

internal data class MemSnapshot(
    val totalMb: Int,
    val availMb: Int,
    val appMb: Int,
    val lowMemory: Boolean
) {
    val freeRatio: Float get() = if (totalMb > 0) availMb.toFloat() / totalMb.toFloat() else 0.5f
}

internal object MemoryWatchdog {
    fun snapshot(ctx: Context): MemSnapshot {
        val am = runCatching { ctx.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }.getOrNull()
        val mi = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(mi) }
        val totalMb = (mi.totalMem / 1_048_576L).toInt().coerceAtLeast(1)
        val availMb = (mi.availMem / 1_048_576L).toInt().coerceAtLeast(0)
        val rt = Runtime.getRuntime()
        val javaBytes = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val nativeBytes = runCatching { Debug.getNativeHeapAllocatedSize() }.getOrDefault(0L)
        val appMb = ((javaBytes + nativeBytes) / 1_048_576L).toInt().coerceAtLeast(1)
        return MemSnapshot(totalMb, availMb, appMb, mi.lowMemory)
    }

    /** True when the device is running short on free RAM and background tabs should hibernate proactively. */
    fun isTightMemory(ctx: Context): Boolean {
        val snap = snapshot(ctx)
        return snap.lowMemory || snap.freeRatio < 0.18f || snap.availMb < 420
    }
}

// ── 4. Intelligent LRU Cache Manager ─────────────────────────────────────────

internal object CacheManager {
    private const val PREF_LAST_TRIM = "cacheLastTrimAt"
    private const val TRIM_INTERVAL_MS = 12L * 3_600_000L

    private fun capBytes(): Long = when (PerfTier.tier) {
        PerfTier.TIER_LOW -> 32L * 1024L * 1024L
        PerfTier.TIER_BALANCED -> 80L * 1024L * 1024L
        else -> 140L * 1024L * 1024L
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var sum = 0L
        runCatching {
            dir.walkTopDown().forEach { f -> if (f.isFile) sum += f.length() }
        }
        return sum
    }

    fun cacheSizeBytes(ctx: Context): Long {
        val app = ctx.applicationContext
        return dirSize(app.cacheDir) + dirSize(app.externalCacheDir)
    }

    /** Cleans expired temporary artifacts (update APKs, screenshots, clipboard images, vault shares, cookies). */
    fun cleanStaleTempDirs(ctx: Context, aggressive: Boolean = false): Long {
        val cache = ctx.applicationContext.cacheDir
        val now = System.currentTimeMillis()
        var freed = 0L
        fun pruneSubdir(sub: String, maxAgeMs: Long, keepNewest: Int = 0) {
            val dir = File(cache, sub)
            if (!dir.isDirectory) return
            val kids = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
            kids.forEachIndexed { idx, f ->
                val expired = aggressive || idx >= keepNewest || (maxAgeMs > 0L && now - f.lastModified() > maxAgeMs)
                if (expired) {
                    val len = f.length()
                    if (runCatching { f.delete() }.getOrDefault(false)) freed += len
                }
            }
        }
        pruneSubdir("update", maxAgeMs = 24L * 3_600_000L, keepNewest = if (aggressive) 0 else 1)
        pruneSubdir("shots", maxAgeMs = 2L * 3_600_000L, keepNewest = if (aggressive) 0 else 2)
        val shotSessions = File(cache, "shot_sessions")
        if (shotSessions.isDirectory) {
            shotSessions.listFiles()?.forEach { subDir ->
                if (aggressive || now - subDir.lastModified() > 2L * 3_600_000L) {
                    val sz = dirSize(subDir)
                    if (runCatching { subDir.deleteRecursively() }.getOrDefault(false)) freed += sz
                }
            }
        }
        pruneSubdir("clipboard_images", maxAgeMs = 24L * 3_600_000L, keepNewest = if (aggressive) 0 else 4)
        pruneSubdir("vault_share", maxAgeMs = 2L * 3_600_000L, keepNewest = 0)
        // Enforce LRU caps on favicon & YouTube thumbnail disk caches
        val favCap = if (PerfTier.low) 8L * 1024L * 1024L else 14L * 1024L * 1024L
        val ytCap = if (aggressive) 0L else if (PerfTier.low) 2L * 1024L * 1024L else 4L * 1024L * 1024L
        freed += trimDirectory(File(cache, "favicons_v6"), capBytes = favCap, maxAgeMs = 30L * 86_400_000L)
        freed += trimDirectory(File(cache, "yt_thumbs"), capBytes = ytCap, maxAgeMs = 7L * 86_400_000L)
        // Reclaim abandoned HLS .parts folders & expired .ckpt sidecars left by killed downloads
        val dlDir = ctx.applicationContext.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
        if (dlDir != null && dlDir.isDirectory) {
            val activeItems = DownloadManager.current?.items?.toList().orEmpty()
            val activeParts = activeItems.filter { it.status == DlStatus.RUNNING || it.status == DlStatus.PAUSED || it.status == DlStatus.QUEUED }
                .map { ".${it.file.name}.parts" }.toHashSet()
            val activeCkpts = activeItems.filter { it.status == DlStatus.RUNNING || it.status == DlStatus.PAUSED || it.status == DlStatus.QUEUED }
                .map { ".${it.file.name}.ckpt" }.toHashSet()
            val stalePartsAge = if (aggressive) 1L * 3_600_000L else 6L * 3_600_000L
            dlDir.listFiles()?.forEach { f ->
                val nm = f.name
                if (f.isDirectory && nm.endsWith(".parts") && nm !in activeParts && now - f.lastModified() > stalePartsAge) {
                    freed += dirSize(f)
                    runCatching { f.deleteRecursively() }
                } else if (f.isFile && (nm.endsWith(".ckpt") || nm.endsWith(".ckpt.tmp")) && nm !in activeCkpts && now - f.lastModified() > 24L * 3_600_000L) {
                    val len = f.length()
                    if (runCatching { f.delete() }.getOrDefault(false)) freed += len
                }
            }
        }
        return freed
    }

    /** Automatic background cache & storage house-keeping (runs at most once per 12h off the main thread). */
    fun autoTrimIfNeeded(ctx: Context) {
        val app = ctx.applicationContext
        val sp = app.getSharedPreferences("liquid", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - sp.getLong(PREF_LAST_TRIM, 0L) < TRIM_INTERVAL_MS) return
        sp.edit().putLong(PREF_LAST_TRIM, now).apply()
        val freed = cleanStaleTempDirs(app, aggressive = false) +
            trimDirectory(app.cacheDir, capBytes(), maxAgeMs = 7L * 86_400_000L) +
            trimDirectory(app.externalCacheDir, 16L * 1024L * 1024L, maxAgeMs = 5L * 86_400_000L)
        if (freed > 0L) {
            AppLog.info("Cache", "auto-trimmed ${freed / 1024} KB")
        }
    }

    /** Explicit user-triggered smart clean: evicts temp files, excess HTTP cache & trims in-memory RAM caches cleanly. */
    fun cleanSmart(ctx: Context): Long {
        val app = ctx.applicationContext
        val freed = cleanStaleTempDirs(app, aggressive = true) +
            trimDirectory(app.cacheDir, 6L * 1024L * 1024L, maxAgeMs = 1L * 3_600_000L) +
            trimDirectory(app.externalCacheDir, 0L, maxAgeMs = 0L)
        Favicons.trim(aggressive = false)
        MediaHubStore.trimCaches(aggressive = false)
        VideoVault.trim(aggressive = false)
        YtDlpEngine.trimCache(aggressive = false)
        SearchSuggestions.trim(aggressive = true)
        AurexHttp.trim()
        OkHttpStreamDataSource.trim()
        DownloadManager.trimSockets()
        return freed
    }

    private fun trimDirectory(root: File?, capBytes: Long, maxAgeMs: Long): Long {
        if (root == null || !root.isDirectory) return 0L
        val now = System.currentTimeMillis()
        var freed = 0L
        val files = ArrayList<File>()
        runCatching {
            root.walkTopDown().forEach { f ->
                if (!f.isFile) return@forEach
                val name = f.name
                // Never delete active WebView lock files, cookies, or active favicons during root sweep
                if (name.endsWith(".lock") || name.contains("Cookies")) return@forEach
                if (root.name != "favicons_v6" && f.parentFile?.name == "favicons_v6") return@forEach
                val isTemp = name.startsWith("ytdlp_cookies_") || name.endsWith(".tmp") || name.startsWith("shot_")
                if (isTemp || (maxAgeMs > 0L && now - f.lastModified() > maxAgeMs && name != "index")) {
                    val len = f.length()
                    if (runCatching { f.delete() }.getOrDefault(false)) freed += len
                } else {
                    files.add(f)
                }
            }
        }
        var total = files.sumOf { it.length() }
        if (total > capBytes && files.isNotEmpty()) {
            files.sortBy { it.lastModified() }
            for (f in files) {
                if (total <= capBytes) break
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    total -= len
                    freed += len
                }
            }
        }
        return freed
    }
}

// ── 5. Crash Recovery & Error Telemetry ──────────────────────────────────────

internal object CrashVault {
    private const val FILE_NAME = "last_crash.txt"
    @Volatile var rendererRecoveries: Int = 0
        private set

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, FILE_NAME)

    fun recordFatalCrash(ctx: Context, threadName: String, ex: Throwable) {
        runCatching {
            val summary = "${System.currentTimeMillis()}|$threadName|${ex.javaClass.simpleName}: ${ex.message.orEmpty().take(180)}"
            file(ctx).writeText(summary)
        }
    }

    fun recordRendererCrash() {
        rendererRecoveries++
    }

    /** Consumes and returns a short summary if the previous run ended in an uncaught crash. */
    fun consumeLastCrashSummary(ctx: Context): String? {
        val f = file(ctx)
        if (!f.isFile) return null
        val text = runCatching { f.readText().trim() }.getOrNull().orEmpty()
        runCatching { f.delete() }
        if (text.isBlank()) return null
        val parts = text.split('|', limit = 3)
        return parts.getOrNull(2)?.takeIf { it.isNotBlank() } ?: text.take(120)
    }
}
