package com.aurex.browser

import android.app.Activity
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

object PerfTier {
    const val TIER_LOW = 0
    const val TIER_BALANCED = 1
    const val TIER_HIGH = 2

    @Volatile var tier: Int = TIER_BALANCED
        private set
    @Volatile var userReducedMotion: Boolean = false
        private set
    @Volatile var systemReducedMotion: Boolean = false
        private set
    @Volatile var thermalWarm: Boolean = false
        private set
    @Volatile var powerSaveMode: Boolean = false
        private set

    @Volatile private var thermalRegistered: Boolean = false
    @Volatile private var powerReceiverRegistered: Boolean = false

    val reducedMotion: Boolean get() = userReducedMotion || systemReducedMotion
    val low: Boolean get() = tier == TIER_LOW || reducedMotion
    val lightGpu: Boolean get() = low || thermalWarm || powerSaveMode
    val balanced: Boolean get() = !low && tier == TIER_BALANCED

    fun label(): String = when {
        userReducedMotion -> "Reduced"
        tier == TIER_LOW -> "Low-RAM"
        tier == TIER_BALANCED -> "Balanced"
        else -> "High"
    }

    fun applyReducedMotion(on: Boolean) { userReducedMotion = on }

    fun refreshSystemMotion(ctx: Context) {
        val scale = runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
        systemReducedMotion = scale <= 0.01f
        powerSaveMode = runCatching { (ctx.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true }.getOrDefault(false)
    }

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        runCatching {
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val ramGb = info.totalMem / (1024f * 1024f * 1024f)
            val cores = Runtime.getRuntime().availableProcessors()
            val largeHeapMb = am.largeMemoryClass
            tier = when {
                am.isLowRamDevice || ramGb < 3.6f || cores <= 4 || largeHeapMb < 256 -> TIER_LOW
                Build.VERSION.SDK_INT < Build.VERSION_CODES.S || ramGb < 5.5f || cores <= 6 || largeHeapMb < 384 -> TIER_BALANCED
                else -> TIER_HIGH
            }
        }
        refreshSystemMotion(app)
        if (!thermalRegistered) {
            thermalRegistered = true
            runCatching {
                val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return@runCatching
                val main = Handler(Looper.getMainLooper())
                thermalWarm = pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
                pm.addThermalStatusListener { status ->
                    val warm = status >= PowerManager.THERMAL_STATUS_MODERATE
                    main.post { thermalWarm = warm }
                }
            }
        }
        if (!powerReceiverRegistered) {
            powerReceiverRegistered = true
            runCatching {
                val main = Handler(Looper.getMainLooper())
                val rx = object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, i: Intent?) {
                        val ps = runCatching { (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true }.getOrDefault(false)
                        main.post { powerSaveMode = ps }
                    }
                }
                ContextCompat.registerReceiver(app, rx, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            }
        }
    }
}

internal object StartupTimer {
    @Volatile var appStartUptimeMs: Long = 0L
        private set
    @Volatile var firstFrameMs: Long = -1L
        private set

    fun markAppStart() { if (appStartUptimeMs == 0L) appStartUptimeMs = SystemClock.uptimeMillis() }

    fun markFirstFrame(activity: Activity) {
        if (firstFrameMs >= 0L) return
        val base = if (appStartUptimeMs > 0L) appStartUptimeMs else SystemClock.uptimeMillis()
        firstFrameMs = (SystemClock.uptimeMillis() - base).coerceAtLeast(1L)
        runCatching { activity.reportFullyDrawn() }
        AurexCrashVault.info("Perf", "cold-start firstFrame=${firstFrameMs}ms tier=${PerfTier.label()}")
    }
}

internal object NetworkAdvisor {
    private data class NetSnap(
        val online: Boolean,
        val metered: Boolean,
        val dataSaver: Boolean,
        val slow: Boolean,
        val downstreamKbps: Int,
        val transport: String,
        val atMs: Long
    )
    @Volatile private var snap: NetSnap? = null

    fun invalidateCache() {
        snap = null
    }

    private fun readSnap(ctx: Context): NetSnap {
        val now = SystemClock.uptimeMillis()
        snap?.let { if (now - it.atMs < 2_500L) return it }
        val cm = runCatching { ctx.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        val s = if (cm == null) {
            NetSnap(online = true, metered = false, dataSaver = false, slow = false, downstreamKbps = 0, transport = "unknown", atMs = now)
        } else {
            val net = cm.activeNetwork
            val caps = net?.let { cm.getNetworkCapabilities(it) }
            val hasVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            val online = caps != null && (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) || hasVpn)
            val metered = runCatching { cm.isActiveNetworkMetered }.getOrDefault(false)
            val dataSaver = runCatching { cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED }.getOrDefault(false)
            val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val isEth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
            val isCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
            val isWifiOrEth = isWifi || isEth
            val downKbps = runCatching { caps?.linkDownstreamBandwidthKbps ?: 0 }.getOrDefault(0).coerceAtLeast(0)
            val transport = when {
                !online -> "offline"
                isEth -> "ethernet"
                isWifi -> "wifi"
                isCell -> "cellular"
                hasVpn -> "vpn"
                else -> "unknown"
            }
            val slow = when {
                caps == null -> true
                hasVpn || isWifiOrEth -> downKbps in 1..1_200
                else -> downKbps in 1..1_500
            }
            NetSnap(online, metered, dataSaver, slow, downKbps, transport, now)
        }
        snap = s
        return s
    }

