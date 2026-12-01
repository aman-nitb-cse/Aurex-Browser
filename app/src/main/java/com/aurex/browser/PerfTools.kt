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
import java.util.Locale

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
    fun isOnline(ctx: Context): Boolean {
        val cm = runCatching { ctx.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    fun isMetered(ctx: Context): Boolean {
        val cm = runCatching { ctx.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return false
        return runCatching { cm.isActiveNetworkMetered }.getOrDefault(false)
    }

    fun isDataSaverOn(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 24) return false
        val cm = runCatching { ctx.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return false
        return runCatching { cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED }.getOrDefault(false)
    }

    fun isSlowNetwork(ctx: Context): Boolean {
        val cm = runCatching { ctx.getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return false
        val net = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(net) ?: return false
        // VPN tun interfaces often report dummy low kernel link speeds (e.g. 100 kbps) even on fast Wi-Fi.
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        val downKbps = caps.linkDownstreamBandwidthKbps
        return downKbps in 1..2_500
    }

    /** True when background prefetches / warmups are safe without wasting mobile data or battery. */
    fun shouldPrefetch(ctx: Context, networkAware: Boolean): Boolean {
        if (!isOnline(ctx)) return false
        if (!networkAware) return true
        if (isDataSaverOn(ctx)) return false
        if (isMetered(ctx) && (PerfTier.low || isSlowNetwork(ctx))) return false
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
        PerfTier.TIER_LOW -> 64L * 1024L * 1024L
        PerfTier.TIER_BALANCED -> 128L * 1024L * 1024L
        else -> 192L * 1024L * 1024L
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

    /** Automatic background cache house-keeping (runs at most once per 12h off the main thread). */
    fun autoTrimIfNeeded(ctx: Context) {
        val app = ctx.applicationContext
        val sp = app.getSharedPreferences("liquid", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - sp.getLong(PREF_LAST_TRIM, 0L) < TRIM_INTERVAL_MS) return
        sp.edit().putLong(PREF_LAST_TRIM, now).apply()
        val freed = trimDirectory(app.cacheDir, capBytes(), maxAgeMs = 7L * 86_400_000L) +
            trimDirectory(app.externalCacheDir, 24L * 1024L * 1024L, maxAgeMs = 5L * 86_400_000L)
        if (freed > 0L) {
            AppLog.info("Cache", "auto-trimmed ${freed / 1024} KB")
        }
    }

    /** Explicit user-triggered smart clean: evicts temp files & excess HTTP cache cleanly. */
    fun cleanSmart(ctx: Context): Long {
        val app = ctx.applicationContext
        val freed = trimDirectory(app.cacheDir, 8L * 1024L * 1024L, maxAgeMs = 1L * 3_600_000L) +
            trimDirectory(app.externalCacheDir, 0L, maxAgeMs = 0L)
        Favicons.trim(aggressive = false)
        AurexHttp.trim()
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
                // Never delete active WebView lock files
                if (name.endsWith(".lock") || name.contains("Cookies")) return@forEach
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

// ── 6. Lightweight Cross-Device Performance Benchmark ────────────────────────

internal data class BenchmarkReport(
    val device: String,
    val tier: String,
    val coldStartMs: Long,
    val ramLine: String,
    val tabsLine: String,
    val cacheMb: String,
    val network: String,
    val cpuOpsPerMs: Int,
    val filterChecksPerMs: Int,
    val storageMbPerSec: Int,
    val rendererRecoveries: Int
) {
    fun toCopyText(): String = buildString {
        appendLine("=== Aurex Performance Benchmark ===")
        appendLine("Device: $device · Tier: $tier")
        appendLine("Cold start: ${if (coldStartMs > 0) "${coldStartMs} ms" else "N/A"}")
        appendLine("Memory: $ramLine · Tabs: $tabsLine")
        appendLine("Cache: $cacheMb · Network: $network")
        appendLine("CPU score: $cpuOpsPerMs k-ops/ms")
        appendLine("Adblock engine: $filterChecksPerMs URLs/ms")
        appendLine("Storage I/O: $storageMbPerSec MB/s")
        appendLine("Renderer recoveries: $rendererRecoveries")
    }.trim()
}

internal object PerfBenchmark {
    /** Runs a quick ~100ms off-main-thread benchmark for comparing Aurex across Android devices. */
    fun run(ctx: Context, s: BrowserState): BenchmarkReport {
        val app = ctx.applicationContext

        // 1. CPU integer/bitmix throughput (~25ms)
        val cpuStart = SystemClock.elapsedRealtimeNanos()
        var acc = 0x9E3779B9L
        val cpuIters = 250_000
        for (i in 1..cpuIters) {
            acc = (acc xor (i.toLong() * 0x5851F42D4C957F2DL))
            acc = (acc shl 13) xor (acc ushr 7)
        }
        val cpuMs = ((SystemClock.elapsedRealtimeNanos() - cpuStart) / 1_000_000.0).coerceAtLeast(0.5)
        val cpuKopsPerMs = ((cpuIters / 1000.0) / cpuMs).toInt().coerceAtLeast(1) + if (acc == 0L) 1 else 0

        // 2. AdBlocker URL-filter matching throughput
        val sampleUrls = arrayOf(
            "https://doubleclick.net/gampad/ads?sz=300x250",
            "https://www.google-analytics.com/analytics.js",
            "https://en.wikipedia.org/wiki/Android",
            "https://cdn.jsdelivr.net/npm/react/index.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://github.com/aman-nitb-cse/Aurex-Browser"
        )
        val flStart = SystemClock.elapsedRealtimeNanos()
        val flChecks = 2_400
        var blockedHits = 0
        for (i in 0 until flChecks) {
            if (s.blocker.shouldBlock(sampleUrls[i % sampleUrls.size])) blockedHits++
        }
        val flMs = ((SystemClock.elapsedRealtimeNanos() - flStart) / 1_000_000.0).coerceAtLeast(0.5)
        val filterPerMs = (flChecks / flMs).toInt().coerceAtLeast(1) + if (blockedHits < 0) 1 else 0

        // 3. Local flash storage sequential 1 MB write + read speed
        val tmp = File(app.cacheDir, "ax_bench_${System.nanoTime()}.tmp")
        val payload = ByteArray(1024 * 1024) { (it and 0xFF).toByte() }
        val ioStart = SystemClock.elapsedRealtimeNanos()
        runCatching {
            tmp.writeBytes(payload)
            tmp.readBytes()
        }
        val ioSec = ((SystemClock.elapsedRealtimeNanos() - ioStart) / 1_000_000_000.0).coerceAtLeast(0.001)
        runCatching { tmp.delete() }
        val storageMbPerSec = (2.0 / ioSec).toInt().coerceIn(1, 5000)

        val mem = MemoryWatchdog.snapshot(app)
        val tabStats = s.tabMemoryStats()
        val cacheBytes = CacheManager.cacheSizeBytes(app)

        return BenchmarkReport(
            device = "${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})",
            tier = PerfTier.label(),
            coldStartMs = StartupTimer.firstFrameMs,
            ramLine = "${mem.appMb} MB app · ${mem.availMb}/${mem.totalMb} MB free",
            tabsLine = "${tabStats.activeWebViews} active / ${tabStats.sleepingTabs} sleeping",
            cacheMb = String.format(Locale.US, "%.1f MB", cacheBytes / 1_048_576.0),
            network = NetworkAdvisor.statusLabel(app),
            cpuOpsPerMs = cpuKopsPerMs,
            filterChecksPerMs = filterPerMs,
            storageMbPerSec = storageMbPerSec,
            rendererRecoveries = CrashVault.rendererRecoveries
        )
    }
}
