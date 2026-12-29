package com.aurex.browser

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.core.content.pm.PackageInfoCompat
import androidx.webkit.WebViewCompat
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object AurexCrashVault {
    private const val MAX_LOG_BYTES = 32 * 1024L
    private const val MAX_MSG = 1800
    private const val MAX_CRUMBS = 32
    private const val WINDOW_MS = 15 * 60 * 1000L // Keep recent 15 min window compact
    private val lock = Any()
    private val crumbLock = Any()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aurex-crash-log").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val crumbs = ArrayDeque<Pair<Long, String>>(MAX_CRUMBS + 2)

    @Volatile private var logFile: File? = null
    @Volatile private var crashFile: File? = null
    @Volatile private var prevCrashLogFile: File? = null
    @Volatile private var appForeground = true
    @Volatile private var prevSessionCrashed = false
    private val watchdogStarted = AtomicBoolean(false)
    private val lastJsErrMs = AtomicLong(0L)

    // Session anomaly counters (surfaced in Diagnostic Report header)
    val rendererRecoveries = AtomicInteger(0)
    val mainThreadStalls = AtomicInteger(0)
    val webErrors = AtomicInteger(0)
    val jsErrors = AtomicInteger(0)
    val mediaErrors = AtomicInteger(0)
    val memoryTrimEvents = AtomicInteger(0)

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(lock) {
            if (logFile != null) return
            val lf = File(app.filesDir, "aurex_log.txt")
            val cf = File(app.filesDir, "last_crash.txt")
            val pcf = File(app.filesDir, "prev_crash_session.txt")
            val metaFile = File(app.filesDir, "aurex_last_start.txt")
            logFile = lf
            crashFile = cf
            prevCrashLogFile = pcf

            val lastStartMs = runCatching { metaFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() ?: 0L }.getOrDefault(0L)
            val crashed = detectPreviousCrash(app, cf, lastStartMs)
            prevSessionCrashed = crashed
            if (crashed) {
                // Preserve previous session tail alongside the crash so root-cause context is never lost
                val prevTail = runCatching { lf.takeIf { it.isFile }?.readText().orEmpty().takeLast(5000).trim() }.getOrDefault("")
                if (prevTail.isNotEmpty()) {
                    runCatching { pcf.writeText(prevTail) }
                }
            } else {
                // Clean restart: wipe old session noise so copied logs stay short & focused
                runCatching { pcf.delete() }
            }
            // Start current session log fresh
            runCatching { lf.writeText("") }
            runCatching { metaFile.writeText(System.currentTimeMillis().toString()) }
        }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, ex ->
            runCatching { recordFatalCrash("JVM:${t.name}", stackOf(ex)) }
            prev?.uncaughtException(t, ex)
        }
        info("App", "start · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        startMainThreadWatchdog()
    }

    private fun detectPreviousCrash(app: Context, cf: File, lastStartMs: Long): Boolean {
        if (cf.isFile && cf.length() > 0L) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val abnormal = runCatching {
                val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching false
                val latest = am.getHistoricalProcessExitReasons(app.packageName, 0, 1).firstOrNull() ?: return@runCatching false
                if (lastStartMs > 0L && latest.timestamp < lastStartMs) return@runCatching false
                when (latest.reason) {
                    ApplicationExitInfo.REASON_ANR,
                    ApplicationExitInfo.REASON_CRASH,
                    ApplicationExitInfo.REASON_CRASH_NATIVE,
                    ApplicationExitInfo.REASON_LOW_MEMORY,
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
                    ApplicationExitInfo.REASON_SIGNALED -> true
                    else -> false
                }
            }.getOrDefault(false)
            if (abnormal) return true
        }
        return false
    }

    fun setForeground(fg: Boolean) {
        if (appForeground != fg) {
            appForeground = fg
            crumb("Lifecycle", if (fg) "foreground" else "background")
        }
    }

    /**
     * Ultra-lightweight UI-thread freeze / ANR watchdog.
     * Sleeps completely while app is backgrounded (0% background battery impact).
     * While foregrounded, pings Main Looper every 1.5s; if unanswered for >=1.2s,
     * snapshots the Main Thread stack trace so UI freezes are caught immediately.
     */
    private fun startMainThreadWatchdog() {
        if (!watchdogStarted.compareAndSet(false, true)) return
        Thread({
            var reportedCurrentStall = false
            while (true) {
                try {
                    Thread.sleep(1500L)
                    if (!appForeground || Debug.isDebuggerConnected()) {
                        reportedCurrentStall = false
                        continue
                    }
                    val responded = AtomicBoolean(false)
                    val pingStart = SystemClock.uptimeMillis()
                    mainHandler.post { responded.set(true) }
                    Thread.sleep(1200L)
                    if (!responded.get() && appForeground && !Debug.isDebuggerConnected()) {
                        if (!reportedCurrentStall) {
                            reportedCurrentStall = true
                            val elapsed = SystemClock.uptimeMillis() - pingStart
                            val count = mainThreadStalls.incrementAndGet()
                            val stack = Looper.getMainLooper().thread.stackTrace
                                .take(12)
                                .joinToString("\n  at ") { it.toString() }
                            warn("Freeze", "Main thread stall #$count (>=${elapsed}ms)\n  at $stack")
                        }
                    } else {
                        reportedCurrentStall = false
                    }
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Throwable) {
                    // Never crash the watchdog thread
                }
            }
        }, "aurex-freeze-watchdog").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    fun info(tag: String, msg: String) = append("I", tag, msg)
    fun warn(tag: String, msg: String) = append("W", tag, msg)
    fun error(tag: String, msg: String) = append("E", tag, msg)

    /** Zero-disk-I/O in-memory ring buffer for high-frequency breadcrumbs (15-min rolling window). */
    fun crumb(tag: String, msg: String) {
        val now = System.currentTimeMillis()
        val ts = synchronized(fmt) { fmt.format(Date(now)) }
        val entry = "$ts $tag: ${msg.take(180)}"
        synchronized(crumbLock) {
            if (crumbs.size >= MAX_CRUMBS) crumbs.removeFirst()
            crumbs.addLast(now to entry)
        }
    }

    fun recordRendererGone(source: String, crashed: Boolean, hostOrDetail: String) {
        val n = rendererRecoveries.incrementAndGet()
        val clean = sanitizeHost(hostOrDetail)
        warn("WebView", "renderer gone #$n · src=$source crashed=$crashed host=$clean")
    }

    fun recordWebError(hostOrUrl: String, code: Int, desc: String, isIncognito: Boolean = false) {
        webErrors.incrementAndGet()
        val host = if (isIncognito) "<private>" else sanitizeHost(hostOrUrl)
        warn("WebErr", "code=$code host=$host desc=${desc.take(120)}")
    }

    fun recordJsError(hostOrUrl: String, msg: String, line: Int, isIncognito: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        jsErrors.incrementAndGet()
        if (now - lastJsErrMs.get() < 2000L) return
        lastJsErrMs.set(now)
        val host = if (isIncognito) "<private>" else sanitizeHost(hostOrUrl)
        crumb("JSErr", "host=$host L$line ${msg.take(140)}")
    }

    fun recordMediaError(source: String, code: String, detail: String) {
        mediaErrors.incrementAndGet()
        warn("MediaErr", "src=$source code=$code ${detail.take(180)}")
    }

    fun recordMemoryTrim(level: Int) {
        memoryTrimEvents.incrementAndGet()
        val label = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE"
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW"
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL"
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE"
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE"
            else -> "LEVEL_$level"
        }
        crumb("MemTrim", label)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            warn("MemTrim", "OS memory pressure: $label")
        }
    }

    private fun sanitizeHost(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return "-"
        return runCatching {
            val u = android.net.Uri.parse(s)
            val h = u.host
            if (!h.isNullOrBlank()) h else s.substringBefore('?').substringBefore('#').take(80)
        }.getOrElse { s.substringBefore('?').take(80) }
    }

    private fun stackOf(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString().take(3200)
    }

    fun recordFatalCrash(source: String, detail: String) {
        val cf = crashFile ?: return
        val line = "=== Fatal Crash · ${Date()} · $source ===\n${detail.take(3200)}\n"
        synchronized(lock) {
            runCatching { cf.writeText(line) }
        }
        appendSync("E", "Crash/$source", detail)
    }

    fun readLastCrash(): String = synchronized(lock) {
        crashFile?.takeIf { it.isFile }?.readText().orEmpty().trim()
    }

    fun clearLastCrash() = synchronized(lock) {
        runCatching { crashFile?.delete() }
        runCatching { prevCrashLogFile?.delete() }
    }

    fun clearLog() = synchronized(lock) {
        runCatching { logFile?.writeText("") }
        runCatching { crashFile?.delete() }
        runCatching { prevCrashLogFile?.delete() }
        synchronized(crumbLock) { crumbs.clear() }
        rendererRecoveries.set(0)
        mainThreadStalls.set(0)
        webErrors.set(0)
        jsErrors.set(0)
        mediaErrors.set(0)
        memoryTrimEvents.set(0)
    }

    private fun append(level: String, tag: String, msg: String) {
        val f = logFile ?: return
        val clipped = msg.take(MAX_MSG)
        runCatching { writer.execute { writeLine(f, level, tag, clipped) } }
    }

    private fun appendSync(level: String, tag: String, msg: String) {
        val f = logFile ?: return
        writeLine(f, level, tag, msg.take(MAX_MSG))
    }

    private fun writeLine(f: File, level: String, tag: String, clipped: String) {
        synchronized(lock) {
            runCatching {
                val ts = synchronized(fmt) { fmt.format(Date()) }
                f.appendText("$ts $level/$tag: $clipped\n")
                if (f.length() > MAX_LOG_BYTES) {
                    val txt = f.readText()
                    val cut = txt.indexOf('\n', txt.length / 2)
                    f.writeText(if (cut >= 0) txt.substring(cut + 1) else "")
                }
            }
        }
    }

    fun cacheSizeBytes(ctx: Context): Long {
        fun dirSize(f: File?): Long {
            if (f == null || !f.exists()) return 0L
            if (f.isFile) return f.length()
            return f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
        return runCatching { dirSize(ctx.cacheDir) + dirSize(ctx.externalCacheDir) }.getOrDefault(0L)
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY(LMK)"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        else -> "REASON_$reason"
    }

    private fun collectExitHistory(app: Context, am: ActivityManager): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        return runCatching {
            val reasons = am.getHistoricalProcessExitReasons(app.packageName, 0, 4)
            if (reasons.isEmpty()) return@runCatching ""
            val sb = StringBuilder()
            val df = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
            for (info in reasons) {
                val ts = df.format(Date(info.timestamp))
                val rName = exitReasonName(info.reason)
                val pssMb = info.pss / 1024L
                val rssMb = info.rss / 1024L
                val desc = info.description?.trim().orEmpty().replace('\n', ' ').take(150)
                sb.append("$ts · $rName (status=${info.status}, pss=${pssMb}MB, rss=${rssMb}MB)")
                if (desc.isNotEmpty()) sb.append(" · $desc")
                sb.append('\n')
                if (info.reason == ApplicationExitInfo.REASON_ANR || info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                    runCatching {
                        info.traceInputStream?.bufferedReader()?.use { br ->
                            val lines = mutableListOf<String>()
                            var total = 0
                            while (lines.size < 8 && total < 420) {
                                val l = br.readLine() ?: break
                                val trimmed = l.trim()
                                if (trimmed.isNotEmpty()) {
                                    lines.add("  | $trimmed")
                                    total += trimmed.length
                                }
                            }
                            if (lines.isNotEmpty()) {
                                sb.append(lines.joinToString("\n")).append('\n')
                            }
                        }
                    }
                }
            }
            sb.toString().trimEnd()
        }.getOrDefault("")
    }

    /**
     * Captures the last ~30 Warning/Error/Fatal logcat lines for THIS process's own PID.
     * Requires zero extra permissions and catches Chromium/WebView/Impeller/Vulkan/MediaCodec faults.
     */
    private fun collectOwnPidLogcat(): String {
        return runCatching {
            val pid = Process.myPid()
            val proc = ProcessBuilder("logcat", "-d", "-t", "90", "-v", "time", "--pid=$pid", "*:W")
                .redirectErrorStream(true)
                .start()
            val kept = ArrayDeque<String>(35)
            val reader = BufferedReader(InputStreamReader(proc.inputStream))
            val t = Thread {
                runCatching {
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val s = line!!.trim()
                        if (s.isEmpty() || s.startsWith("--------- beginning of")) continue
                        if (s.contains("Miui") && !s.contains(" E/")) continue
                        if (s.contains("HandWritingStubImpl") || (s.contains("Oplus") && !s.contains(" E/"))) continue
                        if (kept.size >= 30) kept.removeFirst()
                        kept.addLast(s.take(220))
                    }
                }
            }
            t.start()
            proc.waitFor(700, TimeUnit.MILLISECONDS)
            t.join(200)
            runCatching { proc.destroyForcibly() }
            kept.joinToString("\n")
        }.getOrDefault("")
    }

    fun collectReport(ctx: Context): String {
        val app = ctx.applicationContext
        val sb = StringBuilder(4096)
        sb.append("=== Aurex Browser Diagnostic Report · ").append(Date()).append(" ===\n")
        runCatching {
            val pi = app.packageManager.getPackageInfo(app.packageName, 0)
            sb.append("App: ").append(pi.versionName).append(" (code ")
                .append(PackageInfoCompat.getLongVersionCode(pi)).append(" · Flutter Android · PID ")
                .append(Process.myPid()).append(")\n")
        }
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" (").append(Build.DEVICE).append(") · Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        var amRef: ActivityManager? = null
        runCatching {
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            amRef = am
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val cores = Runtime.getRuntime().availableProcessors()
            sb.append("RAM: ").append(mi.totalMem / 1048576).append(" MB total · ")
                .append(mi.availMem / 1048576).append(" MB free · LowMem=")
                .append(mi.lowMemory).append(" · CPU: ").append(cores)
                .append("c · Thermal=").append(if (PerfTier.thermalWarm) "Warm" else "Normal")
                .append(" · PowerSave=").append(if (PerfTier.powerSaveMode) "On" else "Off").append('\n')
            val rt = Runtime.getRuntime()
            val javaUsedMb = (rt.totalMemory() - rt.freeMemory()) / 1048576L
            val javaMaxMb = rt.maxMemory() / 1048576L
            val nativeHeapMb = Debug.getNativeHeapAllocatedSize() / 1048576L
            val pmi = am.getProcessMemoryInfo(intArrayOf(Process.myPid())).firstOrNull()
            if (pmi != null) {
                sb.append("Process Mem: PSS=").append(pmi.totalPss / 1024)
                    .append(" MB (Dalvik=").append(pmi.dalvikPss / 1024)
                    .append(" · Native=").append(pmi.nativePss / 1024)
                    .append(" · Other/GPU=").append(pmi.otherPss / 1024)
                    .append(") · JavaHeap=").append(javaUsedMb).append('/').append(javaMaxMb)
                    .append(" MB · NativeAlloc=").append(nativeHeapMb).append(" MB\n")
            }
        }
        val shadersOn = !PerfTier.lightGpu && PerfTier.tier == PerfTier.TIER_HIGH && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        sb.append("Perf: ").append(PerfTier.label())
            .append(" (shaders=").append(if (shadersOn) "On" else "Off")
            .append(") · ColdStart=").append(StartupTimer.firstFrameMs)
            .append("ms · Cache=").append(cacheSizeBytes(app) / 1048576)
            .append(" MB · Free=").append(app.filesDir.usableSpace / 1048576).append(" MB\n")
        sb.append("DNS: ").append(AurexDns.systemPrivateDnsStatus(app))
            .append(" · Decode: 8K=").append(DeviceCaps.supportsHeight(4320))
            .append(" 4K=").append(DeviceCaps.supportsHeight(2160)).append('\n')
        runCatching {
            val wp = WebViewCompat.getCurrentWebViewPackage(app)
            if (wp != null) sb.append("WebView: ").append(wp.packageName).append(' ').append(wp.versionName).append('\n')
        }
        sb.append("Session Anomalies: rendererRecoveries=").append(rendererRecoveries.get())
            .append(" · mainStalls=").append(mainThreadStalls.get())
            .append(" · webErr=").append(webErrors.get())
            .append(" · jsErr=").append(jsErrors.get())
            .append(" · mediaErr=").append(mediaErrors.get())
            .append(" · memTrims=").append(memoryTrimEvents.get()).append('\n')

        val exits = amRef?.let { collectExitHistory(app, it) }.orEmpty()
        if (exits.isNotEmpty()) {
            sb.append("\n--- OS Exit History (last 4) ---\n").append(exits).append('\n')
        }

        val lastCrash = readLastCrash()
        if (lastCrash.isNotEmpty()) {
            sb.append("\n--- Last Fatal Crash ---\n").append(lastCrash).append('\n')
        }
        val prevCrashCtx = synchronized(lock) { prevCrashLogFile?.takeIf { it.isFile }?.readText().orEmpty().trim() }
        if (prevCrashCtx.isNotEmpty()) {
            sb.append("\n--- Previous Crashed Session (preserved) ---\n").append(prevCrashCtx.takeLast(3500)).append('\n')
        }

        val cutoff = System.currentTimeMillis() - WINDOW_MS
        val crumbSnap = synchronized(crumbLock) {
            crumbs.filter { it.first >= cutoff }.map { it.second }
        }
        if (crumbSnap.isNotEmpty()) {
            sb.append("\n--- Native Breadcrumbs (last 15m · ").append(crumbSnap.size).append(") ---\n")
            sb.append(crumbSnap.joinToString("\n")).append('\n')
        }

        runCatching { writer.submit {}.get(200, TimeUnit.MILLISECONDS) }
        val tail = synchronized(lock) { logFile?.takeIf { it.isFile }?.readText().orEmpty() }.takeLast(6_000).trim()
        if (tail.isNotEmpty()) {
            sb.append("\n--- Session Native Events ---\n").append(tail).append('\n')
        }

        val logcat = collectOwnPidLogcat()
        if (logcat.isNotEmpty()) {
            sb.append("\n--- Process Logcat W/E (PID ").append(Process.myPid()).append(") ---\n")
            sb.append(logcat).append('\n')
        }
        return sb.toString()
    }
}