    fun isOnline(ctx: Context): Boolean = readSnap(ctx).online
    fun isMetered(ctx: Context): Boolean = readSnap(ctx).metered
    fun isDataSaverOn(ctx: Context): Boolean = readSnap(ctx).dataSaver
    fun isSlowNetwork(ctx: Context): Boolean = readSnap(ctx).slow
    fun downstreamKbps(ctx: Context): Int = readSnap(ctx).downstreamKbps
    fun transportType(ctx: Context): String = readSnap(ctx).transport
    fun isSlowOrDataSaver(ctx: Context): Boolean = isDataSaverOn(ctx) || isSlowNetwork(ctx)
    fun shouldPrefetch(ctx: Context, networkAware: Boolean): Boolean =
        isOnline(ctx) && (!networkAware || (!isSlowOrDataSaver(ctx) && !isMetered(ctx)))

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

internal data class MemSnapshot(val totalMb: Int, val availMb: Int, val appMb: Int, val lowMemory: Boolean) {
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
    fun isTightMemory(ctx: Context): Boolean {
        val snap = snapshot(ctx)
        return snap.lowMemory || snap.freeRatio < 0.18f || snap.availMb < 420
    }
}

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
        runCatching { dir.walkTopDown().forEach { f -> if (f.isFile) sum += f.length() } }
        return sum
    }

    fun cacheSizeBytes(ctx: Context): Long {
        val app = ctx.applicationContext
        return dirSize(app.cacheDir) + dirSize(app.externalCacheDir)
    }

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
        pruneSubdir("clip", maxAgeMs = 24L * 3_600_000L, keepNewest = if (aggressive) 0 else 4)
        pruneSubdir("clipboard_images", maxAgeMs = 24L * 3_600_000L, keepNewest = if (aggressive) 0 else 4)
        pruneSubdir("vault_share", maxAgeMs = 2L * 3_600_000L, keepNewest = 0)
        val favCap = if (PerfTier.low) 8L * 1024L * 1024L else 14L * 1024L * 1024L
        freed += trimDirectory(File(cache, "favicons_v6"), capBytes = favCap, maxAgeMs = 30L * 86_400_000L)

        return freed
    }

    fun autoTrimIfNeeded(ctx: Context) {
        val app = ctx.applicationContext
        val sp = app.getSharedPreferences("liquid", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - sp.getLong(PREF_LAST_TRIM, 0L) < TRIM_INTERVAL_MS) return
        sp.edit().putLong(PREF_LAST_TRIM, now).apply()
        val freed = cleanStaleTempDirs(app, aggressive = false) +
            trimDirectory(app.cacheDir, capBytes(), maxAgeMs = 7L * 86_400_000L) +
            trimDirectory(app.externalCacheDir, 16L * 1024L * 1024L, maxAgeMs = 5L * 86_400_000L)
        if (freed > 0L) AurexCrashVault.info("Cache", "auto-trimmed ${freed / 1024} KB")
    }

    fun cleanOnExit(ctx: Context): Long {
        val app = ctx.applicationContext
        return cleanStaleTempDirs(app, aggressive = true) +
            trimDirectory(app.cacheDir, capBytes = 0L, maxAgeMs = 0L) +
            trimDirectory(app.externalCacheDir, capBytes = 0L, maxAgeMs = 0L)
    }

    fun cleanSmart(ctx: Context): Long {
        val app = ctx.applicationContext
        val freed = cleanStaleTempDirs(app, aggressive = true) +
            trimDirectory(app.cacheDir, 6L * 1024L * 1024L, maxAgeMs = 1L * 3_600_000L) +
            trimDirectory(app.externalCacheDir, 0L, maxAgeMs = 0L)
        AurexAdBlocker.trimCache()
        AurexMediaHub.invalidateScanCache()
        AurexHttp.trim()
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
                if (name.endsWith(".lock") || name.contains("Cookies")) return@forEach
                if (root.name != "favicons_v6" && f.parentFile?.name == "favicons_v6") return@forEach
                val isTemp = name.startsWith("ytdlp_cookies_") || name.endsWith(".tmp") || name.startsWith("shot_")
                if (isTemp || (maxAgeMs > 0L && now - f.lastModified() > maxAgeMs && name != "index")) {
                    val len = f.length()
                    if (runCatching { f.delete() }.getOrDefault(false)) freed += len
                } else files.add(f)
            }
        }
        var total = files.sumOf { it.length() }
        if (total > capBytes && files.isNotEmpty()) {
            files.sortBy { it.lastModified() }
            for (f in files) {
                if (total <= capBytes) break
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) { total -= len; freed += len }
            }
        }
        return freed
    }
}

internal object CrashVault {
    val rendererRecoveries: Int get() = AurexCrashVault.rendererRecoveries.get()
    fun recordRendererCrash() { AurexCrashVault.rendererRecoveries.incrementAndGet() }
    fun recordFatalCrash(ctx: Context, threadName: String, ex: Throwable) {
        AurexCrashVault.recordFatalCrash("JVM:$threadName", "${ex.javaClass.simpleName}: ${ex.message.orEmpty().take(180)}")
    }
}
